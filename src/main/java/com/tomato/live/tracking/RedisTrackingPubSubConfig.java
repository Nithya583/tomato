package com.tomato.live.tracking;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.common.config.TomatoProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.charset.StandardCharsets;

/**
 * Redis Pub/Sub configuration for horizontally scalable SSE tracking.
 *
 * When any backend replica updates an order status or rider location, it publishes
 * to channel {@code tracking:events:{orderId}}. Every replica subscribed to
 * {@code tracking:events:*} delivers the event to any customer SSE stream it holds.
 */
@Configuration
@ConditionalOnProperty(name = "tomato.rider.redis-enabled", havingValue = "true", matchIfMissing = true)
public class RedisTrackingPubSubConfig {

    private static final Logger log = LoggerFactory.getLogger(RedisTrackingPubSubConfig.class);

    @Bean
    public TrackingEventBroadcaster redisTrackingEventBroadcaster(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            TomatoProperties properties
    ) {
        String prefix = properties.getTracking().getChannelPrefix();
        return event -> {
            try {
                String json = objectMapper.writeValueAsString(event);
                redisTemplate.convertAndSend(prefix + event.orderId(), json);
            } catch (JsonProcessingException ex) {
                log.error("Failed to publish tracking event to Redis for order {}", event.orderId(), ex);
            }
        };
    }

    @Bean
    public RedisMessageListenerContainer trackingListenerContainer(
            RedisConnectionFactory connectionFactory,
            SseEmitterRegistry emitterRegistry,
            ObjectMapper objectMapper,
            TomatoProperties properties
    ) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);

        MessageListener listener = (Message message, byte[] pattern) -> {
            try {
                String json = new String(message.getBody(), StandardCharsets.UTF_8);
                TrackingEvent event = objectMapper.readValue(json, TrackingEvent.class);
                emitterRegistry.sendToOrder(event.orderId(), event);
            } catch (Exception ex) {
                log.warn("Failed to process tracking Pub/Sub message: {}", ex.getMessage());
            }
        };

        String pattern = properties.getTracking().getChannelPrefix() + "*";
        container.addMessageListener(listener, new PatternTopic(pattern));
        log.info("Subscribed SSE tracking listener to Redis Pub/Sub pattern '{}'", pattern);
        return container;
    }
}
