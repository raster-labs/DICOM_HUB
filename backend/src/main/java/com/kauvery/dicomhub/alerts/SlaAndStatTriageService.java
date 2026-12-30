package com.kauvery.dicomhub.alerts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.audit.AuditService;
import com.kauvery.dicomhub.dicom.LiveStudyEventStreamService;
import com.kauvery.dicomhub.domain.entity.AiResultRecord;
import com.kauvery.dicomhub.domain.entity.StudyRecord;
import com.kauvery.dicomhub.domain.entity.VendorConfig;
import com.kauvery.dicomhub.domain.repository.AiResultRecordRepository;
import com.kauvery.dicomhub.domain.repository.StudyRecordRepository;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Feature #14: Critical (STAT / URGENT) AI Findings Triage & SLA Escalation Engine.
 * Automatically parses urgency from AI findings JSON upon result arrival, computes SLA deadlines,
 * broadcasts high-priority SSE STAT_ALERT_RAISED events, dispatches external channel alerts,
 * and tracks audited radiologist acknowledgements.
 */
@Service
public class SlaAndStatTriageService {

    private static final List<String> CRITICAL_CLINICAL_TERMS = List.of(
            "pneumothorax", "tension pneumothorax", "intracranial hemorrhage", "acute hemorrhage",
            "subarachnoid hemorrhage", "subdural hematoma", "epidural hematoma", "midline shift",
            "pulmonary embolism", "aortic dissection", "large vessel occlusion", "acute stroke",
            "free air", "pneumoperitoneum");

    private static final Set<String> STAT_SEVERITIES = Set.of("STAT", "CRITICAL", "SEVERE");
    private static final Set<String> URGENT_SEVERITIES = Set.of("URGENT", "HIGH", "MODERATE");

    private final AiResultRecordRepository resultRepository;
    private final StudyRecordRepository studyRepository;
    private final AlertNotificationDispatcher alertDispatcher;
    private final LiveStudyEventStreamService liveStreamService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public SlaAndStatTriageService(
            AiResultRecordRepository resultRepository,
            StudyRecordRepository studyRepository,
            AlertNotificationDispatcher alertDispatcher,
            LiveStudyEventStreamService liveStreamService,
            AuditService auditService,
            ObjectMapper objectMapper) {
        this.resultRepository = resultRepository;
        this.studyRepository = studyRepository;
        this.alertDispatcher = alertDispatcher;
        this.liveStreamService = liveStreamService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    public record StatTriageItemDto(
            UUID resultId,
            UUID studyId,
            UUID siteId,
            String urgencyLevel,
            String criticalFindingSummary,
            String modelName,
            String modelVersion,
            String patientId,
            String patientName,
            String accessionNumber,
            String modality,
            String studyDescription,
            OffsetDateTime receivedAt,
            OffsetDateTime slaDeadlineAt,
            long remainingSeconds,
            boolean slaBreached,
            String statAcknowledgedBy,
            OffsetDateTime statAcknowledgedAt
    ) {}

    public AiResultRecord evaluateAndEscalateResult(
            UUID siteId,
            StudyRecord study,
            VendorConfig vendor,
            AiResultRecord result) {

        TriageExtraction extracted = extractUrgencyAndSummary(result.getFindingsJson());
        result.setUrgencyLevel(extracted.urgencyLevel());
        result.setCriticalFindingSummary(extracted.summary());

        OffsetDateTime baseTime = result.getReceivedAt() != null ? result.getReceivedAt() : OffsetDateTime.now();
        int slaMinutes = switch (extracted.urgencyLevel()) {
            case "STAT" -> 10;
            case "URGENT" -> 30;
            default -> (vendor != null && vendor.getSlaTurnaroundMinutes() > 0) ? vendor.getSlaTurnaroundMinutes() : 60;
        };
        result.setSlaDeadlineAt(baseTime.plusMinutes(slaMinutes));
        AiResultRecord saved = resultRepository.save(result);

        if ("STAT".equals(extracted.urgencyLevel()) || "URGENT".equals(extracted.urgencyLevel())) {
            String title = extracted.urgencyLevel() + " AI Critical Finding ("
                    + (study != null ? study.getModality() : "IMG") + ")";
            String summary = extracted.summary() + " — Model: " + saved.getModelName()
                    + " (AI-generated – not verified; requires clinician review)";

            alertDispatcher.dispatchEvent(
                    siteId,
                    "STAT_FINDING_DETECTED",
                    "STAT".equals(extracted.urgencyLevel()) ? "CRITICAL" : "HIGH",
                    title,
                    summary,
                    "STAT-" + saved.getId(),
                    Map.of(
                            "resultId", saved.getId().toString(),
                            "studyId", saved.getStudyId().toString(),
                            "urgencyLevel", extracted.urgencyLevel(),
                            "modality", study != null && study.getModality() != null ? study.getModality() : "",
                            "slaDeadlineAt", saved.getSlaDeadlineAt().toString()));

            StatTriageItemDto itemDto = toTriageDto(saved, study);
            liveStreamService.publishCustomEvent(siteId, "STAT_ALERT_RAISED", itemDto);

            auditService.record(
                    siteId, "STAT_TRIAGE_ENGINE", "SYSTEM", "RESULT_RETURN",
                    "STAT_FINDING_ESCALATED", "AiResultRecord", saved.getId().toString(),
                    "SUCCESS", "{\"urgency\":\"" + extracted.urgencyLevel()
                            + "\",\"slaDeadlineAt\":\"" + saved.getSlaDeadlineAt() + "\"}");
        }
        return saved;
    }

    public List<StatTriageItemDto> getActiveTriageQueue(UUID siteId) {
        List<AiResultRecord> pending = resultRepository
                .findBySiteIdAndUrgencyLevelInAndStatAcknowledgedAtIsNullOrderByReceivedAtDesc(
                        siteId, List.of("STAT", "URGENT"));

        List<StatTriageItemDto> items = new ArrayList<>();
        for (AiResultRecord r : pending) {
            Optional<StudyRecord> st = studyRepository.findById(r.getStudyId());
            items.add(toTriageDto(r, st.orElse(null)));
        }

        items.sort(Comparator
                .comparingInt((StatTriageItemDto i) -> "STAT".equals(i.urgencyLevel()) ? 0 : 1)
                .thenComparing(i -> i.slaDeadlineAt() != null ? i.slaDeadlineAt() : OffsetDateTime.now()));
        return items;
    }

    @Transactional
    public StatTriageItemDto acknowledgeStatResult(
            UUID siteId,
            UUID resultId,
            String actorUsername,
            String actorRole,
            String note) {

        AiResultRecord res = resultRepository.findById(resultId)
                .filter(r -> r.getSiteId().equals(siteId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "AI result not found for site"));

        res.setStatAcknowledgedBy(actorUsername);
        res.setStatAcknowledgedAt(OffsetDateTime.now());
        AiResultRecord saved = resultRepository.save(res);

        auditService.recordWithSetting(
                siteId,
                actorUsername,
                actorRole,
                "CLINICAL_TRIAGE",
                "STAT_FINDING_ACKNOWLEDGED",
                "AiResultRecord",
                saved.getId().toString(),
                "SUCCESS",
                "Acknowledged " + saved.getUrgencyLevel() + " finding"
                        + (note != null && !note.isBlank() ? ": " + note.trim() : ""),
                "{\"urgency\":\"" + saved.getUrgencyLevel()
                        + "\",\"studyId\":\"" + saved.getStudyId()
                        + "\",\"acknowledgedBy\":\"" + actorUsername + "\"}");

        StudyRecord study = studyRepository.findById(saved.getStudyId()).orElse(null);
        StatTriageItemDto dto = toTriageDto(saved, study);
        liveStreamService.publishCustomEvent(siteId, "STAT_ALERT_ACKNOWLEDGED", dto);
        return dto;
    }

    private record TriageExtraction(String urgencyLevel, String summary) {}

    private TriageExtraction extractUrgencyAndSummary(String findingsJson) {
        if (findingsJson == null || findingsJson.isBlank()) {
            return new TriageExtraction("ROUTINE", "");
        }
        String urgency = "ROUTINE";
        String summary = "";
        try {
            JsonNode root = objectMapper.readTree(findingsJson);
            String topUrgency = root.path("urgency_level").asText(root.path("urgency").asText("")).trim().toUpperCase(Locale.ROOT);
            if ("STAT".equals(topUrgency) || "CRITICAL".equals(topUrgency)) {
                urgency = "STAT";
            } else if ("URGENT".equals(topUrgency) || "HIGH".equals(topUrgency)) {
                urgency = "URGENT";
            }

            String impression = root.path("impression_draft").asText(root.path("impression").asText(""));
            if (!impression.isBlank()) {
                summary = impression;
            }

            JsonNode findings = root.get("findings");
            List<String> criticalLabels = new ArrayList<>();
            if (findings != null && findings.isArray()) {
                for (JsonNode f : findings) {
                    String sev = f.path("severity").asText("").trim().toUpperCase(Locale.ROOT);
                    String label = f.path("label").asText(f.path("region").asText(f.path("type").asText("")));
                    String obs = f.path("observation").asText(f.path("description").asText(""));
                    String combinedLower = (label + " " + obs).toLowerCase(Locale.ROOT);

                    boolean matchesCriticalTerm = CRITICAL_CLINICAL_TERMS.stream().anyMatch(combinedLower::contains);
                    if (STAT_SEVERITIES.contains(sev) || matchesCriticalTerm) {
                        urgency = "STAT";
                        if (!label.isBlank()) {
                            criticalLabels.add(label + (!obs.isBlank() ? ": " + obs : ""));
                        }
                    } else if (URGENT_SEVERITIES.contains(sev) && !"STAT".equals(urgency)) {
                        urgency = "URGENT";
                        if (!label.isBlank()) {
                            criticalLabels.add(label);
                        }
                    }
                }
            }
            if (summary.isBlank() && !criticalLabels.isEmpty()) {
                summary = String.join("; ", criticalLabels);
            }
        } catch (Exception ignored) {
            String lower = findingsJson.toLowerCase(Locale.ROOT);
            if (CRITICAL_CLINICAL_TERMS.stream().anyMatch(lower::contains)) {
                urgency = "STAT";
                summary = "Critical keyword detected in AI findings";
            }
        }
        if (summary.length() > 480) {
            summary = summary.substring(0, 480) + "...";
        }
        return new TriageExtraction(urgency, summary);
    }

    private StatTriageItemDto toTriageDto(AiResultRecord r, StudyRecord st) {
        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime deadline = r.getSlaDeadlineAt() != null ? r.getSlaDeadlineAt() : now.plusMinutes(10);
        long remSec = Duration.between(now, deadline).getSeconds();
        return new StatTriageItemDto(
                r.getId(),
                r.getStudyId(),
                r.getSiteId(),
                r.getUrgencyLevel() != null ? r.getUrgencyLevel() : "ROUTINE",
                r.getCriticalFindingSummary() != null ? r.getCriticalFindingSummary() : "",
                r.getModelName(),
                r.getModelVersion(),
                st != null ? st.getPatientId() : "",
                st != null && st.getPatientName() != null ? st.getPatientName().replace('^', ' ').trim() : "UNKNOWN",
                st != null ? st.getAccessionNumber() : "",
                st != null ? st.getModality() : "",
                st != null ? st.getStudyDescription() : "",
                r.getReceivedAt(),
                deadline,
                remSec,
                remSec < 0 && r.getStatAcknowledgedAt() == null,
                r.getStatAcknowledgedBy(),
                r.getStatAcknowledgedAt());
    }
}
