package com.tomato.live;

import com.tomato.live.common.config.TomatoProperties;
import com.tomato.live.common.exception.UnauthorizedException;
import com.tomato.live.payment.WebhookSignatureVerifier;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebhookSignatureVerifierTest {

    private WebhookSignatureVerifier createVerifier(String secret, long tolerance) {
        TomatoProperties props = new TomatoProperties();
        props.getPayment().setWebhookSecret(secret);
        props.getPayment().setToleranceSeconds(tolerance);
        return new WebhookSignatureVerifier(props);
    }

    @Test
    void verifiesValidStripeStyleSignature() {
        var verifier = createVerifier("whsec_aiopen_r2_test", 300);
        byte[] body = "{\"event_id\":\"evt_1\"}".getBytes(StandardCharsets.UTF_8);
        Instant now = Instant.now();
        long ts = now.getEpochSecond();
        String sig = HexFormat.of().formatHex(verifier.computeHmac(ts, body));

        long returnedTs = verifier.verifyAndExtractTimestamp("t=" + ts + ",v1=" + sig, body, now);
        assertThat(returnedTs).isEqualTo(ts);
    }

    @Test
    void rejectsTamperedBodyAndWrongSecret() {
        var verifier = createVerifier("whsec_aiopen_r2_test", 300);
        var attacker = createVerifier("wrong_secret", 300);
        byte[] original = "{\"event_id\":\"evt_1\",\"amount_cents\":100}".getBytes(StandardCharsets.UTF_8);
        byte[] tampered = "{\"event_id\":\"evt_1\",\"amount_cents\":1}".getBytes(StandardCharsets.UTF_8);
        Instant now = Instant.now();
        long ts = now.getEpochSecond();

        String validSig = HexFormat.of().formatHex(verifier.computeHmac(ts, original));
        String forgedSig = HexFormat.of().formatHex(attacker.computeHmac(ts, original));

        assertThatThrownBy(() -> verifier.verifyAndExtractTimestamp("t=" + ts + ",v1=" + validSig, tampered, now))
                .isInstanceOf(UnauthorizedException.class);
        assertThatThrownBy(() -> verifier.verifyAndExtractTimestamp("t=" + ts + ",v1=" + forgedSig, original, now))
                .isInstanceOf(UnauthorizedException.class);
    }

    @Test
    void rejectsStaleFutureAndMissingHeaders() {
        var verifier = createVerifier("whsec_aiopen_r2_test", 300);
        byte[] body = "{\"event_id\":\"evt_1\"}".getBytes(StandardCharsets.UTF_8);
        Instant now = Instant.now();

        long staleTs = now.getEpochSecond() - 301;
        String staleSig = HexFormat.of().formatHex(verifier.computeHmac(staleTs, body));
        assertThatThrownBy(() -> verifier.verifyAndExtractTimestamp("t=" + staleTs + ",v1=" + staleSig, body, now))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessageContaining("tolerance");

        long futureTs = now.getEpochSecond() + 301;
        String futureSig = HexFormat.of().formatHex(verifier.computeHmac(futureTs, body));
        assertThatThrownBy(() -> verifier.verifyAndExtractTimestamp("t=" + futureTs + ",v1=" + futureSig, body, now))
                .isInstanceOf(UnauthorizedException.class);

        assertThatThrownBy(() -> verifier.verifyAndExtractTimestamp(null, body, now))
                .isInstanceOf(UnauthorizedException.class);
        assertThatThrownBy(() -> verifier.verifyAndExtractTimestamp("t=abc,v1=123", body, now))
                .isInstanceOf(UnauthorizedException.class);
    }
}
