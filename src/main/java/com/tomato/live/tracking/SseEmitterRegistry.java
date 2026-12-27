package com.tomato.live.tracking;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Thread-safe registry mapping orderId -> connected SSE emitters on this instance.
 * Cleans up dead/disconnected emitters automatically to avoid memory leaks.
 */
@Component
public class SseEmitterRegistry {

    private static final Logger log = LoggerFactory.getLogger(SseEmitterRegistry.class);

    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<SseEmitter>> emittersByOrder = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper;

    public SseEmitterRegistry(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public SseEmitter register(UUID orderId, long timeoutMs) {
        SseEmitter emitter = new SseEmitter(timeoutMs);
        CopyOnWriteArrayList<SseEmitter> list = emittersByOrder.computeIfAbsent(orderId, k -> new CopyOnWriteArrayList<>());
        list.add(emitter);

        emitter.onCompletion(() -> remove(orderId, emitter));
        emitter.onTimeout(() -> {
            remove(orderId, emitter);
            emitter.complete();
        });
        emitter.onError(ex -> remove(orderId, emitter));

        return emitter;
    }

    public void sendEvent(SseEmitter emitter, TrackingEvent event) {
        try {
            String json = objectMapper.writeValueAsString(event);
            emitter.send(SseEmitter.event()
                    .name(event.eventType().toLowerCase())
                    .data(json));
        } catch (IOException ex) {
            emitter.completeWithError(ex);
        }
    }

    public void sendToOrder(UUID orderId, TrackingEvent event) {
        CopyOnWriteArrayList<SseEmitter> list = emittersByOrder.get(orderId);
        if (list == null || list.isEmpty()) {
            return;
        }
        String json;
        try {
            json = objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException ex) {
            log.error("Failed to serialize tracking event for order {}", orderId, ex);
            return;
        }

        List<SseEmitter> dead = new ArrayList<>();
        for (SseEmitter emitter : list) {
            try {
                emitter.send(SseEmitter.event()
                        .name(event.eventType().toLowerCase())
                        .data(json));
            } catch (Exception ex) {
                dead.add(emitter);
            }
        }
        dead.forEach(e -> remove(orderId, e));
    }

    public int activeConnectionCount(UUID orderId) {
        CopyOnWriteArrayList<SseEmitter> list = emittersByOrder.get(orderId);
        return list == null ? 0 : list.size();
    }

    public void sendKeepaliveComments() {
        emittersByOrder.forEach((orderId, list) -> {
            List<SseEmitter> dead = new ArrayList<>();
            for (SseEmitter emitter : list) {
                try {
                    emitter.send(SseEmitter.event().comment("keepalive"));
                } catch (Exception ex) {
                    dead.add(emitter);
                }
            }
            dead.forEach(e -> remove(orderId, e));
        });
    }

    private void remove(UUID orderId, SseEmitter emitter) {
        CopyOnWriteArrayList<SseEmitter> list = emittersByOrder.get(orderId);
        if (list != null) {
            list.remove(emitter);
            if (list.isEmpty()) {
                emittersByOrder.remove(orderId, list);
            }
        }
    }
}
