package com.tomato.live.common.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.Environment;

import java.net.URI;
import java.util.Arrays;

/**
 * Logs SAFE database connectivity diagnostics BEFORE HikariCP or Flyway attempt
 * to open a TCP socket — so startup failures immediately reveal what host/port
 * Spring Boot resolved WITHOUT ever printing credentials or the full connection URL.
 */
public class DatabaseStartupDiagnostics implements ApplicationListener<ApplicationPreparedEvent> {

    private static final Logger log = LoggerFactory.getLogger(DatabaseStartupDiagnostics.class);

    @Override
    public void onApplicationEvent(ApplicationPreparedEvent event) {
        Environment env = event.getApplicationContext().getEnvironment();
        String[] profiles = env.getActiveProfiles();
        String profileList = profiles.length > 0 ? String.join(",", profiles) : "default";

        boolean hasDbUrl = isSet(env.getProperty("DB_URL"));
        boolean hasDbHost = isSet(env.getProperty("DB_HOST"));
        boolean hasDbPort = isSet(env.getProperty("DB_PORT"));
        boolean hasDbName = isSet(env.getProperty("DB_NAME"));
        boolean hasDbUser = isSet(env.getProperty("DB_USERNAME"));
        boolean hasDbPass = isSet(env.getProperty("DB_PASSWORD"));
        boolean hasRedisHost = isSet(env.getProperty("REDIS_HOST"));
        boolean hasRedisPort = isSet(env.getProperty("REDIS_PORT"));
        boolean isTestProfile = Arrays.asList(profiles).contains("test");

        log.info("Startup DB env check | profiles=[{}] | DB_URL={} DB_HOST={} DB_PORT={} DB_NAME={} DB_USERNAME={} DB_PASSWORD={} | REDIS_HOST={} REDIS_PORT={}",
                profileList, hasDbUrl, hasDbHost, hasDbPort, hasDbName, hasDbUser, hasDbPass, hasRedisHost, hasRedisPort);

        String resolvedUrl;
        try {
            resolvedUrl = env.getProperty("spring.datasource.url");
        } catch (IllegalArgumentException ex) {
            log.error("Datasource URL placeholder could not be resolved: {} (check DB_URL or DB_HOST/DB_PORT/DB_NAME env vars)",
                    ex.getMessage());
            return;
        }

        SafeEndpoint endpoint = parseSafeEndpoint(resolvedUrl);
        log.info("Datasource target | scheme={} host={} port={} database={} sslEnabled={} neonHost={} pooledEndpoint={}",
                endpoint.scheme(), endpoint.host(), endpoint.port(), endpoint.database(),
                endpoint.sslEnabled(), endpoint.isNeonHost(), endpoint.isPooledEndpoint());

        if (!isTestProfile) {
            if ("postgresql".equals(endpoint.scheme()) && !endpoint.isJdbc()) {
                log.error("INVALID DATASOURCE URL FORMAT: expected jdbc:postgresql://... (convert postgres:// or postgresql:// URI to JDBC format with ?sslmode=require for Neon).");
            }
            if (endpoint.isNeonHost() && !endpoint.sslEnabled()) {
                log.error("NEON SSL WARNING: host {} appears to be Neon PostgreSQL, but sslmode=require/verify-ca/verify-full was not detected in DB_URL.",
                        endpoint.host());
            }
            if (endpoint.isPooledEndpoint() && !isSet(env.getProperty("DB_DIRECT_URL"))) {
                log.warn("NEON POOLER NOTE: DB_URL uses a -pooler endpoint without DB_DIRECT_URL. Consider setting DB_DIRECT_URL to the direct Neon endpoint for Flyway migrations.");
            }
            if ("localhost".equalsIgnoreCase(endpoint.host()) || "127.0.0.1".equals(endpoint.host())) {
                log.error("PRODUCTION WARNING: datasource host resolved to {}! Verify DB_HOST or DB_URL is set and application.yml is committed on the deployed branch.",
                        endpoint.host());
            }
        }
    }

    /**
     * Parses ONLY scheme, host, port, database name, and non-secret boolean hints.
     * Deliberately discards userinfo (username:password) and raw query parameter values.
     */
    public static SafeEndpoint parseSafeEndpoint(String url) {
        if (url == null || url.isBlank()) {
            return new SafeEndpoint("unset", "unset", "unset", "unset", false, false, false, false);
        }
        boolean isJdbc = url.startsWith("jdbc:");
        String stripped = isJdbc ? url.substring("jdbc:".length()) : url;

        if (stripped.startsWith("h2:")) {
            return new SafeEndpoint("h2", "in-memory", "n/a", "h2-test", isJdbc, false, false, false);
        }

        try {
            URI uri = URI.create(stripped);
            String scheme = uri.getScheme() != null ? uri.getScheme() : "unknown";
            String host = uri.getHost() != null ? uri.getHost() : "unknown";
            String port = uri.getPort() > 0 ? Integer.toString(uri.getPort()) : "default";
            String path = uri.getPath();
            String database = (path != null && path.length() > 1) ? path.substring(1) : "unknown";
            String query = uri.getQuery() != null ? uri.getQuery().toLowerCase() : "";
            boolean sslEnabled = query.contains("sslmode=require")
                    || query.contains("sslmode=verify-ca")
                    || query.contains("sslmode=verify-full")
                    || query.contains("ssl=true");
            boolean isNeonHost = host.toLowerCase().endsWith(".neon.tech");
            boolean isPooledEndpoint = isNeonHost && host.toLowerCase().contains("-pooler.");
            return new SafeEndpoint(scheme, host, port, database, isJdbc, sslEnabled, isNeonHost, isPooledEndpoint);
        } catch (IllegalArgumentException ex) {
            return new SafeEndpoint("unparseable", "unparseable", "unparseable", "unparseable", isJdbc, false, false, false);
        }
    }

    private static boolean isSet(String value) {
        return value != null && !value.isBlank();
    }

    public record SafeEndpoint(
            String scheme,
            String host,
            String port,
            String database,
            boolean isJdbc,
            boolean sslEnabled,
            boolean isNeonHost,
            boolean isPooledEndpoint
    ) {
    }
}
