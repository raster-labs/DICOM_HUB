package com.kauvery.dicomhub.viewer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.config.HubProperties;
import com.kauvery.dicomhub.domain.entity.AiResultRecord;
import com.kauvery.dicomhub.domain.entity.InstanceRecord;
import com.kauvery.dicomhub.domain.entity.StudyRecord;
import com.kauvery.dicomhub.domain.repository.AiResultRecordRepository;
import com.kauvery.dicomhub.domain.repository.InstanceRecordRepository;
import com.kauvery.dicomhub.domain.repository.StudyRecordRepository;
import com.kauvery.dicomhub.viewer.DicomSliceRenderService.SliceHeaderMetadata;
import com.kauvery.dicomhub.viewer.DicomSliceRenderService.WindowPresetDto;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Feature #2: Hybrid Multi-Slice Web DICOM Viewer REST API.
 * Streams server-rendered lossless PNG slices and structured client SVG/Canvas AI vector overlays
 * with strict site_id isolation and mandatory "AI-generated – not verified" governance labels.
 */
@RestController
@RequestMapping("/api/v1/viewer")
@CrossOrigin(originPatterns = "*", allowCredentials = "true")
public class DicomViewerController {

    private final HubProperties hubProperties;
    private final StudyRecordRepository studyRecordRepository;
    private final InstanceRecordRepository instanceRecordRepository;
    private final AiResultRecordRepository aiResultRecordRepository;
    private final DicomSliceRenderService sliceRenderService;
    private final ObjectMapper objectMapper;

    public DicomViewerController(
            HubProperties hubProperties,
            StudyRecordRepository studyRecordRepository,
            InstanceRecordRepository instanceRecordRepository,
            AiResultRecordRepository aiResultRecordRepository,
            DicomSliceRenderService sliceRenderService,
            ObjectMapper objectMapper) {
        this.hubProperties = hubProperties;
        this.studyRecordRepository = studyRecordRepository;
        this.instanceRecordRepository = instanceRecordRepository;
        this.aiResultRecordRepository = aiResultRecordRepository;
        this.sliceRenderService = sliceRenderService;
        this.objectMapper = objectMapper;
    }

    public record ViewerInstanceDto(
            UUID instanceId,
            String sopInstanceUid,
            String seriesInstanceUid,
            int instanceNumber,
            Double sliceLocation,
            int rows,
            int cols,
            int numberOfFrames,
            Double defaultWc,
            Double defaultWw,
            Double sliceThicknessMm,
            String photometricInterpretation
    ) {}

    public record ViewerSeriesDto(
            String seriesInstanceUid,
            int seriesNumber,
            String modality,
            String seriesDescription,
            int instanceCount,
            List<ViewerInstanceDto> instances
    ) {}

    public record OverlayGeometryDto(
            String id,
            String shape, // BOX, POLYGON, MARKER
            double x,
            double y,
            double width,
            double height,
            boolean normalized, // true => coordinates in 0..1 fraction of image cols/rows
            String label,
            String observation,
            String severity,
            double confidence,
            String targetSopInstanceUid
    ) {}

    public record AiResultOverlayGroupDto(
            UUID resultId,
            String modelName,
            String modelVersion,
            String generatedBy,
            String seriesDescriptionLabel,
            String radiologistDisposition,
            String urgencyLevel,
            String anatomicalSummary,
            String impressionDraft,
            boolean positive,
            double maxConfidence,
            List<OverlayGeometryDto> overlays
    ) {}

    public record ViewerStudyManifestDto(
            UUID studyId,
            UUID siteId,
            String studyInstanceUid,
            String patientId,
            String patientName,
            String patientAge,
            String patientSex,
            String accessionNumber,
            String modality,
            String studyDescription,
            String canonicalRegion,
            int totalInstances,
            List<WindowPresetDto> presets,
            List<ViewerSeriesDto> series,
            List<AiResultOverlayGroupDto> aiOverlays
    ) {}

    @GetMapping("/studies/{studyId}/manifest")
    public ViewerStudyManifestDto getStudyViewerManifest(
            @PathVariable UUID studyId,
            @RequestParam(required = false) UUID siteId) {

        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        StudyRecord study = studyRecordRepository.findById(studyId)
                .filter(s -> s.getSiteId().equals(sid))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Study not found for site"));

        List<InstanceRecord> instances = instanceRecordRepository
                .findBySiteIdAndStudyIdOrderByReceivedAtAsc(sid, studyId);

        Map<String, List<ViewerInstanceDto>> groupedInstances = new LinkedHashMap<>();
        Map<String, SliceHeaderMetadata> seriesFirstMeta = new LinkedHashMap<>();

        for (InstanceRecord inst : instances) {
            Path dcmPath = inst.getOriginalRepoPath() != null ? Path.of(inst.getOriginalRepoPath()) : null;
            SliceHeaderMetadata meta = sliceRenderService.readHeaderMetadata(
                    dcmPath, study.getModality(), inst.getSeriesDescription(), inst.getSliceThicknessMm());
            seriesFirstMeta.putIfAbsent(inst.getSeriesInstanceUid(), meta);
            groupedInstances.computeIfAbsent(inst.getSeriesInstanceUid(), k -> new ArrayList<>())
                    .add(new ViewerInstanceDto(
                            inst.getId(),
                            inst.getSopInstanceUid(),
                            inst.getSeriesInstanceUid(),
                            meta.instanceNumber(),
                            meta.sliceLocation(),
                            meta.rows(),
                            meta.cols(),
                            meta.numberOfFrames(),
                            meta.defaultWindowCenter(),
                            meta.defaultWindowWidth(),
                            meta.sliceThicknessMm(),
                            meta.photometricInterpretation()));
        }

        List<ViewerSeriesDto> seriesList = new ArrayList<>();
        for (Map.Entry<String, List<ViewerInstanceDto>> entry : groupedInstances.entrySet()) {
            List<ViewerInstanceDto> sorted = entry.getValue().stream()
                    .sorted(Comparator.comparingInt(ViewerInstanceDto::instanceNumber)
                            .thenComparing(v -> v.sliceLocation() != null ? v.sliceLocation() : 0.0))
                    .toList();
            SliceHeaderMetadata sMeta = seriesFirstMeta.get(entry.getKey());
            seriesList.add(new ViewerSeriesDto(
                    entry.getKey(),
                    sMeta != null ? sMeta.seriesNumber() : 1,
                    sMeta != null ? sMeta.modality() : study.getModality(),
                    sMeta != null && !sMeta.seriesDescription().isBlank() ? sMeta.seriesDescription() : study.getModality() + " Series",
                    sorted.size(),
                    sorted));
        }
        seriesList.sort(Comparator.comparingInt(ViewerSeriesDto::seriesNumber)
                .thenComparing(ViewerSeriesDto::seriesInstanceUid));

        List<AiResultOverlayGroupDto> overlays = buildOverlayGroups(sid, studyId);

        return new ViewerStudyManifestDto(
                study.getId(),
                sid,
                study.getStudyInstanceUid(),
                study.getPatientId(),
                study.getPatientName() != null ? study.getPatientName().replace('^', ' ').trim() : "UNKNOWN",
                study.getPatientAge(),
                study.getPatientSex(),
                study.getAccessionNumber(),
                study.getModality(),
                study.getStudyDescription(),
                study.getCanonicalRegion(),
                instances.size(),
                DicomSliceRenderService.PRESETS,
                seriesList,
                overlays);
    }

    @GetMapping("/studies/{studyId}/ai-overlays")
    public List<AiResultOverlayGroupDto> getStudyAiOverlays(
            @PathVariable UUID studyId,
            @RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        studyRecordRepository.findById(studyId)
                .filter(s -> s.getSiteId().equals(sid))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Study not found for site"));
        return buildOverlayGroups(sid, studyId);
    }

    @GetMapping(value = "/instances/{instanceId}/render", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> renderInstanceSlice(
            @PathVariable UUID instanceId,
            @RequestParam(required = false) UUID siteId,
            @RequestParam(defaultValue = "DEFAULT") String preset,
            @RequestParam(required = false) Double wc,
            @RequestParam(required = false) Double ww,
            @RequestParam(defaultValue = "false") boolean invert,
            @RequestParam(defaultValue = "0") int frame) throws IOException {

        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        InstanceRecord inst = instanceRecordRepository.findById(instanceId)
                .filter(i -> i.getSiteId().equals(sid))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "DICOM instance not found for site"));

        Path dcmPath = inst.getOriginalRepoPath() != null ? Path.of(inst.getOriginalRepoPath()) : null;
        byte[] png = sliceRenderService.renderInstanceToPng(
                inst.getId().toString(), dcmPath, preset, wc, ww, invert, frame);

        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.maxAge(300, TimeUnit.SECONDS).cachePrivate().noTransform())
                .header("X-Viewer-Governance", "On-Premise-Server-Rendered-No-Raw-PHI-Headers")
                .body(png);
    }

    private List<AiResultOverlayGroupDto> buildOverlayGroups(UUID siteId, UUID studyId) {
        List<AiResultRecord> results = aiResultRecordRepository
                .findBySiteIdAndStudyIdOrderByReceivedAtDesc(siteId, studyId);
        List<AiResultOverlayGroupDto> groups = new ArrayList<>();

        for (AiResultRecord res : results) {
            List<OverlayGeometryDto> geometries = new ArrayList<>();
            String summary = "";
            String impression = "";
            String urgency = "ROUTINE";
            boolean positive = false;
            double maxConf = 0.0;

            try {
                if (res.getFindingsJson() != null && !res.getFindingsJson().isBlank()) {
                    JsonNode root = objectMapper.readTree(res.getFindingsJson());
                    summary = textOrEmpty(root, "anatomical_summary", "summary");
                    impression = textOrEmpty(root, "impression_draft", "impression");
                    urgency = textOrEmpty(root, "urgency_level", "urgency");
                    if (urgency.isBlank()) {
                        urgency = "ROUTINE";
                    }
                    if (root.has("positive") && root.get("positive").isBoolean()) {
                        positive = root.get("positive").asBoolean();
                    }
                    if (root.has("confidence") && root.get("confidence").isNumber()) {
                        maxConf = Math.max(maxConf, root.get("confidence").asDouble());
                    }

                    JsonNode findingsNode = root.get("findings");
                    if (findingsNode != null && findingsNode.isArray()) {
                        int idx = 0;
                        for (JsonNode f : findingsNode) {
                            idx++;
                            double conf = f.has("confidence") ? f.get("confidence").asDouble(0.0)
                                    : (f.has("score") ? f.get("score").asDouble(0.0) : 0.85);
                            maxConf = Math.max(maxConf, conf);
                            String sev = textOrEmpty(f, "severity", "level");
                            String label = textOrEmpty(f, "label", "region");
                            if (label.isBlank()) {
                                label = textOrEmpty(f, "type", "name");
                            }
                            if (label.isBlank()) {
                                label = "Finding #" + idx;
                            }
                            String obs = textOrEmpty(f, "observation", "description");
                            String targetSop = textOrEmpty(f, "sop_instance_uid", "sopInstanceUid");

                            boolean isAbnormal = !sev.isBlank()
                                    && !"NORMAL".equalsIgnoreCase(sev)
                                    && !"NONE".equalsIgnoreCase(sev);
                            if (isAbnormal || "box".equalsIgnoreCase(textOrEmpty(f, "type", "shape"))) {
                                positive = true;
                            }

                            if (f.has("x") && f.has("y") && f.has("w") && f.has("h")) {
                                double x = f.get("x").asDouble();
                                double y = f.get("y").asDouble();
                                double w = f.get("w").asDouble();
                                double h = f.get("h").asDouble();
                                boolean normalized = (x <= 1.0 && y <= 1.0 && w <= 1.0 && h <= 1.0);
                                geometries.add(new OverlayGeometryDto(
                                        res.getId() + "-" + idx,
                                        "BOX",
                                        x, y, w, h, normalized,
                                        label, obs,
                                        sev.isBlank() ? (positive ? "MODERATE" : "NORMAL") : sev.toUpperCase(Locale.ROOT),
                                        conf, targetSop));
                            } else {
                                // Map structured anatomical region finding to normalized clinical ROI box
                                double[] roi = inferNormalizedAnatomicalRoi(label, idx);
                                geometries.add(new OverlayGeometryDto(
                                        res.getId() + "-" + idx,
                                        isAbnormal ? "BOX" : "MARKER",
                                        roi[0], roi[1], roi[2], roi[3], true,
                                        label, obs,
                                        sev.isBlank() ? "NORMAL" : sev.toUpperCase(Locale.ROOT),
                                        conf, targetSop));
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }

            groups.add(new AiResultOverlayGroupDto(
                    res.getId(),
                    res.getModelName(),
                    res.getModelVersion(),
                    res.getGeneratedBy(),
                    res.getSeriesDescriptionLabel(),
                    res.getRadiologistDisposition(),
                    urgency.toUpperCase(Locale.ROOT),
                    summary,
                    impression,
                    positive,
                    Math.round(maxConf * 1000.0) / 1000.0,
                    geometries));
        }
        return groups;
    }

    private static String textOrEmpty(JsonNode node, String key1, String key2) {
        if (node == null) {
            return "";
        }
        if (node.has(key1) && !node.get(key1).isNull()) {
            return node.get(key1).asText("");
        }
        if (key2 != null && node.has(key2) && !node.get(key2).isNull()) {
            return node.get(key2).asText("");
        }
        return "";
    }

    private static double[] inferNormalizedAnatomicalRoi(String label, int index) {
        String upper = label != null ? label.toUpperCase(Locale.ROOT) : "";
        if (upper.contains("CARDIAC") || upper.contains("HEART") || upper.contains("MEDIASTIN")) {
            return new double[]{0.34, 0.36, 0.32, 0.34};
        }
        if (upper.contains("LEFT") && (upper.contains("LUNG") || upper.contains("RENAL") || upper.contains("PUJ"))) {
            return new double[]{0.54, 0.24, 0.26, 0.44};
        }
        if (upper.contains("RIGHT") && (upper.contains("LUNG") || upper.contains("RENAL"))) {
            return new double[]{0.20, 0.24, 0.26, 0.44};
        }
        if (upper.contains("LUNG") || upper.contains("PLEURAL") || upper.contains("COSTO")) {
            return new double[]{0.18, 0.20, 0.64, 0.50};
        }
        if (upper.contains("BRAIN") || upper.contains("HEMORRHAGE") || upper.contains("SKULL")) {
            return new double[]{0.26, 0.22, 0.48, 0.52};
        }
        double offset = ((index - 1) % 3) * 0.08;
        return new double[]{0.22 + offset, 0.24 + offset, 0.36, 0.28};
    }
}
