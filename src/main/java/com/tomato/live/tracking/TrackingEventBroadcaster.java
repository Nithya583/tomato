package com.tomato.live.tracking;

/**
 * Publishes tracking events across all backend instances (Redis Pub/Sub in production).
 */
public interface TrackingEventBroadcaster {
    void publish(TrackingEvent event);
}
