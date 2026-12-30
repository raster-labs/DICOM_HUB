package com.kauvery.dicomhub.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.domain.entity.LlmApprovedModel;
import com.kauvery.dicomhub.vendor.VendorHttpAuthFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Feature #9: Pure-Java OpenAI-Compatible Multimodal Vision Adapter.
 * Covers xAI Grok Vision, Azure OpenAI (India region), OpenAI, and on-premise Ollama / vLLM endpoints.
 */
@Component
public class OpenAiCompatibleVisionAdapter {

    private final VendorHttpAuthFactory authFactory;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OpenAiCompatibleVisionAdapter(VendorHttpAuthFactory authFactory, ObjectMapper objectMapper) {
        this.authFactory = authFactory;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
    }

    public String invokeVisionChat(
            LlmApprovedModel model,
            String sanitizedPrompt,
            List<Path> sliceImagePaths) throws Exception {

        String endpoint = model.getApiEndpointUrl().trim();
        String apiKey = authFactory.decryptSecretIfNeeded(model.getApiKeyEnc());
        int maxSlices = Math.max(1, model.getMaxSlicesPerRequest());

        List<Map<String, Object>> userContent = new ArrayList<>();
        userContent.add(Map.of("type", "text", "text", sanitizedPrompt));

        if (sliceImagePaths != null) {
            int added = 0;
            for (Path imgPath : sliceImagePaths) {
                if (added >= maxSlices) {
                    break;
                }
                if (imgPath != null && Files.exists(imgPath)) {
                    byte[] bytes = Files.readAllBytes(imgPath);
                    String b64 = Base64.getEncoder().encodeToString(bytes);
                    userContent.add(Map.of(
                            "type", "image_url",
                            "image_url", Map.of(
                                    "url", "data:image/png;base64," + b64,
                                    "detail", "high")));
                    added++;
                }
            }
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model.getModelIdentifier());
        body.put("temperature", model.getTemperature());
        body.put("messages", List.of(
                Map.of("role", "system", "content",
                        "You are a radiology clinical draft assistant. Respond strictly in JSON with keys: "
                                + "findings (array of {label, observation, severity, confidence}), "
                                + "urgency_level (ROUTINE|URGENT|STAT), impression_draft. "
                                + "Never output patient names, IDs, birth dates, or accession numbers."),
                Map.of("role", "user", "content", userContent)
        ));

        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body), StandardCharsets.UTF_8));

        if (!apiKey.isBlank()) {
            reqBuilder.header("Authorization", "Bearer " + apiKey);
            reqBuilder.header("api-key", apiKey); // Azure OpenAI compatibility
        }

        HttpResponse<String> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("OpenAI-compatible Vision HTTP " + resp.statusCode() + ": " + resp.body());
        }

        JsonNode root = objectMapper.readTree(resp.body());
        String content = root.path("choices").path(0).path("message").path("content").asText("");
        if (content.isBlank() && root.has("findings")) {
            content = resp.body();
        }
        return stripMarkdownFences(content);
    }

    static String stripMarkdownFences(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.startsWith("```")) {
            int firstNewline = t.indexOf('\n');
            if (firstNewline > 0) {
                t = t.substring(firstNewline + 1);
            }
            if (t.endsWith("```")) {
                t = t.substring(0, t.length() - 3);
            }
        }
        return t.trim();
    }
}
