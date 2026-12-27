package com.tomato.live.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.auth.AuthenticatedUser;
import com.tomato.live.common.exception.ResourceNotFoundException;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.support.SupportAnswerGenerator.GeneratedAnswer;
import com.tomato.live.support.SupportDtos.AskSupportRequest;
import com.tomato.live.support.SupportDtos.AskSupportResponse;
import com.tomato.live.support.SupportDtos.OrderFactsSnapshot;
import com.tomato.live.support.SupportDtos.SupportInteractionSummary;
import com.tomato.live.user.User;
import com.tomato.live.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class SupportService {

    private static final Logger log = LoggerFactory.getLogger(SupportService.class);

    private final OrderSupportTools supportTools;
    private final SupportAnswerGenerator answerGenerator;
    private final SupportInteractionRepository interactionRepository;
    private final OrderRepository orderRepository;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;

    public SupportService(
            OrderSupportTools supportTools,
            SupportAnswerGenerator answerGenerator,
            SupportInteractionRepository interactionRepository,
            OrderRepository orderRepository,
            UserRepository userRepository,
            ObjectMapper objectMapper
    ) {
        this.supportTools = supportTools;
        this.answerGenerator = answerGenerator;
        this.interactionRepository = interactionRepository;
        this.orderRepository = orderRepository;
        this.userRepository = userRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public AskSupportResponse ask(AskSupportRequest request, AuthenticatedUser actor) {
        UUID resolvedOrderId = request.orderId();
        if (resolvedOrderId == null) {
            resolvedOrderId = supportTools.findLatestOrderIdForCustomer(actor.userId()).orElse(null);
        }

        OrderFactsSnapshot facts = null;
        Order orderRef = null;
        if (resolvedOrderId != null) {
            facts = supportTools.fetchOrderFacts(resolvedOrderId, actor);
            orderRef = orderRepository.getReferenceById(resolvedOrderId);
        }

        GeneratedAnswer generated = answerGenerator.generate(request.question(), facts);
        DelayCategory delayCategory = facts != null ? facts.delayCategory() : DelayCategory.UNKNOWN;
        String delayReason = facts != null ? facts.delayReason() : "No order found for this request.";
        String snapshotJson = serializeSnapshot(facts);

        User userRef = userRepository.getReferenceById(actor.userId());
        SupportInteraction saved = interactionRepository.save(new SupportInteraction(
                orderRef,
                userRef,
                request.question().trim(),
                generated.answer(),
                delayCategory,
                snapshotJson
        ));

        log.info("Support interaction {} answered for order {} (delayCategory={}, source={})",
                saved.getId(), resolvedOrderId, delayCategory, generated.groundedSource());

        return new AskSupportResponse(
                saved.getId(),
                resolvedOrderId,
                generated.answer(),
                delayCategory,
                delayReason,
                generated.groundedSource(),
                facts,
                saved.getCreatedAt()
        );
    }

    @Transactional(readOnly = true)
    public List<SupportInteractionSummary> getInteractionsForOrder(UUID orderId, AuthenticatedUser actor) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found: " + orderId));
        supportTools.ensureAuthorized(order, actor);
        return interactionRepository.findByOrderIdOrderByCreatedAtDesc(orderId).stream()
                .map(SupportInteractionSummary::from)
                .toList();
    }

    private String serializeSnapshot(OrderFactsSnapshot facts) {
        if (facts == null) {
            return "{}";
        }
        try {
            return objectMapper.writeValueAsString(facts);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }
}
