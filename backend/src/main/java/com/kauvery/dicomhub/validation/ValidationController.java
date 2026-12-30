package com.kauvery.dicomhub.validation;

import com.kauvery.dicomhub.api.CommandCentreController;
import com.kauvery.dicomhub.config.HubProperties;
import com.kauvery.dicomhub.domain.entity.HubUser;
import com.kauvery.dicomhub.domain.entity.ValidationDataset;
import com.kauvery.dicomhub.validation.ValidationOrchestratorService.DatasetItemInput;
import com.kauvery.dicomhub.validation.ValidationOrchestratorService.DatasetViewDto;
import com.kauvery.dicomhub.validation.ValidationOrchestratorService.ValidationRunItemViewDto;
import com.kauvery.dicomhub.validation.ValidationOrchestratorService.ValidationRunViewDto;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Feature #1: Clinical Model Validation Suite REST API (/api/v1/validation/**).
 */
@RestController
@RequestMapping("/api/v1/validation")
@CrossOrigin(originPatterns = "*", allowCredentials = "true")
public class ValidationController {

    private final HubProperties hubProperties;
    private final ValidationOrchestratorService validationService;
    private final CommandCentreController commandCentreController;

    public ValidationController(
            HubProperties hubProperties,
            ValidationOrchestratorService validationService,
            CommandCentreController commandCentreController) {
        this.hubProperties = hubProperties;
        this.validationService = validationService;
        this.commandCentreController = commandCentreController;
    }

    public record CreateDatasetRequestDto(String name, String description, String modality, String targetFinding) {}

    public record StartValidationRunRequestDto(
            UUID datasetId,
            UUID vendorId,
            String executionMode,
            Double threshold
    ) {}

    @GetMapping("/datasets")
    public List<DatasetViewDto> listDatasets(@RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        return validationService.listDatasets(sid);
    }

    @PostMapping("/datasets")
    public ValidationDataset createDataset(
            @RequestParam(required = false) UUID siteId,
            @RequestBody CreateDatasetRequestDto req) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser actor = commandCentreController.resolveActingUser(sid);
        return validationService.createDataset(
                sid, req.name(), req.description(), req.modality(), req.targetFinding(), actor.getUsername());
    }

    @DeleteMapping("/datasets/{datasetId}")
    public Map<String, Object> deleteDataset(
            @PathVariable UUID datasetId,
            @RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser actor = commandCentreController.resolveActingUser(sid);
        validationService.deleteDataset(sid, datasetId, actor.getUsername());
        return Map.of("deleted", true, "datasetId", datasetId);
    }

    @PostMapping("/datasets/{datasetId}/items")
    public Map<String, Object> addDatasetItems(
            @PathVariable UUID datasetId,
            @RequestParam(required = false) UUID siteId,
            @RequestBody List<DatasetItemInput> items) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser actor = commandCentreController.resolveActingUser(sid);
        int added = validationService.addDatasetItems(sid, datasetId, items, "MANUAL", actor.getUsername());
        return Map.of("added", added, "datasetId", datasetId);
    }

    @DeleteMapping("/datasets/{datasetId}/items/{itemId}")
    public Map<String, Object> deleteDatasetItem(
            @PathVariable UUID datasetId,
            @PathVariable UUID itemId,
            @RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        validationService.deleteDatasetItem(sid, datasetId, itemId);
        return Map.of("deleted", true, "itemId", itemId);
    }

    @PostMapping("/datasets/{datasetId}/import-dispositions")
    public Map<String, Object> importDispositions(
            @PathVariable UUID datasetId,
            @RequestParam(required = false) UUID siteId,
            @RequestParam(required = false) UUID vendorId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser actor = commandCentreController.resolveActingUser(sid);
        int imported = validationService.importFromRadiologistDispositions(sid, datasetId, vendorId, actor.getUsername());
        return Map.of("imported", imported, "datasetId", datasetId);
    }

    @GetMapping("/runs")
    public List<ValidationRunViewDto> listRuns(@RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        return validationService.listRuns(sid);
    }

    @PostMapping("/runs")
    public ValidationRunViewDto launchValidationRun(
            @RequestParam(required = false) UUID siteId,
            @RequestBody StartValidationRunRequestDto req) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser actor = commandCentreController.resolveActingUser(sid);
        double threshold = req.threshold() != null ? req.threshold() : 0.5;
        return validationService.createAndExecuteRun(
                sid, req.datasetId(), req.vendorId(), req.executionMode(), threshold, actor.getUsername());
    }

    @GetMapping("/runs/{runId}")
    public ValidationRunViewDto getRunDetail(
            @PathVariable UUID runId,
            @RequestParam(required = false) UUID siteId,
            @RequestParam(required = false) Double threshold) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        return validationService.getRunDetail(sid, runId, threshold);
    }

    @GetMapping(value = "/runs/{runId}/export.csv", produces = "text/csv")
    public ResponseEntity<byte[]> exportRunCsv(
            @PathVariable UUID runId,
            @RequestParam(required = false) UUID siteId,
            @RequestParam(required = false) Double threshold) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        ValidationRunViewDto detail = validationService.getRunDetail(sid, runId, threshold);
        StringBuilder csv = new StringBuilder();
        csv.append("study_id,patient_id,accession,modality,study_description,gt_label,pred_score,pred_label,correct,latency_ms,error\n");
        for (ValidationRunItemViewDto it : detail.items()) {
            csv.append(it.studyId()).append(',')
                    .append(csvEscape(it.patientId())).append(',')
                    .append(csvEscape(it.accessionNumber())).append(',')
                    .append(csvEscape(it.modality())).append(',')
                    .append(csvEscape(it.studyDescription())).append(',')
                    .append(it.gtLabel()).append(',')
                    .append(it.predScore()).append(',')
                    .append(it.predLabel()).append(',')
                    .append(it.correct()).append(',')
                    .append(it.latencyMs()).append(',')
                    .append(csvEscape(it.errorMessage())).append('\n');
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"validation-run-" + runId + ".csv\"")
                .contentType(MediaType.parseMediaType("text/csv"))
                .body(csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String csvEscape(String value) {
        if (value == null) {
            return "";
        }
        String clean = value.replace("\"", "\"\"");
        return clean.contains(",") || clean.contains("\n") ? "\"" + clean + "\"" : clean;
    }
}
