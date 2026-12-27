package com.tomato.live.payment;

import com.tomato.live.payment.PaymentDtos.WebhookResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
@Tag(name = "Payments", description = "HMAC-SHA256 secured payment webhook processing")
public class PaymentWebhookController {

    private final PaymentWebhookService webhookService;

    public PaymentWebhookController(PaymentWebhookService webhookService) {
        this.webhookService = webhookService;
    }

    /**
     * Reads the exact raw bytes before JSON parsing so whitespace/key ordering
     * differences can never break HMAC-SHA256 verification.
     */
    @PostMapping("/webhook")
    @Operation(summary = "Receive signed payment webhooks (X-Signature: t={unix_seconds},v1={hex_signature})")
    public ResponseEntity<WebhookResponse> handleWebhook(
            @RequestHeader(value = WebhookSignatureVerifier.SIGNATURE_HEADER, required = false) String signatureHeader,
            @RequestBody(required = false) byte[] rawBody
    ) {
        return ResponseEntity.ok(webhookService.handleWebhook(signatureHeader, rawBody));
    }
}
