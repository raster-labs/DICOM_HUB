package com.kauvery.dicomhub.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.domain.entity.AiResultRecord;
import com.kauvery.dicomhub.domain.entity.PacsDestination;
import com.kauvery.dicomhub.domain.entity.StudyRecord;
import com.kauvery.dicomhub.vendor.VendorHttpAuthFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Feature #8: Live FHIR R4 DiagnosticReport + Observation Transaction Bundle Sender.
 * Strictly sets status="preliminary" (never "final") and embeds "AI-generated – not verified" notice.
 */
@Service
public class FhirDiagnosticReportSender {

    private final VendorHttpAuthFactory authFactory;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public FhirDiagnosticReportSender(VendorHttpAuthFactory authFactory, ObjectMapper objectMapper) {
        this.authFactory = authFactory;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    }

    public String buildFhirR4BundleJson(
            StudyRecord study,
            AiResultRecord result,
            String realPatientId,
            String realAccession) throws Exception {

        String patId = realPatientId != null ? realPatientId : study.getPatientId();
        String acc = realAccession != null ? realAccession : study.getAccessionNumber();
        String issued = OffsetDateTime.now().toString();

        List<Map<String, Object>> bundleEntries = new ArrayList<>();
        List<Map<String, Object>> obsRefs = new ArrayList<>();
        String impressionDraft = "";

        if (result.getFindingsJson() != null && !result.getFindingsJson().isBlank()) {
            try {
                JsonNode root = objectMapper.readTree(result.getFindingsJson());
                impressionDraft = root.path("impression_draft").asText(root.path("impression").asText(""));
                JsonNode findings = root.get("findings");
                if (findings != null && findings.isArray()) {
                    int idx = 0;
                    for (JsonNode f : findings) {
                        idx++;
                        String obsUuid = "urn:uuid:" + UUID.randomUUID();
                        String label = f.path("label").asText(f.path("region").asText(f.path("type").asText("AI Finding #" + idx)));
                        String sev = f.path("severity").asText("INFO");
                        String obsText = f.path("observation").asText(f.path("description").asText(""));
                        double conf = f.has("confidence") ? f.get("confidence").asDouble(0.0) : f.path("score").asDouble(0.0);

                        Map<String, Object> obs = new LinkedHashMap<>();
                        obs.put("resourceType", "Observation");
                        obs.put("status", "preliminary");
                        obs.put("code", Map.of("text", label));
                        obs.put("subject", Map.of("reference", "Patient/" + patId));
                        obs.put("valueString", "[" + sev + " · conf=" + String.format("%.2f", conf) + "] " + obsText);

                        bundleEntries.add(Map.of(
                                "fullUrl", obsUuid,
                                "resource", obs,
                                "request", Map.of("method", "POST", "url", "Observation")));
                        obsRefs.add(Map.of("reference", obsUuid, "display", label));
                    }
                }
            } catch (Exception ignored) {
            }
        }

        String conclusion = "AI-generated – not verified ("
                + (result.getModelName() != null ? result.getModelName() : "AI Model") + " "
                + (result.getModelVersion() != null ? result.getModelVersion() : "") + "). "
                + (!impressionDraft.isBlank() ? impressionDraft : "Preliminary AI findings attached for radiologist review.");

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("resourceType", "DiagnosticReport");
        report.put("status", "preliminary"); // NEVER final
        report.put("identifier", List.of(
                Map.of("system", "urn:kauvery:accession", "value", acc != null ? acc : ""),
                Map.of("system", "urn:dicom:uid", "value", "urn:oid:" + study.getStudyInstanceUid())));
        report.put("category", List.of(Map.of("coding", List.of(Map.of(
                "system", "http://terminology.hl7.org/CodeSystem/v2-0074",
                "code", "RAD",
                "display", "Radiology")))));
        report.put("code", Map.of("text",
                (study.getModality() != null ? study.getModality() + " " : "")
                        + (study.getStudyDescription() != null ? study.getStudyDescription() : "Imaging Study")));
        report.put("subject", Map.of(
                "reference", "Patient/" + patId,
                "display", study.getPatientName() != null ? study.getPatientName() : patId));
        report.put("issued", issued);
        report.put("conclusion", conclusion);
        if (!obsRefs.isEmpty()) {
            report.put("result", obsRefs);
        }

        bundleEntries.add(Map.of(
                "fullUrl", "urn:uuid:" + UUID.randomUUID(),
                "resource", report,
                "request", Map.of("method", "POST", "url", "DiagnosticReport")));

        Map<String, Object> bundle = new LinkedHashMap<>();
        bundle.put("resourceType", "Bundle");
        bundle.put("type", "transaction");
        bundle.put("timestamp", issued);
        bundle.put("entry", bundleEntries);

        return objectMapper.writeValueAsString(bundle);
    }

    public String sendFhirDiagnosticReport(
            PacsDestination dest,
            StudyRecord study,
            AiResultRecord result,
            String realPatientId,
            String realAccession) {

        String endpoint = dest.getReportEndpointUrl() != null ? dest.getReportEndpointUrl().trim() : "";
        try {
            String bundleJson = buildFhirR4BundleJson(study, result, realPatientId, realAccession);
            if (authFactory.isSimulatedPlaceholderUrl(endpoint)) {
                return "DRAFT_SENT_FHIR_R4_DIAGNOSTIC_REPORT_PRELIMINARY";
            }

            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/fhir+json; charset=utf-8")
                    .header("Accept", "application/fhir+json, application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(bundleJson, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                return "LIVE_FHIR_R4_HTTP_" + resp.statusCode() + "_PRELIMINARY";
            }
            return "LIVE_FHIR_R4_FAILED_HTTP_" + resp.statusCode();
        } catch (Exception ex) {
            return "LIVE_FHIR_R4_ERROR_" + ex.getClass().getSimpleName();
        }
    }
}
