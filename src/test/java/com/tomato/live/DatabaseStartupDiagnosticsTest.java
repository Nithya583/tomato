package com.tomato.live;

import com.tomato.live.common.config.DatabaseStartupDiagnostics;
import com.tomato.live.common.config.DatabaseStartupDiagnostics.SafeEndpoint;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DatabaseStartupDiagnosticsTest {

    @Test
    void parsesJdbcPostgresUrlWithoutExposingCredentials() {
        String url = "jdbc:postgresql://secretuser:SUPER_SECRET_PASSWORD@dpg-abc123.oregon-postgres.render.com:5432/tomato_live?sslmode=require";
        SafeEndpoint ep = DatabaseStartupDiagnostics.parseSafeEndpoint(url);

        assertThat(ep.isJdbc()).isTrue();
        assertThat(ep.scheme()).isEqualTo("postgresql");
        assertThat(ep.host()).isEqualTo("dpg-abc123.oregon-postgres.render.com");
        assertThat(ep.port()).isEqualTo("5432");
        assertThat(ep.database()).isEqualTo("tomato_live");
        assertThat(ep.toString()).doesNotContain("SUPER_SECRET_PASSWORD");
        assertThat(ep.toString()).doesNotContain("secretuser");
        assertThat(ep.toString()).doesNotContain("sslmode");
    }

    @Test
    void detectsNonJdbcRenderConnectionString() {
        String raw = "postgresql://user:pass@dpg-abc123.oregon-postgres.render.com:5432/tomato_live";
        SafeEndpoint ep = DatabaseStartupDiagnostics.parseSafeEndpoint(raw);

        assertThat(ep.isJdbc()).isFalse();
        assertThat(ep.scheme()).isEqualTo("postgresql");
        assertThat(ep.host()).isEqualTo("dpg-abc123.oregon-postgres.render.com");
        assertThat(ep.port()).isEqualTo("5432");
    }

    @Test
    void handlesH2AndUnsetUrlsSafely() {
        assertThat(DatabaseStartupDiagnostics.parseSafeEndpoint("jdbc:h2:mem:tomato_live_test").scheme())
                .isEqualTo("h2");
        assertThat(DatabaseStartupDiagnostics.parseSafeEndpoint(null).host())
                .isEqualTo("unset");
    }

    @Test
    void detectsNeonSslAndPoolerHintsWithoutLeakingQueryOrSecrets() {
        String neonPooled = "jdbc:postgresql://ep-cool-rain-123456-pooler.ap-southeast-1.aws.neon.tech:5432/neondb?sslmode=require&channel_binding=require";
        SafeEndpoint ep = DatabaseStartupDiagnostics.parseSafeEndpoint(neonPooled);

        assertThat(ep.isJdbc()).isTrue();
        assertThat(ep.isNeonHost()).isTrue();
        assertThat(ep.sslEnabled()).isTrue();
        assertThat(ep.isPooledEndpoint()).isTrue();
        assertThat(ep.database()).isEqualTo("neondb");
        assertThat(ep.toString()).doesNotContain("channel_binding");

        String neonNoSsl = "jdbc:postgresql://ep-cool-rain-123456.ap-southeast-1.aws.neon.tech:5432/neondb";
        SafeEndpoint epNoSsl = DatabaseStartupDiagnostics.parseSafeEndpoint(neonNoSsl);
        assertThat(epNoSsl.isNeonHost()).isTrue();
        assertThat(epNoSsl.sslEnabled()).isFalse();
        assertThat(epNoSsl.isPooledEndpoint()).isFalse();
    }
}
