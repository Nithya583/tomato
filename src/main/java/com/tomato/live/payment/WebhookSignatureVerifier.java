package com.tomato.live.payment;

import com.tomato.live.common.config.TomatoProperties;
import com.tomato.live.common.exception.UnauthorizedException;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Verifies Stripe-style webhook signatures:
 *
 *   Header: X-Signature: t={unix_seconds},v1={hex_signature}
 *   Signed payload: "{t}.{rawBody}"
 *   Algorithm: HMAC-SHA256 using configured webhook secret.
 *
 * Uses constant-time comparison (MessageDigest.isEqual) to prevent timing attacks
 * and rejects timestamps outside the configured tolerance window to prevent replays.
 */
@Component
public class WebhookSignatureVerifier {

    public static final String SIGNATURE_HEADER = "X-Signature";
    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final HexFormat HEX = HexFormat.of();

    private final byte[] secretBytes;
    private final long toleranceSeconds;

    public WebhookSignatureVerifier(TomatoProperties properties) {
        String secret = properties.getPayment().getWebhookSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("tomato.payment.webhook-secret must be configured");
        }
        this.secretBytes = secret.getBytes(StandardCharsets.UTF_8);
        this.toleranceSeconds = properties.getPayment().getToleranceSeconds();
    }

    public long verifyAndExtractTimestamp(String signatureHeader, byte[] rawBody, Instant now) {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new UnauthorizedException("MISSING_WEBHOOK_SIGNATURE", "Missing X-Signature header");
        }
        if (rawBody == null || rawBody.length == 0) {
            throw new UnauthorizedException("EMPTY_WEBHOOK_BODY", "Webhook body must not be empty");
        }

        ParsedSignature parsed = parseHeader(signatureHeader);

        // 1. Validate timestamp freshness (blocks old captured requests from being replayed)
        long ageSeconds = Math.abs(now.getEpochSecond() - parsed.timestamp());
        if (ageSeconds > toleranceSeconds) {
            throw new UnauthorizedException(
                    "INVALID_WEBHOOK_TIMESTAMP",
                    "Webhook timestamp is outside the allowed tolerance window (" + toleranceSeconds + "s)"
            );
        }

        // 2. Compute expected HMAC-SHA256 over "{t}.{rawBody}" using the exact raw bytes
        byte[] expected = computeHmac(parsed.timestamp(), rawBody);

        // 3. Constant-time compare against every v1 candidate (supports seamless secret rotation)
        boolean matched = false;
        for (String v1Hex : parsed.v1Signatures()) {
            try {
                byte[] provided = HEX.parseHex(v1Hex);
                if (MessageDigest.isEqual(expected, provided)) {
                    matched = true;
                }
            } catch (IllegalArgumentException ignored) {
                // Non-hex v1 token simply cannot match.
            }
        }

        if (!matched) {
            throw new UnauthorizedException("INVALID_WEBHOOK_SIGNATURE", "Webhook signature verification failed");
        }

        return parsed.timestamp();
    }

    public byte[] computeHmac(long timestampSeconds, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(secretBytes, HMAC_SHA256));
            mac.update(Long.toString(timestampSeconds).getBytes(StandardCharsets.UTF_8));
            mac.update((byte) '.');
            mac.update(rawBody);
            return mac.doFinal();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 signature", ex);
        }
    }

    public String computePayloadSha256(byte[] rawBody) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HEX.formatHex(digest.digest(rawBody));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to compute SHA-256 payload digest", ex);
        }
    }

    private ParsedSignature parseHeader(String header) {
        Long timestamp = null;
        List<String> v1Signatures = new ArrayList<>();

        for (String part : header.split(",")) {
            String trimmed = part.trim();
            int eq = trimmed.indexOf('=');
            if (eq <= 0 || eq == trimmed.length() - 1) {
                continue;
            }
            String key = trimmed.substring(0, eq).trim();
            String value = trimmed.substring(eq + 1).trim();
            if ("t".equals(key)) {
                try {
                    timestamp = Long.parseLong(value);
                } catch (NumberFormatException ex) {
                    throw new UnauthorizedException("INVALID_WEBHOOK_SIGNATURE", "Invalid timestamp in X-Signature header");
                }
            } else if ("v1".equals(key)) {
                v1Signatures.add(value.toLowerCase());
            }
        }

        if (timestamp == null || v1Signatures.isEmpty()) {
            throw new UnauthorizedException(
                    "INVALID_WEBHOOK_SIGNATURE",
                    "X-Signature must be formatted as t={unix_seconds},v1={hex_signature}"
            );
        }
        return new ParsedSignature(timestamp, v1Signatures);
    }

    private record ParsedSignature(long timestamp, List<String> v1Signatures) {
    }
}
