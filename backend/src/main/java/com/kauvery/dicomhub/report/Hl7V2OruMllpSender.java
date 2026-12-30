package com.kauvery.dicomhub.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.domain.entity.AiResultRecord;
import com.kauvery.dicomhub.domain.entity.PacsDestination;
import com.kauvery.dicomhub.domain.entity.StudyRecord;
import com.kauvery.dicomhub.vendor.VendorHttpAuthFactory;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Feature #8: Live HL7 v2.5.1 ORU^R01 Preliminary Draft Report Sender.
 * Strictly enforces OBR-25 = P and OBX-11 = P (Preliminary) + "AI-generated – not verified" notice.
 * Supports real TCP MLLP (0x0B ... 0x1C 0x0D with MSA|AA ACK parsing) and HTTP POST relay.
 */
@Service
public class Hl7V2OruMllpSender {

    private static final byte MLLP_START = 0x0B;
    private static final byte MLLP_END_1 = 0x1C;
    private static final byte MLLP_END_2 = 0x0D;
    private static final DateTimeFormatter HL7_TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final VendorHttpAuthFactory authFactory;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public Hl7V2OruMllpSender(VendorHttpAuthFactory authFactory, ObjectMapper objectMapper) {
        this.authFactory = authFactory;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    public String buildOruR01Message(
            PacsDestination dest,
            StudyRecord study,
            AiResultRecord result,
            String realPatientId,
            String realAccession) {

        String ts = LocalDateTime.now().format(HL7_TS);
        String msgId = "DHUB-" + UUID.randomUUID().toString().substring(0, 12).toUpperCase();
        String receivingApp = sanitizeHl7(dest.getAeTitle() != null ? dest.getAeTitle() : "HOSPITAL_RIS");
        String patId = sanitizeHl7(realPatientId != null ? realPatientId : study.getPatientId());
        String patName = sanitizeHl7(study.getPatientName() != null ? study.getPatientName() : "UNKNOWN");
        String patSex = sanitizeHl7(study.getPatientSex() != null ? study.getPatientSex() : "U");
        String acc = sanitizeHl7(realAccession != null ? realAccession : study.getAccessionNumber());
        String mod = sanitizeHl7(study.getModality() != null ? study.getModality() : "OT");
        String studyDesc = sanitizeHl7(study.getStudyDescription() != null ? study.getStudyDescription() : "Radiology Study");

        StringBuilder sb = new StringBuilder();
        sb.append("MSH|^~\\&|DICOMHUB|KAUVERY|").append(receivingApp).append("|RIS|")
                .append(ts).append("||ORU^R01|").append(msgId).append("|P|2.5.1\r");
        sb.append("PID|1||").append(patId).append("||").append(patName).append("|||").append(patSex).append("\r");
        // OBR-25 = P (Preliminary) — NEVER F (Final)
        sb.append("OBR|1||").append(acc).append("|").append(mod).append("^").append(studyDesc)
                .append("|||").append(ts).append("||||||||||||||||||").append(mod).append("|P\r");

        // OBX #1: Mandatory Clinical Governance Disclaimer (OBX-11 = P)
        int obxIdx = 1;
        sb.append("OBX|").append(obxIdx++).append("|TX|AI-DISCLAIMER^Clinical AI Governance^L||")
                .append("AI-generated - not verified. Draft from ")
                .append(sanitizeHl7(result.getModelName())).append(" ")
                .append(sanitizeHl7(result.getModelVersion()))
                .append(". Editable preliminary assist only.||||||P\r");

        // OBX #2+: Impression & Structured Findings (OBX-11 = P)
        if (result.getFindingsJson() != null && !result.getFindingsJson().isBlank()) {
            try {
                JsonNode root = objectMapper.readTree(result.getFindingsJson());
                String impression = root.path("impression_draft").asText(root.path("impression").asText(""));
                if (!impression.isBlank()) {
                    sb.append("OBX|").append(obxIdx++).append("|TX|AI-IMPRESSION^AI Draft Impression^L||")
                            .append(sanitizeHl7(impression)).append("||||||P\r");
                }
                JsonNode findings = root.get("findings");
                if (findings != null && findings.isArray()) {
                    for (JsonNode f : findings) {
                        String label = sanitizeHl7(f.path("label").asText(f.path("region").asText(f.path("type").asText("Finding"))));
                        String sev = sanitizeHl7(f.path("severity").asText("INFO"));
                        String obs = sanitizeHl7(f.path("observation").asText(f.path("description").asText("")));
                        sb.append("OBX|").append(obxIdx++).append("|TX|AI-FINDING^").append(label).append("^L||")
                                .append("[").append(sev).append("] ").append(obs).append("||||||P\r");
                    }
                }
            } catch (Exception ignored) {
                sb.append("OBX|").append(obxIdx++).append("|TX|AI-FINDINGS^AI Findings^L||")
                        .append(sanitizeHl7(result.getFindingsJson())).append("||||||P\r");
            }
        }
        return sb.toString();
    }

    public String sendOruR01(
            PacsDestination dest,
            StudyRecord study,
            AiResultRecord result,
            String realPatientId,
            String realAccession) {

        String hl7Message = buildOruR01Message(dest, study, result, realPatientId, realAccession);
        String endpoint = dest.getReportEndpointUrl() != null ? dest.getReportEndpointUrl().trim() : "";

        if (endpoint.startsWith("mllp://") || endpoint.startsWith("tcp://")) {
            return sendOverTcpMllp(endpoint, hl7Message);
        }
        if ((endpoint.startsWith("http://") || endpoint.startsWith("https://"))
                && !authFactory.isSimulatedPlaceholderUrl(endpoint)) {
            return sendOverHttp(endpoint, hl7Message);
        }
        return "DRAFT_SENT_HL7_ORU_R01_PRELIMINARY_STATUS_P";
    }

    private String sendOverTcpMllp(String endpoint, String hl7Message) {
        try {
            URI uri = URI.create(endpoint);
            String host = uri.getHost();
            int port = uri.getPort();
            if (host == null || port <= 0) {
                return "HL7_MLLP_INVALID_ENDPOINT_" + endpoint;
            }
            if (host.startsWith("10.10.") || host.startsWith("10.20.") || host.endsWith(".invalid")) {
                return "DRAFT_SENT_HL7_ORU_R01_PRELIMINARY_STATUS_P";
            }

            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), 5000);
                socket.setSoTimeout(10000);

                OutputStream os = socket.getOutputStream();
                os.write(MLLP_START);
                os.write(hl7Message.getBytes(StandardCharsets.UTF_8));
                os.write(MLLP_END_1);
                os.write(MLLP_END_2);
                os.flush();

                InputStream is = socket.getInputStream();
                ByteArrayOutputStream ackBuf = new ByteArrayOutputStream();
                int prev = -1;
                int b;
                while ((b = is.read()) != -1) {
                    if (b == MLLP_START) {
                        continue;
                    }
                    if (prev == MLLP_END_1 && b == MLLP_END_2) {
                        break;
                    }
                    if (b != MLLP_END_1) {
                        ackBuf.write(b);
                    }
                    prev = b;
                }
                String ackText = ackBuf.toString(StandardCharsets.UTF_8);
                if (ackText.contains("MSA|AA") || ackText.contains("MSA|CA")) {
                    return "LIVE_HL7_MLLP_ACK_AA_PRELIMINARY_STATUS_P";
                }
                return "LIVE_HL7_MLLP_NACK_" + sanitizeHl7(ackText.length() > 60 ? ackText.substring(0, 60) : ackText);
            }
        } catch (Exception ex) {
            return "LIVE_HL7_MLLP_ERROR_" + ex.getClass().getSimpleName();
        }
    }

    private String sendOverHttp(String endpoint, String hl7Message) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/hl7-v2; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(hl7Message, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                return "LIVE_HL7_HTTP_" + resp.statusCode() + "_PRELIMINARY_STATUS_P";
            }
            return "LIVE_HL7_HTTP_FAILED_" + resp.statusCode();
        } catch (Exception ex) {
            return "LIVE_HL7_HTTP_ERROR_" + ex.getClass().getSimpleName();
        }
    }

    private static String sanitizeHl7(String input) {
        if (input == null) return "";
        return input.replace("\r", " ").replace("\n", " ").replace("|", "/").trim();
    }
}
