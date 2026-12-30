package com.kauvery.dicomhub.vendor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.config.HubProperties;
import com.kauvery.dicomhub.dicom.DicomWorkflowOrchestratorService;
import com.kauvery.dicomhub.domain.entity.PseudonymMapping;
import com.kauvery.dicomhub.domain.entity.VendorConfig;
import com.kauvery.dicomhub.domain.entity.VendorDeliveryJob;
import com.kauvery.dicomhub.domain.repository.PseudonymMappingRepository;
import com.kauvery.dicomhub.domain.repository.VendorConfigRepository;
import com.kauvery.dicomhub.domain.repository.VendorDeliveryJobRepository;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Feature #6: Asynchronous AI Vendor Result Polling Worker.
 * Periodically polls VENDOR_ACCEPTED / PROCESSING jobs for vendors configured with
 * resultPollingEnabled=true and feeds completed findings directly into receiveAndReturnAiResult().
 */
@Service
public class AsyncVendorResultPollerService {

    private static final Logger log = LoggerFactory.getLogger(AsyncVendorResultPollerService.class);

    private final HubProperties hubProperties;
    private final VendorDeliveryJobRepository jobRepository;
    private final VendorConfigRepository vendorConfigRepository;
    private final PseudonymMappingRepository pseudonymMappingRepository;
    private final VendorHttpAuthFactory authFactory;
    private final DicomWorkflowOrchestratorService orchestratorService;
    private final ObjectMapper objectMapper;

    public AsyncVendorResultPollerService(
            HubProperties hubProperties,
            VendorDeliveryJobRepository jobRepository,
            VendorConfigRepository vendorConfigRepository,
            PseudonymMappingRepository pseudonymMappingRepository,
            VendorHttpAuthFactory authFactory,
            DicomWorkflowOrchestratorService orchestratorService,
            ObjectMapper objectMapper) {
        this.hubProperties = hubProperties;
        this.jobRepository = jobRepository;
        this.vendorConfigRepository = vendorConfigRepository;
        this.pseudonymMappingRepository = pseudonymMappingRepository;
        this.authFactory = authFactory;
        this.orchestratorService = orchestratorService;
        this.objectMapper = objectMapper;
    }

    @Scheduled(fixedDelayString = "${hub.workers.result-poll-ms:30000}")
    public void scheduledPollCycle() {
        String role = hubProperties.role() != null ? hubProperties.role().toLowerCase(Locale.ROOT) : "all";
        if (!"all".equals(role) && !"result-receiver".equals(role)) {
            return;
        }
        pollPendingVendorJobs();
    }

    public int pollPendingVendorJobs() {
        List<VendorDeliveryJob> candidates = jobRepository.findByStatusInOrderByUpdatedAtAsc(
                List.of("VENDOR_ACCEPTED", "PROCESSING"));
        int completed = 0;

        for (VendorDeliveryJob job : candidates) {
            Optional<VendorConfig> vendorOpt = vendorConfigRepository.findById(job.getVendorId());
            if (vendorOpt.isEmpty()) {
                continue;
            }
            VendorConfig vendor = vendorOpt.get();
            if (!vendor.isResultPollingEnabled()
                    || vendor.getResultPollUrl() == null
                    || vendor.getResultPollUrl().isBlank()
                    || authFactory.isSimulatedPlaceholderUrl(vendor.getResultPollUrl())) {
                continue;
            }

            try {
                if (pollSingleJob(vendor, job)) {
                    completed++;
                }
            } catch (Exception ex) {
                log.warn("Result polling failed for job {} (vendor {}): {}", job.getId(), vendor.getVendorCode(), ex.getMessage());
            }
        }
        return completed;
    }

    public boolean pollSingleJob(VendorConfig vendor, VendorDeliveryJob job) throws Exception {
        String rawUrl = vendor.getResultPollUrl().trim()
                .replace("{vendorJobId}", job.getVendorJobId() != null ? job.getVendorJobId() : "")
                .replace("{jobId}", job.getId().toString());
        HttpClient client = authFactory.buildHttpClient(vendor);
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(rawUrl))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .GET();
        authFactory.applyAuthHeaders(reqBuilder, vendor, client);

        HttpResponse<String> resp = client.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300 || resp.body() == null || resp.body().isBlank()) {
            return false;
        }

        JsonNode root = objectMapper.readTree(resp.body());
        String status = root.path("status").asText("").toUpperCase(Locale.ROOT);
        if (!"COMPLETED".equals(status) && !"READY".equals(status) && !"RESULT_AVAILABLE".equals(status)) {
            return false;
        }

        String resultType = root.path("resultType").asText("DICOM_SR");
        String modelName = root.path("modelName").asText(vendor.getAiModelName() != null ? vendor.getAiModelName() : vendor.getVendorName());
        String modelVersion = root.path("modelVersion").asText("v1.0");
        String findingsJson = root.has("findingsJson")
                ? (root.get("findingsJson").isTextual() ? root.get("findingsJson").asText() : root.get("findingsJson").toString())
                : resp.body();

        String pseudoStudyUid = root.path("pseudoStudyUid").asText("");
        if (pseudoStudyUid.isBlank()) {
            pseudoStudyUid = pseudonymMappingRepository
                    .findBySiteIdAndStudyIdAndVendorId(job.getSiteId(), job.getStudyId(), job.getVendorId())
                    .map(PseudonymMapping::getPseudoStudyUid)
                    .orElse("");
        }

        orchestratorService.receiveAndReturnAiResult(
                job.getSiteId(),
                job.getId(),
                pseudoStudyUid,
                resultType,
                modelName,
                modelVersion,
                findingsJson);
        return true;
    }
}
