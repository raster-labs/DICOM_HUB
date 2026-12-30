package com.kauvery.dicomhub.alerts;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.domain.entity.AlertDeliveryLog;
import com.kauvery.dicomhub.domain.entity.AlertNotificationChannel;
import com.kauvery.dicomhub.domain.repository.AlertDeliveryLogRepository;
import com.kauvery.dicomhub.domain.repository.AlertNotificationChannelRepository;
import com.kauvery.dicomhub.vendor.VendorHttpAuthFactory;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Feature #13: Multi-Channel External Alert Notification Dispatcher.
 * Delivers privacy-safe operational & STAT clinical alerts via:
 * - WEBHOOK (JSON POST + optional Bearer/HMAC-SHA256 signature)
 * - SLACK (Incoming Webhook Block Kit JSON)
 * - TEAMS (Microsoft Teams Adaptive MessageCard JSON)
 * - EMAIL_SMTP (Pure-Java RFC 5321 SMTP socket delivery)
 * Includes per-channel deduplication cooldown to prevent alert storms.
 */
@Service
public class AlertNotificationDispatcher {

    private static final Logger log = LoggerFactory.getLogger(AlertNotificationDispatcher.class);
    private static final long DEDUP_COOLDOWN_SECONDS = 60L;

    private final AlertNotificationChannelRepository channelRepository;
    private final AlertDeliveryLogRepository deliveryLogRepository;
    private final VendorHttpAuthFactory authFactory;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Map<String, Instant> cooldownCache = new ConcurrentHashMap<>();

    public AlertNotificationDispatcher(
            AlertNotificationChannelRepository channelRepository,
            AlertDeliveryLogRepository deliveryLogRepository,
            VendorHttpAuthFactory authFactory,
            ObjectMapper objectMapper) {
        this.channelRepository = channelRepository;
        this.deliveryLogRepository = deliveryLogRepository;
        this.authFactory = authFactory;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    public List<AlertDeliveryLog> dispatchEvent(
            UUID siteId,
            String eventType,
            String severity,
            String title,
            String summary,
            String dedupKey,
            Map<String, Object> metadata) {

        List<AlertNotificationChannel> channels = channelRepository.findBySiteIdAndActiveTrue(siteId);
        List<AlertDeliveryLog> logs = new ArrayList<>();

        for (AlertNotificationChannel channel : channels) {
            if (!matchesTriggerEvent(channel.getTriggerEvents(), eventType)) {
                continue;
            }
            String ck = channel.getId() + "|" + eventType + "|" + (dedupKey != null ? dedupKey : "");
            Instant lastSent = cooldownCache.get(ck);
            if (lastSent != null && lastSent.plusSeconds(DEDUP_COOLDOWN_SECONDS).isAfter(Instant.now())) {
                continue;
            }
            AlertDeliveryLog entry = deliverToChannel(channel, eventType, severity, title, summary, metadata);
            if ("DELIVERED".equals(entry.getOutcome())) {
                cooldownCache.put(ck, Instant.now());
            }
            logs.add(entry);
        }
        return logs;
    }

    public AlertDeliveryLog sendTestAlert(AlertNotificationChannel channel, String actorUsername) {
        return deliverToChannel(
                channel,
                "TEST_ALERT",
                "INFO",
                "DICOM Hub Alert Channel Verification",
                "Test alert triggered by @" + (actorUsername != null ? actorUsername : "admin")
                        + " for channel '" + channel.getChannelName() + "' (" + channel.getChannelType() + ").",
                Map.of(
                        "siteId", channel.getSiteId().toString(),
                        "channelId", channel.getId().toString(),
                        "channelType", channel.getChannelType(),
                        "test", true));
    }

    private AlertDeliveryLog deliverToChannel(
            AlertNotificationChannel channel,
            String eventType,
            String severity,
            String title,
            String summary,
            Map<String, Object> metadata) {

        AlertDeliveryLog logRow = new AlertDeliveryLog();
        logRow.setId(UUID.randomUUID());
        logRow.setSiteId(channel.getSiteId());
        logRow.setChannelId(channel.getId());
        logRow.setEventType(eventType);
        logRow.setSeverity(severity != null ? severity.toUpperCase(Locale.ROOT) : "WARNING");
        logRow.setPayloadSummary(title + " — " + summary);
        logRow.setSentAt(OffsetDateTime.now());

        String type = channel.getChannelType() != null
                ? channel.getChannelType().trim().toUpperCase(Locale.ROOT)
                : "WEBHOOK";

        try {
            switch (type) {
                case "SLACK" -> deliverHttpJson(channel, buildSlackPayload(eventType, severity, title, summary, metadata), logRow);
                case "TEAMS" -> deliverHttpJson(channel, buildTeamsPayload(eventType, severity, title, summary, metadata), logRow);
                case "EMAIL_SMTP" -> deliverSmtpEmail(channel, eventType, severity, title, summary, logRow);
                default -> deliverHttpJson(channel, buildWebhookPayload(channel.getSiteId(), eventType, severity, title, summary, metadata), logRow);
            }
        } catch (Exception ex) {
            logRow.setOutcome("FAILED");
            logRow.setErrorMessage(ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
            log.warn("Alert delivery failed on channel {} ({}): {}", channel.getChannelName(), type, logRow.getErrorMessage());
        }

        return deliveryLogRepository.save(logRow);
    }

    private void deliverHttpJson(AlertNotificationChannel channel, Map<String, Object> payload, AlertDeliveryLog logRow) throws Exception {
        String url = channel.getTargetEndpoint() != null ? channel.getTargetEndpoint().trim() : "";
        if (url.isBlank()) {
            throw new IllegalArgumentException("Target endpoint URL is empty");
        }
        String jsonBody = objectMapper.writeValueAsString(payload);

        if (authFactory.isSimulatedPlaceholderUrl(url)) {
            logRow.setHttpStatus(200);
            logRow.setOutcome("DELIVERED");
            logRow.setErrorMessage("Simulated delivery to placeholder URL: " + url);
            return;
        }

        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(12))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("X-DicomHub-Event", logRow.getEventType())
                .header("X-DicomHub-Severity", logRow.getSeverity())
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));

        String secret = authFactory.decryptSecretIfNeeded(channel.getAuthSecretEnc());
        if (!secret.isBlank()) {
            reqBuilder.header("Authorization", "Bearer " + secret);
            reqBuilder.header("X-DicomHub-Signature-256", "sha256=" + hmacSha256Hex(secret, jsonBody));
        }

        HttpResponse<String> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
        logRow.setHttpStatus(resp.statusCode());
        if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
            logRow.setOutcome("DELIVERED");
        } else {
            logRow.setOutcome("FAILED");
            logRow.setErrorMessage("HTTP " + resp.statusCode() + ": " + truncate(resp.body(), 240));
        }
    }

    private void deliverSmtpEmail(
            AlertNotificationChannel channel,
            String eventType,
            String severity,
            String title,
            String summary,
            AlertDeliveryLog logRow) throws Exception {

        String host = channel.getSmtpHost() != null ? channel.getSmtpHost().trim() : "";
        int port = channel.getSmtpPort() != null && channel.getSmtpPort() > 0 ? channel.getSmtpPort() : 25;
        String from = channel.getSmtpFrom() != null && !channel.getSmtpFrom().isBlank()
                ? channel.getSmtpFrom().trim() : "dicomhub@kauveryhospital.local";
        String recipientsRaw = channel.getRecipients() != null ? channel.getRecipients().trim() : "";

        if (host.isBlank() || recipientsRaw.isBlank()) {
            throw new IllegalArgumentException("SMTP host and recipients are required for EMAIL_SMTP channel");
        }
        if (host.startsWith("10.10.") || host.endsWith(".invalid") || host.endsWith(".example.com")) {
            logRow.setHttpStatus(250);
            logRow.setOutcome("DELIVERED");
            logRow.setErrorMessage("Simulated SMTP delivery to placeholder host: " + host + ":" + port);
            return;
        }

        List<String> rcpts = Arrays.stream(recipientsRaw.split("[,;\\s]+"))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .toList();

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 5000);
            socket.setSoTimeout(10000);
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));

            expectSmtpCode(readSmtpResponse(in), "220");
            sendSmtpCmd(out, "EHLO dicomhub.local");
            expectSmtpCode(readSmtpResponse(in), "250");

            String smtpUser = channel.getSmtpUsername() != null ? channel.getSmtpUsername().trim() : "";
            String smtpPass = authFactory.decryptSecretIfNeeded(channel.getAuthSecretEnc());
            if (!smtpUser.isBlank() && !smtpPass.isBlank()) {
                sendSmtpCmd(out, "AUTH LOGIN");
                String authResp = readSmtpResponse(in);
                if (authResp.startsWith("334")) {
                    sendSmtpCmd(out, Base64.getEncoder().encodeToString(smtpUser.getBytes(StandardCharsets.UTF_8)));
                    expectSmtpCode(readSmtpResponse(in), "334");
                    sendSmtpCmd(out, Base64.getEncoder().encodeToString(smtpPass.getBytes(StandardCharsets.UTF_8)));
                    expectSmtpCode(readSmtpResponse(in), "235");
                }
            }

            sendSmtpCmd(out, "MAIL FROM:<" + from + ">");
            expectSmtpCode(readSmtpResponse(in), "250");
            for (String r : rcpts) {
                sendSmtpCmd(out, "RCPT TO:<" + r + ">");
                String rcptResp = readSmtpResponse(in);
                if (!rcptResp.startsWith("250") && !rcptResp.startsWith("251")) {
                    throw new IllegalStateException("SMTP RCPT rejected: " + rcptResp);
                }
            }
            sendSmtpCmd(out, "DATA");
            expectSmtpCode(readSmtpResponse(in), "354");

            out.write("From: " + from + "\r\n");
            out.write("To: " + String.join(", ", rcpts) + "\r\n");
            out.write("Subject: [" + severity + "] DICOM Hub - " + title + "\r\n");
            out.write("Content-Type: text/plain; charset=UTF-8\r\n\r\n");
            out.write("Event: " + eventType + "\r\n");
            out.write("Severity: " + severity + "\r\n");
            out.write("Summary: " + summary + "\r\n");
            out.write("Timestamp: " + OffsetDateTime.now() + "\r\n");
            out.write("\r\n.\r\n");
            out.flush();
            expectSmtpCode(readSmtpResponse(in), "250");

            sendSmtpCmd(out, "QUIT");
            readSmtpResponse(in);

            logRow.setHttpStatus(250);
            logRow.setOutcome("DELIVERED");
        }
    }

    private static void sendSmtpCmd(BufferedWriter out, String cmd) throws Exception {
        out.write(cmd + "\r\n");
        out.flush();
    }

    private static String readSmtpResponse(BufferedReader in) throws Exception {
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = in.readLine()) != null) {
            sb.append(line).append('\n');
            if (line.length() < 4 || line.charAt(3) != '-') {
                break;
            }
        }
        return sb.toString().trim();
    }

    private static void expectSmtpCode(String response, String expectedPrefix) {
        if (response == null || !response.startsWith(expectedPrefix)) {
            throw new IllegalStateException("Unexpected SMTP response (expected " + expectedPrefix + "): " + response);
        }
    }

    private Map<String, Object> buildWebhookPayload(
            UUID siteId, String eventType, String severity, String title, String summary, Map<String, Object> metadata) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("source", "DICOM_HUB");
        payload.put("siteId", siteId.toString());
        payload.put("eventType", eventType);
        payload.put("severity", severity);
        payload.put("title", title);
        payload.put("summary", summary);
        payload.put("timestamp", OffsetDateTime.now().toString());
        if (metadata != null && !metadata.isEmpty()) {
            payload.put("metadata", metadata);
        }
        return payload;
    }

    private Map<String, Object> buildSlackPayload(
            String eventType, String severity, String title, String summary, Map<String, Object> metadata) {
        String icon = "CRITICAL".equalsIgnoreCase(severity) || "STAT".equalsIgnoreCase(severity) ? "🚨" : "⚠️";
        return Map.of(
                "text", icon + " [" + severity + "] " + title + " — " + summary,
                "blocks", List.of(
                        Map.of("type", "header", "text", Map.of("type", "plain_text", "text", icon + " " + title)),
                        Map.of("type", "section", "text", Map.of(
                                "type", "mrkdwn",
                                "text", "*Event:* `" + eventType + "` | *Severity:* `" + severity + "`\n" + summary))
                ));
    }

    private Map<String, Object> buildTeamsPayload(
            String eventType, String severity, String title, String summary, Map<String, Object> metadata) {
        String themeColor = "CRITICAL".equalsIgnoreCase(severity) || "STAT".equalsIgnoreCase(severity) ? "E11D48" : "F59E0B";
        return Map.of(
                "@type", "MessageCard",
                "@context", "http://schema.org/extensions",
                "themeColor", themeColor,
                "summary", title,
                "sections", List.of(Map.of(
                        "activityTitle", "[" + severity + "] " + title,
                        "activitySubtitle", "DICOM Hub Event: " + eventType,
                        "text", summary)));
    }

    private static boolean matchesTriggerEvent(String configuredEvents, String eventType) {
        if (configuredEvents == null || configuredEvents.isBlank()) {
            return false;
        }
        String upperEvent = eventType.toUpperCase(Locale.ROOT);
        for (String tok : configuredEvents.split("[,;\\s]+")) {
            String t = tok.trim().toUpperCase(Locale.ROOT);
            if ("ALL".equals(t) || "*".equals(t) || t.equals(upperEvent)) {
                return true;
            }
        }
        return false;
    }

    private static String hmacSha256Hex(String secret, String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
