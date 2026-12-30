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
 * Feature #9: Pure-Java Google Gemini Vision REST Adapter (generateContent).
 * Sends lossless PNG slices as inlineData parts and requests structured JSON output.
 */
@Component
public class GeminiVisionAdapter {

    private final VendorHttpAuthFactory authFactory;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public GeminiVisionAdapter(VendorHttpAuthFactory authFactory, ObjectMapper objectMapper) {
        this.authFactory = authFactory;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
    }

    public String invokeGeminiVision(
            LlmApprovedModel model,
            String sanitizedPrompt,
            List<Path> sliceImagePaths) throws Exception {

        String endpoint = model.getApiEndpointUrl().trim();
        String apiKey = authFactory.decryptSecretIfNeeded(model.getApiKeyEnc());
        int maxSlices = Math.max(1, model.getMaxSlicesPerRequest());

        List<Map<String, Object>> parts = new ArrayList<>();
        parts.add(Map.of("text",
                "Respond strictly in valid JSON with keys: findings (array of {label, observation, severity, confidence}), "
                        + "urgency_level (ROUTINE|URGENT|STAT), impression_draft. Never include patient identifiers.\n\n"
                        + sanitizedPrompt));

        if (sliceImagePaths != null) {
            int added = 0;
            for (Path imgPath : sliceImagePaths) {
                if (added >= maxSlices) {
                    break;
                }
                if (imgPath != null && Files.exists(imgPath)) {
                    String b64 = Base64.getEncoder().encodeToString(Files.readAllBytes(imgPath));
                    parts.add(Map.of("inlineData", Map.of(
                            "mimeType", "image/png",
                            "data", b64)));
                    added++;
                }
            }
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("contents", List.of(Map.of("role", "user", "parts", parts)));
        body.put("generationConfig", Map.of(
                "temperature", model.getTemperature(),
                "responseMimeType", "application/json"));

        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body), StandardCharsets.UTF_8));

        if (!apiKey.isBlank()) {
            reqBuilder.header("x-goog-api-key", apiKey);
        }

        HttpResponse<String> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("Gemini Vision HTTP " + resp.statusCode() + ": " + resp.body());
        }

        JsonNode root = objectMapper.readTree(resp.body());
        String text = root.path("candidates").path(0).path("content").path("parts").path(0).path("text").asText("");
        if (text.isBlank() && root.has("findings")) {
            text = resp.body();
        }
        return OpenAiCompatibleVisionAdapter.stripMarkdownFences(text);
    }
}
