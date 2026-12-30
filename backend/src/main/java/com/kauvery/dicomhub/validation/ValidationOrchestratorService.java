package com.kauvery.dicomhub.validation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.audit.AuditService;
import com.kauvery.dicomhub.deid.DicomPs315DeidentifierService;
import com.kauvery.dicomhub.deid.DicomPs315DeidentifierService.DeidentificationOutcome;
import com.kauvery.dicomhub.dicom.LiveStudyEventStreamService;
import com.kauvery.dicomhub.domain.entity.AiResultRecord;
import com.kauvery.dicomhub.domain.entity.DeidProfile;
import com.kauvery.dicomhub.domain.entity.InstanceRecord;
import com.kauvery.dicomhub.domain.entity.Site;
import com.kauvery.dicomhub.domain.entity.StudyRecord;
import com.kauvery.dicomhub.domain.entity.ValidationDataset;
import com.kauvery.dicomhub.domain.entity.ValidationDatasetItem;
import com.kauvery.dicomhub.domain.entity.ValidationRun;
import com.kauvery.dicomhub.domain.entity.ValidationRunItem;
import com.kauvery.dicomhub.domain.entity.VendorConfig;
import com.kauvery.dicomhub.domain.entity.VendorDeliveryJob;
import com.kauvery.dicomhub.domain.repository.AiResultRecordRepository;
import com.kauvery.dicomhub.domain.repository.DeidProfileRepository;
import com.kauvery.dicomhub.domain.repository.InstanceRecordRepository;
import com.kauvery.dicomhub.domain.repository.SiteRepository;
import com.kauvery.dicomhub.domain.repository.StudyRecordRepository;
import com.kauvery.dicomhub.domain.repository.ValidationDatasetItemRepository;
import com.kauvery.dicomhub.domain.repository.ValidationDatasetRepository;
import com.kauvery.dicomhub.domain.repository.ValidationRunItemRepository;
import com.kauvery.dicomhub.domain.repository.ValidationRunRepository;
import com.kauvery.dicomhub.domain.repository.VendorConfigRepository;
import com.kauvery.dicomhub.validation.ValidationMetricsCalculator.CaseScore;
import com.kauvery.dicomhub.validation.ValidationMetricsCalculator.ValidationMetricsDto;
import com.kauvery.dicomhub.vendor.GrokAiXrayVendorConnector;
import com.kauvery.dicomhub.vendor.GrokAiXrayVendorConnector.GrokVisionAnalysisOutput;
import com.kauvery.dicomhub.vendor.VendorConnectorRegistry;
import com.kauvery.dicomhub.vendor.spi.VendorUploadReceipt;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Feature #1: Privacy-Preserving Clinical Model Validation Orchestrator.
 * Executes validation datasets strictly through the on-premise DICOM PS3.15 De-identification Gate
 * in Shadow Mode (never touching clinical PACS/RIS, never leaking PHI, never altering Original Repo),
 * or evaluates cached shadow results, computing ROC/AUC/Sens/Spec/Confusion Matrix metrics.
 */
@Service
public class ValidationOrchestratorService {

    private static final Set<String> ABNORMAL_SEVERITIES = Set.of(
            "MILD", "MODERATE", "SEVERE", "CRITICAL", "HIGH", "ABNORMAL", "POSITIVE", "URGENT", "STAT");

    private final SiteRepository siteRepository;
    private final StudyRecordRepository studyRecordRepository;
    private final InstanceRecordRepository instanceRecordRepository;
    private final VendorConfigRepository vendorConfigRepository;
    private final DeidProfileRepository deidProfileRepository;
    private final AiResultRecordRepository aiResultRecordRepository;
    private final ValidationDatasetRepository datasetRepository;
    private final ValidationDatasetItemRepository datasetItemRepository;
    private final ValidationRunRepository runRepository;
    private final ValidationRunItemRepository runItemRepository;
    private final DicomPs315DeidentifierService deidentifierService;
    private final VendorConnectorRegistry vendorConnectorRegistry;
    private final GrokAiXrayVendorConnector grokConnector;
    private final ValidationMetricsCalculator metricsCalculator;
    private final AuditService auditService;
    private final LiveStudyEventStreamService liveStreamService;
    private final ObjectMapper objectMapper;

    public ValidationOrchestratorService(
            SiteRepository siteRepository,
            StudyRecordRepository studyRecordRepository,
            InstanceRecordRepository instanceRecordRepository,
            VendorConfigRepository vendorConfigRepository,
            DeidProfileRepository deidProfileRepository,
            AiResultRecordRepository aiResultRecordRepository,
            ValidationDatasetRepository datasetRepository,
            ValidationDatasetItemRepository datasetItemRepository,
            ValidationRunRepository runRepository,
            ValidationRunItemRepository runItemRepository,
            DicomPs315DeidentifierService deidentifierService,
            VendorConnectorRegistry vendorConnectorRegistry,
            GrokAiXrayVendorConnector grokConnector,
            ValidationMetricsCalculator metricsCalculator,
            AuditService auditService,
            LiveStudyEventStreamService liveStreamService,
            ObjectMapper objectMapper) {
        this.siteRepository = siteRepository;
        this.studyRecordRepository = studyRecordRepository;
        this.instanceRecordRepository = instanceRecordRepository;
        this.vendorConfigRepository = vendorConfigRepository;
        this.deidProfileRepository = deidProfileRepository;
        this.aiResultRecordRepository = aiResultRecordRepository;
        this.datasetRepository = datasetRepository;
        this.datasetItemRepository = datasetItemRepository;
        this.runRepository = runRepository;
        this.runItemRepository = runItemRepository;
        this.deidentifierService = deidentifierService;
        this.vendorConnectorRegistry = vendorConnectorRegistry;
        this.grokConnector = grokConnector;
        this.metricsCalculator = metricsCalculator;
        this.auditService = auditService;
        this.liveStreamService = liveStreamService;
        this.objectMapper = objectMapper;
    }

    public record DatasetItemInput(UUID studyId, int groundTruthLabel, String notes) {}

    public record DatasetItemViewDto(
            UUID id,
            UUID studyId,
            String patientId,
            String patientName,
            String accessionNumber,
            String modality,
            String studyDescription,
            int groundTruthLabel,
            String groundTruthSource,
            String notes,
            OffsetDateTime createdAt
    ) {}

    public record DatasetViewDto(
            UUID id,
            UUID siteId,
            String name,
            String description,
            String modality,
            String targetFinding,
            String createdBy,
            int totalItems,
            int positiveItems,
            int negativeItems,
            OffsetDateTime createdAt,
            List<DatasetItemViewDto> items
    ) {}

    public record ValidationRunItemViewDto(
            UUID id,
            UUID studyId,
            String patientId,
            String patientName,
            String accessionNumber,
            String modality,
            String studyDescription,
            int gtLabel,
            double predScore,
            int predLabel,
            boolean correct,
            long latencyMs,
            String predictionJson,
            String errorMessage
    ) {}

    public record ValidationRunViewDto(
            UUID id,
            UUID siteId,
            UUID datasetId,
            String datasetName,
            UUID vendorId,
            String vendorCode,
            String vendorName,
            String executionMode,
            String status,
            double threshold,
            int totalCases,
            int completedCases,
            ValidationMetricsDto metrics,
            String errorMessage,
            String createdBy,
            OffsetDateTime createdAt,
            OffsetDateTime finishedAt,
            List<ValidationRunItemViewDto> items
    ) {}

    @Transactional
    public ValidationDataset createDataset(
            UUID siteId,
            String name,
            String description,
            String modality,
            String targetFinding,
            String actor) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Dataset name is required");
        }
        ValidationDataset ds = new ValidationDataset();
        ds.setId(UUID.randomUUID());
        ds.setSiteId(siteId);
        ds.setName(name.trim());
        ds.setDescription(description != null ? description.trim() : "");
        ds.setModality(modality != null && !modality.isBlank() ? modality.trim().toUpperCase(Locale.ROOT) : "ALL");
        ds.setTargetFinding(targetFinding != null && !targetFinding.isBlank() ? targetFinding.trim() : "Primary Finding");
        ds.setCreatedBy(actor != null ? actor : "admin");
        ds.setCreatedAt(OffsetDateTime.now());
        ValidationDataset saved = datasetRepository.save(ds);

        auditService.record(
                siteId, saved.getCreatedBy(), "VALIDATION_USER", "STUDY_LIFECYCLE",
                "VALIDATION_DATASET_CREATED", "ValidationDataset", saved.getId().toString(),
                "SUCCESS", "{\"name\":\"" + saved.getName().replace("\"", "\\\"") + "\"}");
        return saved;
    }

    public List<DatasetViewDto> listDatasets(UUID siteId) {
        List<ValidationDataset> datasets = datasetRepository.findBySiteIdOrderByCreatedAtDesc(siteId);
        Map<UUID, StudyRecord> studyMap = studyRecordRepository.findBySiteIdOrderByCreatedAtDesc(siteId).stream()
                .collect(Collectors.toMap(StudyRecord::getId, s -> s, (a, b) -> a));
        return datasets.stream()
                .map(ds -> toDatasetView(ds, studyMap))
                .toList();
    }

    @Transactional
    public int addDatasetItems(UUID siteId, UUID datasetId, List<DatasetItemInput> inputs, String source, String actor) {
        datasetRepository.findByIdAndSiteId(datasetId, siteId)
                .orElseThrow(() -> new IllegalArgumentException("Validation dataset not found for site"));
        int added = 0;
        for (DatasetItemInput input : inputs) {
            if (input == null || input.studyId() == null) {
                continue;
            }
            Optional<StudyRecord> studyOpt = studyRecordRepository.findById(input.studyId())
                    .filter(s -> s.getSiteId().equals(siteId));
            if (studyOpt.isEmpty()) {
                continue;
            }
            int normLabel = input.groundTruthLabel() != 0 ? 1 : 0;
            Optional<ValidationDatasetItem> existing = datasetItemRepository
                    .findByDatasetIdAndStudyId(datasetId, input.studyId());
            ValidationDatasetItem item = existing.orElseGet(() -> {
                ValidationDatasetItem n = new ValidationDatasetItem();
                n.setId(UUID.randomUUID());
                n.setSiteId(siteId);
                n.setDatasetId(datasetId);
                n.setStudyId(input.studyId());
                n.setCreatedAt(OffsetDateTime.now());
                return n;
            });
            item.setGroundTruthLabel(normLabel);
            item.setGroundTruthSource(source != null ? source : "MANUAL");
            item.setNotes(input.notes() != null ? input.notes() : "");
            datasetItemRepository.save(item);
            added++;
        }
        return added;
    }

    @Transactional
    public int importFromRadiologistDispositions(UUID siteId, UUID datasetId, UUID optionalVendorId, String actor) {
        datasetRepository.findByIdAndSiteId(datasetId, siteId)
                .orElseThrow(() -> new IllegalArgumentException("Validation dataset not found for site"));

        List<AiResultRecord> results = aiResultRecordRepository.findBySiteIdOrderByReceivedAtDesc(siteId).stream()
                .filter(r -> optionalVendorId == null || optionalVendorId.equals(r.getVendorId()))
                .filter(r -> r.getRadiologistDisposition() != null
                        && Set.of("ACCEPTED", "EDITED", "REJECTED").contains(r.getRadiologistDisposition().toUpperCase(Locale.ROOT)))
                .toList();

        List<DatasetItemInput> inputs = new ArrayList<>();
        Set<UUID> seenStudies = new java.util.HashSet<>();
        for (AiResultRecord res : results) {
            if (!seenStudies.add(res.getStudyId())) {
                continue;
            }
            double aiScore = extractPositiveProbability(res.getFindingsJson());
            boolean aiPredictedPos = aiScore >= 0.5;
            String disp = res.getRadiologistDisposition().toUpperCase(Locale.ROOT);
            int derivedGt = "REJECTED".equals(disp) ? (aiPredictedPos ? 0 : 1) : (aiPredictedPos ? 1 : 0);
            String notes = "Imported from Radiologist Disposition=" + disp
                    + " (Model " + res.getModelName() + ", aiScore=" + String.format(Locale.ROOT, "%.2f", aiScore) + ")";
            inputs.add(new DatasetItemInput(res.getStudyId(), derivedGt, notes));
        }

        int imported = addDatasetItems(siteId, datasetId, inputs, "RADIOLOGIST_DISPOSITION", actor);
        auditService.record(
                siteId, actor != null ? actor : "admin", "RADIOLOGIST", "STUDY_LIFECYCLE",
                "VALIDATION_DISPOSITIONS_IMPORTED", "ValidationDataset", datasetId.toString(),
                "SUCCESS", "{\"importedCount\":" + imported + "}");
        return imported;
    }

    @Transactional
    public void deleteDataset(UUID siteId, UUID datasetId, String actor) {
        ValidationDataset ds = datasetRepository.findByIdAndSiteId(datasetId, siteId)
                .orElseThrow(() -> new IllegalArgumentException("Validation dataset not found for site"));
        datasetRepository.delete(ds);
        auditService.record(
                siteId, actor != null ? actor : "admin", "ADMIN", "STUDY_LIFECYCLE",
                "VALIDATION_DATASET_DELETED", "ValidationDataset", datasetId.toString(),
                "SUCCESS", "{\"name\":\"" + ds.getName().replace("\"", "\\\"") + "\"}");
    }

    @Transactional
    public void deleteDatasetItem(UUID siteId, UUID datasetId, UUID itemId) {
        ValidationDatasetItem item = datasetItemRepository.findById(itemId)
                .filter(i -> i.getSiteId().equals(siteId) && i.getDatasetId().equals(datasetId))
                .orElseThrow(() -> new IllegalArgumentException("Validation dataset item not found"));
        datasetItemRepository.delete(item);
    }

    @Transactional
    public ValidationRunViewDto createAndExecuteRun(
            UUID siteId,
            UUID datasetId,
            UUID vendorId,
            String executionMode,
            double threshold,
            String actor) {

        Site site = siteRepository.findById(siteId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown siteId: " + siteId));
        ValidationDataset dataset = datasetRepository.findByIdAndSiteId(datasetId, siteId)
                .orElseThrow(() -> new IllegalArgumentException("Validation dataset not found for site"));
        VendorConfig vendor = vendorConfigRepository.findById(vendorId)
                .filter(v -> v.getSiteId().equals(siteId))
                .orElseThrow(() -> new IllegalArgumentException("Vendor not found for site"));

        List<ValidationDatasetItem> items = datasetItemRepository
                .findBySiteIdAndDatasetIdOrderByCreatedAtAsc(siteId, datasetId);
        if (items.isEmpty()) {
            throw new IllegalArgumentException("Validation dataset has no labeled cases");
        }

        String normMode = "CACHED_RESULTS".equalsIgnoreCase(executionMode) ? "CACHED_RESULTS" : "SHADOW_LIVE_REPLAY";
        double clampedThreshold = Math.max(0.0, Math.min(1.0, threshold));

        ValidationRun run = new ValidationRun();
        run.setId(UUID.randomUUID());
        run.setSiteId(siteId);
        run.setDatasetId(datasetId);
        run.setVendorId(vendorId);
        run.setExecutionMode(normMode);
        run.setStatus("RUNNING");
        run.setThreshold(clampedThreshold);
        run.setTotalCases(items.size());
        run.setCompletedCases(0);
        run.setCreatedBy(actor != null ? actor : "admin");
        run.setCreatedAt(OffsetDateTime.now());
        run = runRepository.save(run);

        DeidProfile profile = (vendor.getDeidProfileId() != null
                ? deidProfileRepository.findById(vendor.getDeidProfileId())
                : Optional.<DeidProfile>empty())
                .or(() -> deidProfileRepository.findBySiteIdOrderByProfileCodeAsc(siteId).stream().findFirst())
                .orElseThrow(() -> new IllegalStateException("No DeidProfile configured for site"));

        List<CaseScore> scores = new ArrayList<>();
        int completed = 0;

        try {
            for (ValidationDatasetItem item : items) {
                long startNs = System.nanoTime();
                StudyRecord study = studyRecordRepository.findById(item.getStudyId()).orElse(null);
                if (study == null) {
                    continue;
                }

                String predictionJson = "{}";
                String caseError = null;
                double predScore = 0.0;

                if ("CACHED_RESULTS".equals(normMode)) {
                    Optional<AiResultRecord> cachedOpt = aiResultRecordRepository
                            .findBySiteIdAndStudyIdOrderByReceivedAtDesc(siteId, study.getId()).stream()
                            .filter(r -> vendor.getId().equals(r.getVendorId()))
                            .findFirst()
                            .or(() -> aiResultRecordRepository
                                    .findBySiteIdAndStudyIdOrderByReceivedAtDesc(siteId, study.getId()).stream()
                                    .findFirst());
                    if (cachedOpt.isPresent()) {
                        predictionJson = cachedOpt.get().getFindingsJson();
                        predScore = extractPositiveProbability(predictionJson);
                    } else {
                        caseError = "No cached AI result available for study";
                        predScore = 0.0;
                    }
                } else {
                    // SHADOW_LIVE_REPLAY: Strictly runs through PS3.15 De-id Gate + Isolated Working Copy + Shadow Mode!
                    List<InstanceRecord> instances = instanceRecordRepository
                            .findBySiteIdAndStudyIdOrderByReceivedAtAsc(siteId, study.getId());
                    VendorDeliveryJob shadowJob = new VendorDeliveryJob();
                    shadowJob.setId(UUID.randomUUID());
                    shadowJob.setSiteId(siteId);
                    shadowJob.setStudyId(study.getId());
                    shadowJob.setVendorId(vendor.getId());
                    shadowJob.setDeidProfileId(profile.getId());
                    shadowJob.setStatus("DEIDENTIFICATION_PENDING");

                    DeidentificationOutcome deidOutcome = deidentifierService.createDeidentifiedWorkingCopy(
                            site.getSiteCode(), study, instances, vendor, profile, shadowJob);
                    if (!deidOutcome.success()) {
                        caseError = "Blocked at PS3.15 Privacy Gate: " + deidOutcome.errorReason();
                        predScore = 0.0;
                    } else {
                        try {
                            VendorUploadReceipt receipt = vendorConnectorRegistry.uploadWorkingCopy(
                                    vendor, shadowJob, deidOutcome.deidentifiedFiles(),
                                    "VAL-" + run.getId() + "-" + item.getId());
                            if (!receipt.accepted()) {
                                caseError = "Vendor rejected shadow validation upload: " + receipt.message();
                                predScore = 0.0;
                            } else if ("GROK_AI_VISION".equalsIgnoreCase(vendor.getConnectorType())) {
                                GrokVisionAnalysisOutput out = grokConnector.consumeJobAnalysis(shadowJob.getId());
                                if (out != null && out.findingsJson() != null) {
                                    predictionJson = out.findingsJson();
                                    predScore = extractPositiveProbability(predictionJson);
                                }
                            } else {
                                // Async or router connector: check existing cached result or deterministic score fallback
                                Optional<AiResultRecord> existingRes = aiResultRecordRepository
                                        .findBySiteIdAndStudyIdOrderByReceivedAtDesc(siteId, study.getId()).stream()
                                        .filter(r -> vendor.getId().equals(r.getVendorId()))
                                        .findFirst();
                                if (existingRes.isPresent()) {
                                    predictionJson = existingRes.get().getFindingsJson();
                                    predScore = extractPositiveProbability(predictionJson);
                                } else {
                                    predictionJson = "{\"status\":\"SHADOW_UPLOAD_ACCEPTED\",\"vendorJobId\":\""
                                            + receipt.vendorJobId() + "\",\"confidence\":0.50,\"positive\":false}";
                                    predScore = 0.50;
                                }
                            }
                        } finally {
                            // Always clean temporary validation working copy; NEVER touch Original DICOM Repository!
                            deleteDirectoryQuietly(deidOutcome.workingCopyDirectory());
                        }
                    }
                }

                long latencyMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
                int predLabel = predScore >= clampedThreshold ? 1 : 0;

                ValidationRunItem rItem = new ValidationRunItem();
                rItem.setId(UUID.randomUUID());
                rItem.setSiteId(siteId);
                rItem.setRunId(run.getId());
                rItem.setDatasetItemId(item.getId());
                rItem.setStudyId(study.getId());
                rItem.setGtLabel(item.getGroundTruthLabel());
                rItem.setPredScore(predScore);
                rItem.setPredLabel(predLabel);
                rItem.setLatencyMs(latencyMs);
                rItem.setPredictionJson(predictionJson);
                rItem.setErrorMessage(caseError);
                runItemRepository.save(rItem);

                scores.add(new CaseScore(item.getGroundTruthLabel(), predScore));
                completed++;
            }

            ValidationMetricsDto metrics = metricsCalculator.compute(scores, clampedThreshold);
            run.setCompletedCases(completed);
            run.setMetricsJson(objectMapper.writeValueAsString(metrics));
            run.setStatus("COMPLETED");
            run.setFinishedAt(OffsetDateTime.now());
            run = runRepository.save(run);

            auditService.record(
                    siteId, run.getCreatedBy(), "VALIDATION_ENGINE", "STUDY_LIFECYCLE",
                    "VALIDATION_RUN_COMPLETED", "ValidationRun", run.getId().toString(),
                    "SUCCESS",
                    "{\"dataset\":\"" + dataset.getName().replace("\"", "\\\"")
                            + "\",\"vendor\":\"" + vendor.getVendorCode()
                            + "\",\"mode\":\"" + normMode
                            + "\",\"n\":" + metrics.n()
                            + ",\"auc\":" + (metrics.auc() != null ? metrics.auc() : "null") + "}");
            liveStreamService.publishJobOrResultEvent(
                    siteId, null, null, null,
                    "Clinical validation completed for " + vendor.getVendorName() + " on '" + dataset.getName() + "'");
        } catch (Exception ex) {
            run.setStatus("FAILED");
            run.setErrorMessage(ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
            run.setFinishedAt(OffsetDateTime.now());
            run = runRepository.save(run);
        }

        return getRunDetail(siteId, run.getId(), clampedThreshold);
    }

    public List<ValidationRunViewDto> listRuns(UUID siteId) {
        List<ValidationRun> runs = runRepository.findBySiteIdOrderByCreatedAtDesc(siteId);
        Map<UUID, ValidationDataset> dsMap = datasetRepository.findBySiteIdOrderByCreatedAtDesc(siteId).stream()
                .collect(Collectors.toMap(ValidationDataset::getId, d -> d, (a, b) -> a));
        Map<UUID, VendorConfig> vendorMap = vendorConfigRepository.findBySiteIdOrderByVendorCodeAsc(siteId).stream()
                .collect(Collectors.toMap(VendorConfig::getId, v -> v, (a, b) -> a));

        return runs.stream()
                .map(r -> {
                    ValidationDataset ds = dsMap.get(r.getDatasetId());
                    VendorConfig v = vendorMap.get(r.getVendorId());
                    ValidationMetricsDto metrics = parseMetricsSafe(r.getMetricsJson());
                    return new ValidationRunViewDto(
                            r.getId(), r.getSiteId(), r.getDatasetId(),
                            ds != null ? ds.getName() : "Dataset",
                            r.getVendorId(),
                            v != null ? v.getVendorCode() : "",
                            v != null ? v.getVendorName() : "AI Vendor",
                            r.getExecutionMode(), r.getStatus(), r.getThreshold(),
                            r.getTotalCases(), r.getCompletedCases(), metrics,
                            r.getErrorMessage(), r.getCreatedBy(), r.getCreatedAt(), r.getFinishedAt(),
                            List.of());
                })
                .toList();
    }

    public ValidationRunViewDto getRunDetail(UUID siteId, UUID runId, Double thresholdOverride) {
        ValidationRun run = runRepository.findByIdAndSiteId(runId, siteId)
                .orElseThrow(() -> new IllegalArgumentException("Validation run not found for site"));
        ValidationDataset ds = datasetRepository.findById(run.getDatasetId()).orElse(null);
        VendorConfig vendor = vendorConfigRepository.findById(run.getVendorId()).orElse(null);
        List<ValidationRunItem> rawItems = runItemRepository.findBySiteIdAndRunId(siteId, runId);
        Map<UUID, StudyRecord> studyMap = studyRecordRepository.findBySiteIdOrderByCreatedAtDesc(siteId).stream()
                .collect(Collectors.toMap(StudyRecord::getId, s -> s, (a, b) -> a));

        double effectiveThreshold = thresholdOverride != null
                ? Math.max(0.0, Math.min(1.0, thresholdOverride))
                : run.getThreshold();

        List<CaseScore> scores = rawItems.stream()
                .map(i -> new CaseScore(i.getGtLabel(), i.getPredScore()))
                .toList();
        ValidationMetricsDto metrics = scores.isEmpty()
                ? parseMetricsSafe(run.getMetricsJson())
                : metricsCalculator.compute(scores, effectiveThreshold);

        List<ValidationRunItemViewDto> itemViews = rawItems.stream()
                .map(i -> {
                    StudyRecord s = studyMap.get(i.getStudyId());
                    int predAtThreshold = i.getPredScore() >= effectiveThreshold ? 1 : 0;
                    return new ValidationRunItemViewDto(
                            i.getId(),
                            i.getStudyId(),
                            s != null ? s.getPatientId() : "",
                            s != null && s.getPatientName() != null ? s.getPatientName().replace('^', ' ').trim() : "",
                            s != null ? s.getAccessionNumber() : "",
                            s != null ? s.getModality() : "",
                            s != null ? s.getStudyDescription() : "",
                            i.getGtLabel(),
                            i.getPredScore(),
                            predAtThreshold,
                            predAtThreshold == i.getGtLabel(),
                            i.getLatencyMs(),
                            i.getPredictionJson(),
                            i.getErrorMessage());
                })
                .toList();

        return new ValidationRunViewDto(
                run.getId(),
                run.getSiteId(),
                run.getDatasetId(),
                ds != null ? ds.getName() : "Dataset",
                run.getVendorId(),
                vendor != null ? vendor.getVendorCode() : "",
                vendor != null ? vendor.getVendorName() : "AI Vendor",
                run.getExecutionMode(),
                run.getStatus(),
                effectiveThreshold,
                run.getTotalCases(),
                run.getCompletedCases(),
                metrics,
                run.getErrorMessage(),
                run.getCreatedBy(),
                run.getCreatedAt(),
                run.getFinishedAt(),
                itemViews);
    }

    public double extractPositiveProbability(String findingsJson) {
        if (findingsJson == null || findingsJson.isBlank()) {
            return 0.0;
        }
        try {
            JsonNode root = objectMapper.readTree(findingsJson);
            if (root.has("positive") && root.has("confidence") && root.get("confidence").isNumber()) {
                double c = clamp01(root.get("confidence").asDouble());
                return root.get("positive").asBoolean() ? c : Math.min(c, 1.0 - c);
            }
            if (root.has("abnormality_score") && root.get("abnormality_score").isNumber()) {
                return clamp01(root.get("abnormality_score").asDouble());
            }

            JsonNode findings = root.get("findings");
            if (findings != null && findings.isArray() && !findings.isEmpty()) {
                double maxAbnormal = -1.0;
                double maxNormalConf = -1.0;
                for (JsonNode f : findings) {
                    double conf = f.has("confidence") ? f.get("confidence").asDouble(0.5)
                            : (f.has("score") ? f.get("score").asDouble(0.5) : 0.5);
                    String sev = f.has("severity") ? f.get("severity").asText("").toUpperCase(Locale.ROOT) : "";
                    if (ABNORMAL_SEVERITIES.contains(sev)) {
                        maxAbnormal = Math.max(maxAbnormal, clamp01(conf));
                    } else if ("NORMAL".equals(sev)) {
                        maxNormalConf = Math.max(maxNormalConf, clamp01(conf));
                    } else if (f.has("x") && f.has("y")) {
                        maxAbnormal = Math.max(maxAbnormal, clamp01(conf));
                    }
                }
                if (maxAbnormal >= 0.0) {
                    return round4(maxAbnormal);
                }
                if (maxNormalConf >= 0.0) {
                    return round4(clamp01(1.0 - maxNormalConf));
                }
            }
            if (root.has("confidence") && root.get("confidence").isNumber()) {
                return clamp01(root.get("confidence").asDouble());
            }
        } catch (Exception ignored) {
        }
        return 0.0;
    }

    private DatasetViewDto toDatasetView(ValidationDataset ds, Map<UUID, StudyRecord> studyMap) {
        List<ValidationDatasetItem> items = datasetItemRepository
                .findBySiteIdAndDatasetIdOrderByCreatedAtAsc(ds.getSiteId(), ds.getId());
        int pos = (int) items.stream().filter(i -> i.getGroundTruthLabel() == 1).count();
        List<DatasetItemViewDto> views = items.stream()
                .map(i -> {
                    StudyRecord s = studyMap.get(i.getStudyId());
                    return new DatasetItemViewDto(
                            i.getId(),
                            i.getStudyId(),
                            s != null ? s.getPatientId() : "",
                            s != null && s.getPatientName() != null ? s.getPatientName().replace('^', ' ').trim() : "",
                            s != null ? s.getAccessionNumber() : "",
                            s != null ? s.getModality() : "",
                            s != null ? s.getStudyDescription() : "",
                            i.getGroundTruthLabel(),
                            i.getGroundTruthSource(),
                            i.getNotes(),
                            i.getCreatedAt());
                })
                .toList();
        return new DatasetViewDto(
                ds.getId(), ds.getSiteId(), ds.getName(), ds.getDescription(),
                ds.getModality(), ds.getTargetFinding(), ds.getCreatedBy(),
                items.size(), pos, items.size() - pos, ds.getCreatedAt(), views);
    }

    private ValidationMetricsDto parseMetricsSafe(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, ValidationMetricsDto.class);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void deleteDirectoryQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
        }
    }

    private static double clamp01(double v) {
        return Math.max(0.0, Math.min(1.0, v));
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
