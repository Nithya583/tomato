package com.tomato.live.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.common.config.TomatoProperties;
import com.tomato.live.support.SupportDtos.OrderFactsSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Generates strictly database-grounded customer support responses.
 *
 * Uses an external OpenAI-compatible LLM endpoint when AI_SUPPORT_API_URL and
 * AI_SUPPORT_API_KEY are configured, passing ONLY the real OrderFactsSnapshot.
 * Otherwise (or on upstream failure), uses a reliable deterministic grounded template
 * that never invents order status, rider location, or ETA.
 */
@Component
public class SupportAnswerGenerator {

    private static final Logger log = LoggerFactory.getLogger(SupportAnswerGenerator.class);
    private static final String SYSTEM_PROMPT = """
            You are Tomato Live Customer Support.
            Answer the customer's question ONLY using the provided JSON order facts.
            Rules:
            - Never invent or guess order status, rider name, coordinates, ETA, or delay reasons.
            - If rider location or ETA is null/missing, explicitly state that it is currently unavailable.
            - Be concise, accurate, and polite.
            """;

    private final TomatoProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public SupportAnswerGenerator(TomatoProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public GeneratedAnswer generate(String question, OrderFactsSnapshot facts) {
        if (facts == null) {
            return new GeneratedAnswer(
                    "I could not find an order to inspect. Please provide a valid order_id so I can check live status, rider location, and ETA.",
                    "DETERMINISTIC_DB_GROUNDED"
            );
        }

        if (isLlmConfigured()) {
            try {
                String llmText = callLlm(question, facts);
                if (llmText != null && !llmText.isBlank()) {
                    return new GeneratedAnswer(llmText.trim(), "LLM_WITH_DB_TOOLS");
                }
            } catch (Exception ex) {
                log.warn("External AI support call failed; falling back to grounded template: {}", ex.getMessage());
            }
        }

        return new GeneratedAnswer(buildDeterministicAnswer(question, facts), "DETERMINISTIC_DB_GROUNDED");
    }

    public String buildDeterministicAnswer(String question, OrderFactsSnapshot f) {
        String q = question != null ? question.toLowerCase() : "";
        StringBuilder sb = new StringBuilder();

        sb.append("Order ").append(f.orderId())
                .append(" from ").append(f.restaurantName())
                .append(" is currently ").append(f.status())
                .append(" (payment status: ").append(f.paymentStatus()).append("). ");

        if (q.contains("late") || q.contains("delay") || q.contains("taking long") || q.contains("why")) {
            sb.append("Delay assessment [").append(f.delayCategory()).append("]: ")
                    .append(f.delayReason()).append(" ");
        }

        if (f.assignedRiderId() == null) {
            sb.append("Rider assignment: no rider is currently assigned, so rider location and ETA are unavailable. ");
        } else {
            sb.append("Assigned rider: ").append(f.assignedRiderName())
                    .append(" (").append(f.riderStatus()).append("). ");
            if (f.riderLat() != null && f.riderLng() != null) {
                sb.append("Latest rider location: (")
                        .append(String.format("%.5f", f.riderLat())).append(", ")
                        .append(String.format("%.5f", f.riderLng())).append("). ");
            } else {
                sb.append("Rider GPS location is currently unavailable. ");
            }
        }

        if (f.etaSeconds() != null) {
            if (f.etaSeconds() == 0) {
                sb.append("ETA: 0 seconds (delivered).");
            } else {
                int mins = (int) Math.ceil(f.etaSeconds() / 60.0);
                sb.append("Estimated ETA: ").append(f.etaSeconds()).append(" seconds (~").append(mins).append(" min).");
            }
        } else {
            sb.append("ETA is currently unavailable.");
        }

        return sb.toString().trim();
    }

    private boolean isLlmConfigured() {
        var cfg = properties.getSupport();
        return cfg.getApiUrl() != null && !cfg.getApiUrl().isBlank()
                && cfg.getApiKey() != null && !cfg.getApiKey().isBlank();
    }

    private String callLlm(String question, OrderFactsSnapshot facts) throws Exception {
        String factsJson = objectMapper.writeValueAsString(facts);
        String model = (properties.getSupport().getModel() != null && !properties.getSupport().getModel().isBlank())
                ? properties.getSupport().getModel()
                : "gpt-4o-mini";

        Map<String, Object> body = Map.of(
                "model", model,
                "temperature", 0.0,
                "messages", List.of(
                        Map.of("role", "system", "content", SYSTEM_PROMPT),
                        Map.of("role", "user", "content", "Order facts JSON:\n" + factsJson + "\n\nCustomer question: " + question)
                )
        );

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(properties.getSupport().getApiUrl()))
                .header("Authorization", "Bearer " + properties.getSupport().getApiKey())
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(12))
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("LLM API returned HTTP " + response.statusCode());
        }

        JsonNode root = objectMapper.readTree(response.body());
        return root.path("choices").path(0).path("message").path("content").asText(null);
    }

    public record GeneratedAnswer(String answer, String groundedSource) {
    }
}
