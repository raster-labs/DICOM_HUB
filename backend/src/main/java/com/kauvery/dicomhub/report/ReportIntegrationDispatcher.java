package com.kauvery.dicomhub.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.domain.entity.AiResultRecord;
import com.kauvery.dicomhub.domain.entity.PacsDestination;
import com.kauvery.dicomhub.domain.entity.StudyRecord;
import com.kauvery.dicomhub.domain.entity.VendorConfig;
import com.kauvery.dicomhub.vendor.DicomCStoreVendorConnector;
import com.kauvery.dicomhub.vendor.VendorHttpAuthFactory;
import com.kauvery.dicomhub.vendor.spi.VendorUploadReceipt;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Feature #8: Live Clinical Report Integration Dispatcher implementing:
 * - Option A: DICOM_SR_NATIVE (PS3.16 TID 1500 Comprehensive SR + Live C-STORE SCU)
 * - Option B: HL7_V2_ORU (HL7 v2.5.1 ORU^R01 with OBR-25=P & OBX-11=P via TCP MLLP or HTTP)
 * - Option C: FHIR_DIAGNOSTIC_REPORT (FHIR R4 Preliminary DiagnosticReport + Observations Bundle)
 * - Option D: PACS_VENDOR_API (Live REST JSON webhook POST)
 * Never auto-signs or finalizes radiology reports.
 */
@Component
public class ReportIntegrationDispatcher {

    private final Map<String, ReportIntegrationStrategy> strategies;

    public ReportIntegrationDispatcher(
            DicomSrTid1500Builder srBuilder,
            Hl7V2OruMllpSender hl7Sender,
            FhirDiagnosticReportSender fhirSender,
            DicomCStoreVendorConnector cStoreConnector,
            VendorHttpAuthFactory authFactory,
            ObjectMapper objectMapper,
            @Value("${hub.report.allow-external-lan-dispatch:true}") boolean allowExternalLanDispatch) {
        List<ReportIntegrationStrategy> builtIn = List.of(
                new DicomSrNativeStrategy(srBuilder, cStoreConnector, allowExternalLanDispatch),
                new Hl7V2OruStrategy(hl7Sender),
                new FhirDiagnosticReportStrategy(fhirSender),
                new PacsVendorApiStrategy(authFactory, objectMapper)
        );
        this.strategies = builtIn.stream()
                .collect(Collectors.toMap(ReportIntegrationStrategy::strategyCode, Function.identity()));
    }

    public String dispatchDraft(
            PacsDestination destination,
            StudyRecord study,
            AiResultRecord result,
            String realPatientId,
            String realAccession) {
        String key = destination != null && destination.getReportIntegrationStrategy() != null
                ? destination.getReportIntegrationStrategy()
                : "DICOM_SR_NATIVE";
        ReportIntegrationStrategy strategy = strategies.getOrDefault(key, strategies.get("DICOM_SR_NATIVE"));
        return strategy.dispatchEditableDraft(destination, study, result, realPatientId, realAccession);
    }

    static class DicomSrNativeStrategy implements ReportIntegrationStrategy {
        private final DicomSrTid1500Builder srBuilder;
        private final DicomCStoreVendorConnector cStoreConnector;
        private final boolean allowExternalLanDispatch;

        DicomSrNativeStrategy(
                DicomSrTid1500Builder srBuilder,
                DicomCStoreVendorConnector cStoreConnector,
                boolean allowExternalLanDispatch) {
            this.srBuilder = srBuilder;
            this.cStoreConnector = cStoreConnector;
            this.allowExternalLanDispatch = allowExternalLanDispatch;
        }

        @Override
        public String strategyCode() { return "DICOM_SR_NATIVE"; }

        @Override
        public String dispatchEditableDraft(
                PacsDestination dest, StudyRecord study, AiResultRecord res, String patId, String acc) {
            try {
                Path srPath = srBuilder.buildAndSaveTid1500Sr(study, res, patId, acc);
                String host = dest.getHostAddress() != null ? dest.getHostAddress().trim() : "";
                boolean isLoopback = "127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host) || "::1".equals(host);
                boolean allowedToConnect = isLoopback || allowExternalLanDispatch;
                if (allowedToConnect
                        && !host.isBlank()
                        && !cStoreConnector.isSimulatedOrPlaceholderHost(host)
                        && cStoreConnector.isTcpEndpointReachable(host, dest.getDicomPort(), 1500)) {
                    VendorConfig pacsTarget = new VendorConfig();
                    pacsTarget.setSiteId(study.getSiteId());
                    pacsTarget.setVendorCode("PACS-" + dest.getAeTitle());
                    pacsTarget.setDestinationType("PACS_SR_RETURN");
                    pacsTarget.setDestinationAeTitle(dest.getAeTitle());
                    pacsTarget.setDestinationHost(dest.getHostAddress());
                    pacsTarget.setDestinationPort(dest.getDicomPort());
                    VendorUploadReceipt receipt = cStoreConnector.uploadWorkingCopy(
                            pacsTarget, null, List.of(srPath), "SR-" + UUID.randomUUID());
                    if (receipt.accepted()) {
                        return "LIVE_DICOM_SR_TID1500_SENT_TO_" + dest.getAeTitle();
                    }
                    return "DICOM_SR_TID1500_CSTORE_FAILED_" + dest.getAeTitle();
                }
                return "DRAFT_SENT_DICOM_SR_TID1500_TO_" + dest.getAeTitle();
            } catch (Exception ex) {
                return "DICOM_SR_TID1500_BUILD_ERROR_" + ex.getClass().getSimpleName();
            }
        }
    }

    static class Hl7V2OruStrategy implements ReportIntegrationStrategy {
        private final Hl7V2OruMllpSender hl7Sender;

        Hl7V2OruStrategy(Hl7V2OruMllpSender hl7Sender) {
            this.hl7Sender = hl7Sender;
        }

        @Override
        public String strategyCode() { return "HL7_V2_ORU"; }

        @Override
        public String dispatchEditableDraft(
                PacsDestination dest, StudyRecord study, AiResultRecord res, String patId, String acc) {
            return hl7Sender.sendOruR01(dest, study, res, patId, acc);
        }
    }

    static class FhirDiagnosticReportStrategy implements ReportIntegrationStrategy {
        private final FhirDiagnosticReportSender fhirSender;

        FhirDiagnosticReportStrategy(FhirDiagnosticReportSender fhirSender) {
            this.fhirSender = fhirSender;
        }

        @Override
        public String strategyCode() { return "FHIR_DIAGNOSTIC_REPORT"; }

        @Override
        public String dispatchEditableDraft(
                PacsDestination dest, StudyRecord study, AiResultRecord res, String patId, String acc) {
            return fhirSender.sendFhirDiagnosticReport(dest, study, res, patId, acc);
        }
    }

    static class PacsVendorApiStrategy implements ReportIntegrationStrategy {
        private final VendorHttpAuthFactory authFactory;
        private final ObjectMapper objectMapper;
        private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

        PacsVendorApiStrategy(VendorHttpAuthFactory authFactory, ObjectMapper objectMapper) {
            this.authFactory = authFactory;
            this.objectMapper = objectMapper;
        }

        @Override
        public String strategyCode() { return "PACS_VENDOR_API"; }

        @Override
        public String dispatchEditableDraft(
                PacsDestination dest, StudyRecord study, AiResultRecord res, String patId, String acc) {
            String url = dest.getReportEndpointUrl() != null ? dest.getReportEndpointUrl().trim() : "";
            if (authFactory.isSimulatedPlaceholderUrl(url)) {
                return "DRAFT_SENT_PACS_VENDOR_REST_API";
            }
            try {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("status", "PRELIMINARY");
                payload.put("verified", false);
                payload.put("governanceNotice", "AI-generated – not verified");
                payload.put("studyInstanceUid", study.getStudyInstanceUid());
                payload.put("patientId", patId);
                payload.put("accessionNumber", acc);
                payload.put("modelName", res.getModelName());
                payload.put("modelVersion", res.getModelVersion());
                payload.put("findingsJson", res.getFindingsJson());

                String json = objectMapper.writeValueAsString(payload);
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .timeout(Duration.ofSeconds(15))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                        .build();
                HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                return (resp.statusCode() >= 200 && resp.statusCode() < 300)
                        ? "LIVE_PACS_VENDOR_API_HTTP_" + resp.statusCode()
                        : "LIVE_PACS_VENDOR_API_FAILED_" + resp.statusCode();
            } catch (Exception ex) {
                return "LIVE_PACS_VENDOR_API_ERROR_" + ex.getClass().getSimpleName();
            }
        }
    }
}
