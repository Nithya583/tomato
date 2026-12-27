package com.tomato.live.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Strongly typed binding for all {@code tomato.*} settings in application.yml.
 * Using configuration properties avoids scattering {@code @Value} strings across services.
 */
@ConfigurationProperties(prefix = "tomato")
public class TomatoProperties {

    private Jwt jwt = new Jwt();
    private Payment payment = new Payment();
    private Dispatch dispatch = new Dispatch();
    private Rider rider = new Rider();
    private Tracking tracking = new Tracking();
    private Eval eval = new Eval();
    private Support support = new Support();

    public Jwt getJwt() { return jwt; }
    public void setJwt(Jwt jwt) { this.jwt = jwt; }
    public Payment getPayment() { return payment; }
    public void setPayment(Payment payment) { this.payment = payment; }
    public Dispatch getDispatch() { return dispatch; }
    public void setDispatch(Dispatch dispatch) { this.dispatch = dispatch; }
    public Rider getRider() { return rider; }
    public void setRider(Rider rider) { this.rider = rider; }
    public Tracking getTracking() { return tracking; }
    public void setTracking(Tracking tracking) { this.tracking = tracking; }
    public Eval getEval() { return eval; }
    public void setEval(Eval eval) { this.eval = eval; }
    public Support getSupport() { return support; }
    public void setSupport(Support support) { this.support = support; }

    public static class Jwt {
        private String secret;
        private long expirationSeconds = 86400;

        public String getSecret() { return secret; }
        public void setSecret(String secret) { this.secret = secret; }
        public long getExpirationSeconds() { return expirationSeconds; }
        public void setExpirationSeconds(long expirationSeconds) { this.expirationSeconds = expirationSeconds; }
    }

    public static class Payment {
        private String webhookSecret;
        private long toleranceSeconds = 300;

        public String getWebhookSecret() { return webhookSecret; }
        public void setWebhookSecret(String webhookSecret) { this.webhookSecret = webhookSecret; }
        public long getToleranceSeconds() { return toleranceSeconds; }
        public void setToleranceSeconds(long toleranceSeconds) { this.toleranceSeconds = toleranceSeconds; }
    }

    public static class Dispatch {
        private boolean workerEnabled = true;
        private double searchRadiusKm = 10.0;
        private long offerTtlSeconds = 30;
        private int maxOfferRounds = 5;
        private long pollIntervalMs = 250;
        private long expirySweepMs = 1000;
        private long dbReconcileMs = 5000;
        private String streamKey = "dispatch:jobs";
        private String consumerGroup = "dispatch-workers";
        private String expiryZsetKey = "dispatch:offer_expirations";

        public boolean isWorkerEnabled() { return workerEnabled; }
        public void setWorkerEnabled(boolean workerEnabled) { this.workerEnabled = workerEnabled; }
        public double getSearchRadiusKm() { return searchRadiusKm; }
        public void setSearchRadiusKm(double searchRadiusKm) { this.searchRadiusKm = searchRadiusKm; }
        public long getOfferTtlSeconds() { return offerTtlSeconds; }
        public void setOfferTtlSeconds(long offerTtlSeconds) { this.offerTtlSeconds = offerTtlSeconds; }
        public int getMaxOfferRounds() { return maxOfferRounds; }
        public void setMaxOfferRounds(int maxOfferRounds) { this.maxOfferRounds = maxOfferRounds; }
        public long getPollIntervalMs() { return pollIntervalMs; }
        public void setPollIntervalMs(long pollIntervalMs) { this.pollIntervalMs = pollIntervalMs; }
        public long getExpirySweepMs() { return expirySweepMs; }
        public void setExpirySweepMs(long expirySweepMs) { this.expirySweepMs = expirySweepMs; }
        public long getDbReconcileMs() { return dbReconcileMs; }
        public void setDbReconcileMs(long dbReconcileMs) { this.dbReconcileMs = dbReconcileMs; }
        public String getStreamKey() { return streamKey; }
        public void setStreamKey(String streamKey) { this.streamKey = streamKey; }
        public String getConsumerGroup() { return consumerGroup; }
        public void setConsumerGroup(String consumerGroup) { this.consumerGroup = consumerGroup; }
        public String getExpiryZsetKey() { return expiryZsetKey; }
        public void setExpiryZsetKey(String expiryZsetKey) { this.expiryZsetKey = expiryZsetKey; }
    }

    public static class Rider {
        private String geoKey = "riders:geo";
        private String lastSeenZsetKey = "riders:last_seen";
        private long staleAfterSeconds = 60;
        private long offlineSweepMs = 5000;
        private double defaultAvgSpeedKmph = 25.0;

        public String getGeoKey() { return geoKey; }
        public void setGeoKey(String geoKey) { this.geoKey = geoKey; }
        public String getLastSeenZsetKey() { return lastSeenZsetKey; }
        public void setLastSeenZsetKey(String lastSeenZsetKey) { this.lastSeenZsetKey = lastSeenZsetKey; }
        public long getStaleAfterSeconds() { return staleAfterSeconds; }
        public void setStaleAfterSeconds(long staleAfterSeconds) { this.staleAfterSeconds = staleAfterSeconds; }
        public long getOfflineSweepMs() { return offlineSweepMs; }
        public void setOfflineSweepMs(long offlineSweepMs) { this.offlineSweepMs = offlineSweepMs; }
        public double getDefaultAvgSpeedKmph() { return defaultAvgSpeedKmph; }
        public void setDefaultAvgSpeedKmph(double defaultAvgSpeedKmph) { this.defaultAvgSpeedKmph = defaultAvgSpeedKmph; }
    }

    public static class Tracking {
        private String channelPrefix = "tracking:events:";
        private long sseTimeoutMs = 1_800_000;

        public String getChannelPrefix() { return channelPrefix; }
        public void setChannelPrefix(String channelPrefix) { this.channelPrefix = channelPrefix; }
        public long getSseTimeoutMs() { return sseTimeoutMs; }
        public void setSseTimeoutMs(long sseTimeoutMs) { this.sseTimeoutMs = sseTimeoutMs; }
    }

    public static class Eval {
        private boolean enabled = false;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
    }

    public static class Support {
        private String apiUrl = "";
        private String apiKey = "";
        private String model = "";
        private int restaurantPrepDelayMinutes = 20;
        private int dispatchDelayMinutes = 5;
        private int transitDelayMinutes = 45;

        public String getApiUrl() { return apiUrl; }
        public void setApiUrl(String apiUrl) { this.apiUrl = apiUrl; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public int getRestaurantPrepDelayMinutes() { return restaurantPrepDelayMinutes; }
        public void setRestaurantPrepDelayMinutes(int restaurantPrepDelayMinutes) { this.restaurantPrepDelayMinutes = restaurantPrepDelayMinutes; }
        public int getDispatchDelayMinutes() { return dispatchDelayMinutes; }
        public void setDispatchDelayMinutes(int dispatchDelayMinutes) { this.dispatchDelayMinutes = dispatchDelayMinutes; }
        public int getTransitDelayMinutes() { return transitDelayMinutes; }
        public void setTransitDelayMinutes(int transitDelayMinutes) { this.transitDelayMinutes = transitDelayMinutes; }
    }
}
