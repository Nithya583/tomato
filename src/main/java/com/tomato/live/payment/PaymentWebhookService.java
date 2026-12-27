package com.tomato.live.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.common.exception.BadRequestException;
import com.tomato.live.common.exception.ResourceNotFoundException;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.PaymentStatus;
import com.tomato.live.payment.PaymentDtos.WebhookResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

@Service
public class PaymentWebhookService {

    private static final Logger log = LoggerFactory.getLogger(PaymentWebhookService.class);

    private static final Set<String> SUCCESS_EVENTS = Set.of(
            "payment.succeeded",
            "payment_intent.succeeded",
            "charge.succeeded"
    );
    private static final Set<String> FAILURE_EVENTS = Set.of(
            "payment.failed",
            "payment_intent.payment_failed",
            "charge.failed"
    );

    private final WebhookSignatureVerifier signatureVerifier;
    private final PaymentWebhookEventRepository webhookEventRepository;
    private final PaymentRepository paymentRepository;
    private final OrderRepository orderRepository;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public PaymentWebhookService(
            WebhookSignatureVerifier signatureVerifier,
            PaymentWebhookEventRepository webhookEventRepository,
            PaymentRepository paymentRepository,
            OrderRepository orderRepository,
            ObjectMapper objectMapper,
            TransactionTemplate transactionTemplate
    ) {
        this.signatureVerifier = signatureVerifier;
        this.webhookEventRepository = webhookEventRepository;
        this.paymentRepository = paymentRepository;
        this.orderRepository = orderRepository;
        this.objectMapper = objectMapper;
        this.transactionTemplate = transactionTemplate;
    }

    public WebhookResponse handleWebhook(String signatureHeader, byte[] rawBody) {
        Instant now = Instant.now();
        // 1. Cryptographically verify signature & freshness BEFORE touching JSON or the DB.
        long signatureTimestamp = signatureVerifier.verifyAndExtractTimestamp(signatureHeader, rawBody, now);
        String payloadSha256 = signatureVerifier.computePayloadSha256(rawBody);

        // 2. Parse and validate event payload strictly.
        ParsedWebhookEvent parsed = parsePayload(rawBody);

        // 3. Fast-path idempotency check inside a transaction so order paymentStatus initializes cleanly.
        WebhookResponse duplicate = findDuplicateResponse(parsed);
        if (duplicate != null) {
            log.info("Duplicate payment webhook ignored (event_id={})", parsed.eventId());
            return duplicate;
        }

        // 4. Process atomically inside TransactionTemplate; catch unique race conflicts cleanly.
        try {
            return transactionTemplate.execute(status -> processEventTx(parsed, signatureTimestamp, payloadSha256));
        } catch (DataIntegrityViolationException ex) {
            log.info("Concurrent duplicate payment webhook resolved (event_id={})", parsed.eventId());
            WebhookResponse resolved = findDuplicateResponse(parsed);
            return resolved != null
                    ? resolved
                    : new WebhookResponse("duplicate", parsed.eventId(), parsed.orderId(), null, true);
        }
    }

    private WebhookResponse findDuplicateResponse(ParsedWebhookEvent parsed) {
        return transactionTemplate.execute(status -> webhookEventRepository.findByEventId(parsed.eventId())
                .map(evt -> new WebhookResponse(
                        "duplicate",
                        parsed.eventId(),
                        parsed.orderId(),
                        evt.getOrder() != null ? evt.getOrder().getPaymentStatus() : null,
                        true
                ))
                .orElse(null));
    }

    private WebhookResponse processEventTx(
            ParsedWebhookEvent parsed,
            long signatureTimestamp,
            String payloadSha256
    ) {
        // Lock the Order row to serialize concurrent payment updates safely.
        Order order = orderRepository.findByIdForUpdate(parsed.orderId())
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found: " + parsed.orderId()));

        if (parsed.amountCents() != null && parsed.amountCents() != order.getTotalAmountCents()) {
            throw new BadRequestException(
                    "PAYMENT_AMOUNT_MISMATCH",
                    "Webhook amount (" + parsed.amountCents() + ") does not match order total (" + order.getTotalAmountCents() + ")"
            );
        }

        Payment payment = paymentRepository.findTopByOrderIdOrderByCreatedAtDesc(order.getId())
                .orElseGet(() -> new Payment(order, parsed.providerPaymentId(), order.getTotalAmountCents(), order.getCurrency(), PaymentStatus.PENDING));

        if (parsed.providerPaymentId() != null && payment.getProviderPaymentId() == null) {
            payment.setProviderPaymentId(parsed.providerPaymentId());
        }

        String processingStatus;
        if (parsed.succeeded()) {
            payment.setStatus(PaymentStatus.SUCCEEDED);
            payment.setFailureReason(null);
            order.setPaymentStatus(PaymentStatus.SUCCEEDED);
            processingStatus = "PROCESSED_SUCCEEDED";
        } else {
            // Never downgrade an already-SUCCEEDED payment due to an out-of-order failure event.
            if (order.getPaymentStatus() == PaymentStatus.SUCCEEDED) {
                processingStatus = "IGNORED_ALREADY_PAID";
            } else {
                payment.setStatus(PaymentStatus.FAILED);
                payment.setFailureReason(parsed.failureReason());
                order.setPaymentStatus(PaymentStatus.FAILED);
                processingStatus = "PROCESSED_FAILED";
            }
        }

        paymentRepository.save(payment);
        orderRepository.save(order);

        webhookEventRepository.saveAndFlush(new PaymentWebhookEvent(
                parsed.eventId(),
                parsed.eventType(),
                order,
                signatureTimestamp,
                payloadSha256,
                processingStatus
        ));

        log.info("Processed payment webhook event_id={} type={} order={} result={}",
                parsed.eventId(), parsed.eventType(), order.getId(), processingStatus);

        return new WebhookResponse("processed", parsed.eventId(), order.getId(), order.getPaymentStatus(), false);
    }

    private ParsedWebhookEvent parsePayload(byte[] rawBody) {
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (IOException ex) {
            throw new BadRequestException("MALFORMED_JSON", "Webhook body is not valid JSON");
        }

        String eventId = firstText(root, "event_id", "eventId", "id");
        if (eventId == null) {
            throw new BadRequestException("MISSING_EVENT_ID", "Webhook payload must include event_id");
        }

        String eventType = firstText(root, "event_type", "eventType", "type");
        if (eventType == null) {
            throw new BadRequestException("MISSING_EVENT_TYPE", "Webhook payload must include event_type");
        }
        String normalizedType = eventType.trim().toLowerCase();
        boolean succeeded;
        if (SUCCESS_EVENTS.contains(normalizedType)) {
            succeeded = true;
        } else if (FAILURE_EVENTS.contains(normalizedType)) {
            succeeded = false;
        } else {
            throw new BadRequestException("UNSUPPORTED_EVENT_TYPE", "Unsupported payment event type: " + eventType);
        }

        JsonNode dataObject = root.path("data").path("object");
        String orderIdRaw = firstText(root, "order_id", "orderId");
        if (orderIdRaw == null && dataObject.isObject()) {
            orderIdRaw = firstText(dataObject, "order_id", "orderId");
            if (orderIdRaw == null) {
                orderIdRaw = firstText(dataObject.path("metadata"), "order_id", "orderId");
            }
        }
        if (orderIdRaw == null) {
            throw new BadRequestException("MISSING_ORDER_ID", "Webhook payload must include order_id");
        }

        UUID orderId;
        try {
            orderId = UUID.fromString(orderIdRaw);
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("INVALID_ORDER_ID", "order_id must be a valid UUID");
        }

        String providerPaymentId = firstText(root, "provider_payment_id", "payment_id", "paymentId");
        if (providerPaymentId == null && dataObject.isObject()) {
            providerPaymentId = firstText(dataObject, "payment_id", "id");
        }

        Long amountCents = firstLong(root, "amount_cents", "amountCents");
        if (amountCents == null && dataObject.isObject()) {
            amountCents = firstLong(dataObject, "amount_cents", "amount");
        }

        String failureReason = firstText(root, "failure_reason", "failureReason", "error");
        if (failureReason == null && dataObject.isObject()) {
            failureReason = firstText(dataObject, "failure_reason", "failure_message");
        }

        return new ParsedWebhookEvent(eventId, normalizedType, orderId, providerPaymentId, amountCents, failureReason, succeeded);
    }

    private String firstText(JsonNode node, String... fields) {
        if (node == null || !node.isObject()) {
            return null;
        }
        for (String field : fields) {
            JsonNode child = node.get(field);
            if (child != null && child.isTextual() && !child.asText().isBlank()) {
                return child.asText().trim();
            }
        }
        return null;
    }

    private Long firstLong(JsonNode node, String... fields) {
        if (node == null || !node.isObject()) {
            return null;
        }
        for (String field : fields) {
            JsonNode child = node.get(field);
            if (child != null && child.isIntegralNumber()) {
                return child.asLong();
            }
        }
        return null;
    }

    private record ParsedWebhookEvent(
            String eventId,
            String eventType,
            UUID orderId,
            String providerPaymentId,
            Long amountCents,
            String failureReason,
            boolean succeeded
    ) {
    }
}
