package com.kauvery.dicomhub.analytics;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.domain.entity.AiResultRecord;
import com.kauvery.dicomhub.domain.entity.StudyRecord;
import com.kauvery.dicomhub.domain.entity.VendorConfig;
import com.kauvery.dicomhub.domain.entity.VendorDeliveryJob;
import com.kauvery.dicomhub.domain.repository.AiResultRecordRepository;
import com.kauvery.dicomhub.domain.repository.StudyRecordRepository;
import com.kauvery.dicomhub.domain.repository.VendorConfigRepository;
import com.kauvery.dicomhub.domain.repository.VendorDeliveryJobRepository;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * Feature #3: Real-Time AI Model Drift, SLA Latency (P50/P95) & Clinical Agreement Analytics Service.
 * Computes rolling 7d vs 30d positivity & confidence drift, flags shifts > 15% or > 2 sigma,
 * summarizes Radiologist Clinical Agreement (ACCEPTED / EDITED / REJECTED / PENDING_REVIEW),
 * and exports executive CSV & pure-Java PDF Management Reports.
 */
@Service
public class AnalyticsService {

    private static final Set<String> ABNORMAL_SEVERITIES = Set.of(
            "MILD", "MODERATE", "SEVERE", "CRITICAL", "HIGH", "ABNORMAL", "POSITIVE", "URGENT", "STAT");

    private final StudyRecordRepository studyRepository;
    private final VendorConfigRepository vendorRepository;
    private final VendorDeliveryJobRepository jobRepository;
    private final AiResultRecordRepository resultRepository;
    private final ObjectMapper objectMapper;

    public AnalyticsService(
            StudyRecordRepository studyRepository,
            VendorConfigRepository vendorRepository,
            VendorDeliveryJobRepository jobRepository,
            AiResultRecordRepository resultRepository,
            ObjectMapper objectMapper) {
        this.studyRepository = studyRepository;
        this.vendorRepository = vendorRepository;
        this.jobRepository = jobRepository;
        this.resultRepository = resultRepository;
        this.objectMapper = objectMapper;
    }

    public record VolumeTrendPointDto(String bucketLabel, int studiesReceived, int jobsCompleted, int jobsFailed) {}

    public record VendorSlaLatencyDto(
            UUID vendorId,
            String vendorCode,
            String vendorName,
            int totalJobs,
            int completedJobs,
            int failedJobs,
            double avgTurnaroundSeconds,
            double p50Seconds,
            double p95Seconds,
            int slaMinutes,
            double slaCompliancePercent
    ) {}

    public record ModelDriftMetricDto(
            UUID vendorId,
            String vendorCode,
            String vendorName,
            String modelName,
            int recent7dCount,
            int baseline30dCount,
            double recent7dPositivityRate,
            double baseline30dPositivityRate,
            double positivityDelta,
            double recent7dAvgConfidence,
            double baseline30dAvgConfidence,
            boolean driftAlert,
            String driftReason
    ) {}

    public record ClinicalAgreementRowDto(
            UUID vendorId,
            String vendorCode,
            String vendorName,
            int acceptedCount,
            int editedCount,
            int rejectedCount,
            int pendingReviewCount,
            double agreementRatePercent
    ) {}

    public record AnalyticsOverviewDto(
            UUID siteId,
            String range,
            int totalStudiesInRange,
            int totalJobsInRange,
            int totalResultsInRange,
            int driftAlertsCount,
            List<VolumeTrendPointDto> volumeTrends,
            List<VendorSlaLatencyDto> vendorSlaMetrics,
            List<ModelDriftMetricDto> modelDriftMetrics,
            List<ClinicalAgreementRowDto> clinicalAgreementMatrix
    ) {}

    public AnalyticsOverviewDto computeOverview(UUID siteId, String range) {
        String normRange = normalizeRange(range);
        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime windowStart = switch (normRange) {
            case "24h" -> now.minusHours(24);
            case "7d" -> now.minusDays(7);
            default -> now.minusDays(30);
        };

        List<StudyRecord> allStudies = studyRepository.findBySiteIdOrderByCreatedAtDesc(siteId);
        List<VendorDeliveryJob> allJobs = jobRepository.findBySiteIdOrderByCreatedAtDesc(siteId);
        List<AiResultRecord> allResults = resultRepository.findBySiteIdOrderByReceivedAtDesc(siteId);
        Map<UUID, VendorConfig> vendorMap = vendorRepository.findBySiteIdOrderByVendorCodeAsc(siteId).stream()
                .collect(Collectors.toMap(VendorConfig::getId, v -> v, (a, b) -> a));

        List<StudyRecord> rangeStudies = allStudies.stream()
                .filter(s -> s.getCreatedAt() != null && !s.getCreatedAt().isBefore(windowStart))
                .toList();
        List<VendorDeliveryJob> rangeJobs = allJobs.stream()
                .filter(j -> j.getCreatedAt() != null && !j.getCreatedAt().isBefore(windowStart))
                .toList();
        List<AiResultRecord> rangeResults = allResults.stream()
                .filter(r -> r.getReceivedAt() != null && !r.getReceivedAt().isBefore(windowStart))
                .toList();

        List<VolumeTrendPointDto> trends = buildVolumeTrends(normRange, now, rangeStudies, rangeJobs);
        List<VendorSlaLatencyDto> slaList = buildVendorSlaMetrics(vendorMap, rangeJobs);
        List<ModelDriftMetricDto> driftList = buildModelDriftMetrics(vendorMap, allResults, now);
        List<ClinicalAgreementRowDto> agreementList = buildClinicalAgreementMatrix(vendorMap, rangeResults);

        int driftAlerts = (int) driftList.stream().filter(ModelDriftMetricDto::driftAlert).count();

        return new AnalyticsOverviewDto(
                siteId,
                normRange,
                rangeStudies.size(),
                rangeJobs.size(),
                rangeResults.size(),
                driftAlerts,
                trends,
                slaList,
                driftList,
                agreementList);
    }

    public String exportCsv(UUID siteId, String range) {
        AnalyticsOverviewDto ov = computeOverview(siteId, range);
        StringBuilder sb = new StringBuilder();
        sb.append("SECTION,VENDOR_CODE,VENDOR_NAME,METRIC_1,METRIC_2,METRIC_3,METRIC_4,STATUS\n");
        for (VendorSlaLatencyDto s : ov.vendorSlaMetrics()) {
            sb.append("SLA_LATENCY,")
                    .append(csv(s.vendorCode())).append(',')
                    .append(csv(s.vendorName())).append(',')
                    .append("jobs=").append(s.totalJobs()).append(',')
                    .append("p50_sec=").append(s.p50Seconds()).append(',')
                    .append("p95_sec=").append(s.p95Seconds()).append(',')
                    .append("sla_pct=").append(s.slaCompliancePercent()).append("%,")
                    .append(s.slaCompliancePercent() >= 90.0 ? "HEALTHY" : "BREACH_RISK").append('\n');
        }
        for (ModelDriftMetricDto d : ov.modelDriftMetrics()) {
            sb.append("MODEL_DRIFT,")
                    .append(csv(d.vendorCode())).append(',')
                    .append(csv(d.vendorName())).append(',')
                    .append("recent7d_pos=").append(d.recent7dPositivityRate()).append(',')
                    .append("base30d_pos=").append(d.baseline30dPositivityRate()).append(',')
                    .append("delta=").append(d.positivityDelta()).append(',')
                    .append("n7d=").append(d.recent7dCount()).append(',')
                    .append(d.driftAlert() ? "DRIFT_ALERT" : "STABLE").append('\n');
        }
        for (ClinicalAgreementRowDto a : ov.clinicalAgreementMatrix()) {
            sb.append("CLINICAL_AGREEMENT,")
                    .append(csv(a.vendorCode())).append(',')
                    .append(csv(a.vendorName())).append(',')
                    .append("accepted=").append(a.acceptedCount()).append(',')
                    .append("edited=").append(a.editedCount()).append(',')
                    .append("rejected=").append(a.rejectedCount()).append(',')
                    .append("agreement_pct=").append(a.agreementRatePercent()).append("%,")
                    .append("PENDING=").append(a.pendingReviewCount()).append('\n');
        }
        return sb.toString();
    }

    /**
     * Pure-Java valid PDF 1.4 Management Report exporter (zero external PDF library dependencies).
     */
    public byte[] exportPdfManagementReport(UUID siteId, String range) {
        AnalyticsOverviewDto ov = computeOverview(siteId, range);
        List<String> lines = new ArrayList<>();
        lines.add("DICOM HUB - CLINICAL AI DRIFT, SLA & AGREEMENT MANAGEMENT REPORT");
        lines.add("Site ID: " + siteId + " | Range: " + ov.range() + " | Generated: " + OffsetDateTime.now().toLocalDate());
        lines.add("Studies: " + ov.totalStudiesInRange() + " | Jobs: " + ov.totalJobsInRange()
                + " | Results: " + ov.totalResultsInRange() + " | Active Drift Alerts: " + ov.driftAlertsCount());
        lines.add("----------------------------------------------------------------------");
        lines.add("1. VENDOR TURNAROUND LATENCY (P50 / P95) & SLA ADHERENCE");
        for (VendorSlaLatencyDto s : ov.vendorSlaMetrics()) {
            lines.add(String.format("  %-18s Jobs:%d Comp:%d P50:%.1fs P95:%.1fs SLA:%dm (%.1f%%)",
                    truncate(s.vendorCode(), 18), s.totalJobs(), s.completedJobs(),
                    s.p50Seconds(), s.p95Seconds(), s.slaMinutes(), s.slaCompliancePercent()));
        }
        lines.add("2. AI MODEL DRIFT MONITOR (7-DAY ROLLING VS 30-DAY BASELINE)");
        for (ModelDriftMetricDto d : ov.modelDriftMetrics()) {
            lines.add(String.format("  %-18s 7dPos:%.1f%% 30dPos:%.1f%% Delta:%+.1f%% Status:%s",
                    truncate(d.vendorCode(), 18), d.recent7dPositivityRate() * 100,
                    d.baseline30dPositivityRate() * 100, d.positivityDelta() * 100,
                    d.driftAlert() ? "DRIFT ALERT" : "STABLE"));
        }
        lines.add("3. RADIOLOGIST CLINICAL AGREEMENT MATRIX");
        for (ClinicalAgreementRowDto a : ov.clinicalAgreementMatrix()) {
            lines.add(String.format("  %-18s Acc:%d Edit:%d Rej:%d Pend:%d Agreement:%.1f%%",
                    truncate(a.vendorCode(), 18), a.acceptedCount(), a.editedCount(),
                    a.rejectedCount(), a.pendingReviewCount(), a.agreementRatePercent()));
        }
        lines.add("----------------------------------------------------------------------");
        lines.add("Governance: All AI outputs are draft clinical decision support (not verified).");
        return buildMinimalPdf(lines);
    }

    private List<VolumeTrendPointDto> buildVolumeTrends(
            String range, OffsetDateTime now, List<StudyRecord> studies, List<VendorDeliveryJob> jobs) {
        int buckets = "24h".equals(range) ? 8 : ("7d".equals(range) ? 7 : 10);
        long bucketMinutes = "24h".equals(range) ? 180L : ("7d".equals(range) ? 1440L : 4320L);
        DateTimeFormatter fmt = "24h".equals(range) ? DateTimeFormatter.ofPattern("HH:mm") : DateTimeFormatter.ofPattern("MM-dd");

        List<VolumeTrendPointDto> points = new ArrayList<>();
        for (int i = buckets - 1; i >= 0; i--) {
            OffsetDateTime start = now.minusMinutes((i + 1) * bucketMinutes);
            OffsetDateTime end = now.minusMinutes(i * bucketMinutes);
            int stCount = (int) studies.stream()
                    .filter(s -> s.getCreatedAt() != null && !s.getCreatedAt().isBefore(start) && s.getCreatedAt().isBefore(end))
                    .count();
            int compCount = (int) jobs.stream()
                    .filter(j -> j.getCreatedAt() != null && !j.getCreatedAt().isBefore(start) && j.getCreatedAt().isBefore(end))
                    .filter(j -> "COMPLETED".equals(j.getStatus()) || "VENDOR_ACCEPTED".equals(j.getStatus()))
                    .count();
            int failCount = (int) jobs.stream()
                    .filter(j -> j.getCreatedAt() != null && !j.getCreatedAt().isBefore(start) && j.getCreatedAt().isBefore(end))
                    .filter(j -> "FAILED".equals(j.getStatus()) || "DEIDENTIFICATION_FAILED".equals(j.getStatus()))
                    .count();
            points.add(new VolumeTrendPointDto(end.format(fmt), stCount, compCount, failCount));
        }
        return points;
    }

    private List<VendorSlaLatencyDto> buildVendorSlaMetrics(
            Map<UUID, VendorConfig> vendorMap, List<VendorDeliveryJob> jobs) {
        Map<UUID, List<VendorDeliveryJob>> byVendor = jobs.stream()
                .collect(Collectors.groupingBy(VendorDeliveryJob::getVendorId));
        List<VendorSlaLatencyDto> rows = new ArrayList<>();
        for (Map.Entry<UUID, VendorConfig> entry : vendorMap.entrySet()) {
            VendorConfig v = entry.getValue();
            List<VendorDeliveryJob> vJobs = byVendor.getOrDefault(v.getId(), List.of());
            List<Double> latencies = new ArrayList<>();
            int completed = 0;
            int failed = 0;
            int withinSla = 0;
            long slaSec = Math.max(1, v.getSlaTurnaroundMinutes()) * 60L;

            for (VendorDeliveryJob j : vJobs) {
                if ("COMPLETED".equals(j.getStatus()) || "VENDOR_ACCEPTED".equals(j.getStatus())) {
                    completed++;
                    OffsetDateTime endTs = j.getResultReceivedAt() != null ? j.getResultReceivedAt()
                            : (j.getVendorAcceptedAt() != null ? j.getVendorAcceptedAt() : j.getUpdatedAt());
                    if (j.getCreatedAt() != null && endTs != null) {
                        double sec = Math.max(0.1, Duration.between(j.getCreatedAt(), endTs).toMillis() / 1000.0);
                        latencies.add(sec);
                        if (sec <= slaSec) withinSla++;
                    }
                } else if ("FAILED".equals(j.getStatus()) || "DEIDENTIFICATION_FAILED".equals(j.getStatus())) {
                    failed++;
                }
            }
            Collections.sort(latencies);
            double avg = latencies.isEmpty() ? 0.0 : latencies.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
            double p50 = percentile(latencies, 0.50);
            double p95 = percentile(latencies, 0.95);
            double slaPct = latencies.isEmpty() ? 100.0 : (withinSla * 100.0 / latencies.size());

            rows.add(new VendorSlaLatencyDto(
                    v.getId(), v.getVendorCode(), v.getVendorName(),
                    vJobs.size(), completed, failed,
                    round1(avg), round1(p50), round1(p95),
                    v.getSlaTurnaroundMinutes(), round1(slaPct)));
        }
        return rows;
    }

    private List<ModelDriftMetricDto> buildModelDriftMetrics(
            Map<UUID, VendorConfig> vendorMap, List<AiResultRecord> allResults, OffsetDateTime now) {
        OffsetDateTime cutoff7d = now.minusDays(7);
        OffsetDateTime cutoff30d = now.minusDays(30);

        Map<UUID, List<AiResultRecord>> byVendor = allResults.stream()
                .filter(r -> r.getReceivedAt() != null && !r.getReceivedAt().isBefore(cutoff30d))
                .collect(Collectors.groupingBy(AiResultRecord::getVendorId));

        List<ModelDriftMetricDto> metrics = new ArrayList<>();
        for (Map.Entry<UUID, List<AiResultRecord>> entry : byVendor.entrySet()) {
            UUID vid = entry.getKey();
            VendorConfig v = vendorMap.get(vid);
            List<AiResultRecord> list30 = entry.getValue();
            List<AiResultRecord> list7 = list30.stream()
                    .filter(r -> r.getReceivedAt() != null && !r.getReceivedAt().isBefore(cutoff7d))
                    .toList();

            // Baseline excludes recent 7d when older baseline exists, else compares against full 30d
            List<AiResultRecord> baseline = list30.stream()
                    .filter(r -> r.getReceivedAt() != null && r.getReceivedAt().isBefore(cutoff7d))
                    .toList();
            if (baseline.isEmpty()) {
                baseline = list30;
            }

            double[] stats7 = computePositivityAndConfidence(list7);
            double[] statsBase = computePositivityAndConfidence(baseline);
            double delta = stats7[0] - statsBase[0];

            // Drift flag: > 15% absolute positivity shift OR > 2 sigma binomial shift (with min sample >= 3)
            double se = baseline.size() > 0 && list7.size() > 0
                    ? Math.sqrt(Math.max(0.0001, statsBase[0] * (1.0 - statsBase[0])) / list7.size())
                    : 1.0;
            boolean significantShift = list7.size() >= 2 && baseline.size() >= 2
                    && (Math.abs(delta) > 0.15 || Math.abs(delta) > 2.0 * se);

            String reason = significantShift
                    ? String.format("Positivity rate shifted by %+.1f%% (7d=%.1f%% vs baseline=%.1f%%)",
                            delta * 100, stats7[0] * 100, statsBase[0] * 100)
                    : "Within normal statistical envelope";

            String modelName = list30.getFirst().getModelName();
            metrics.add(new ModelDriftMetricDto(
                    vid,
                    v != null ? v.getVendorCode() : vid.toString().substring(0, 8),
                    v != null ? v.getVendorName() : modelName,
                    modelName,
                    list7.size(),
                    baseline.size(),
                    round3(stats7[0]),
                    round3(statsBase[0]),
                    round3(delta),
                    round3(stats7[1]),
                    round3(statsBase[1]),
                    significantShift,
                    reason));
        }
        return metrics;
    }

    private List<ClinicalAgreementRowDto> buildClinicalAgreementMatrix(
            Map<UUID, VendorConfig> vendorMap, List<AiResultRecord> results) {
        Map<UUID, List<AiResultRecord>> byVendor = results.stream()
                .collect(Collectors.groupingBy(AiResultRecord::getVendorId));
        List<ClinicalAgreementRowDto> rows = new ArrayList<>();
        for (Map.Entry<UUID, List<AiResultRecord>> entry : byVendor.entrySet()) {
            UUID vid = entry.getKey();
            VendorConfig v = vendorMap.get(vid);
            int acc = 0, edit = 0, rej = 0, pend = 0;
            for (AiResultRecord r : entry.getValue()) {
                String d = r.getRadiologistDisposition() != null ? r.getRadiologistDisposition().toUpperCase(Locale.ROOT) : "PENDING_REVIEW";
                if (d.contains("ACCEPT") || d.contains("AGREE")) acc++;
                else if (d.contains("EDIT") || d.contains("MODIF")) edit++;
                else if (d.contains("REJECT") || d.contains("DISAGREE")) rej++;
                else pend++;
            }
            int reviewed = acc + edit + rej;
            double agreePct = reviewed > 0 ? ((acc + 0.5 * edit) * 100.0 / reviewed) : 0.0;
            rows.add(new ClinicalAgreementRowDto(
                    vid,
                    v != null ? v.getVendorCode() : vid.toString().substring(0, 8),
                    v != null ? v.getVendorName() : "AI Vendor",
                    acc, edit, rej, pend, round1(agreePct)));
        }
        return rows;
    }

    private double[] computePositivityAndConfidence(List<AiResultRecord> list) {
        if (list.isEmpty()) return new double[]{0.0, 0.0};
        int pos = 0;
        double confSum = 0.0;
        for (AiResultRecord r : list) {
            boolean isPos = false;
            double maxConf = 0.0;
            try {
                if (r.getFindingsJson() != null && !r.getFindingsJson().isBlank()) {
                    JsonNode root = objectMapper.readTree(r.getFindingsJson());
                    if (root.has("positive") && root.get("positive").asBoolean()) isPos = true;
                    if (root.has("confidence")) maxConf = Math.max(maxConf, root.get("confidence").asDouble(0.0));
                    JsonNode findings = root.get("findings");
                    if (findings != null && findings.isArray()) {
                        for (JsonNode f : findings) {
                            double c = f.has("confidence") ? f.get("confidence").asDouble(0.0) : f.path("score").asDouble(0.0);
                            maxConf = Math.max(maxConf, c);
                            String sev = f.path("severity").asText("").toUpperCase(Locale.ROOT);
                            if (ABNORMAL_SEVERITIES.contains(sev)) isPos = true;
                        }
                    }
                }
            } catch (Exception ignored) {}
            if ("STAT".equalsIgnoreCase(r.getUrgencyLevel()) || "URGENT".equalsIgnoreCase(r.getUrgencyLevel())) {
                isPos = true;
            }
            if (isPos) pos++;
            confSum += maxConf;
        }
        return new double[]{(double) pos / list.size(), confSum / list.size()};
    }

    private static byte[] buildMinimalPdf(List<String> lines) {
        StringBuilder stream = new StringBuilder();
        stream.append("BT\n/F1 10 Tf\n40 760 Td\n14 TL\n");
        for (String line : lines) {
            String safe = line.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)");
            stream.append("(").append(safe).append(") Tj T*\n");
        }
        stream.append("ET\n");
        byte[] contentBytes = stream.toString().getBytes(StandardCharsets.ISO_8859_1);

        ByteArrayOutputStream pdf = new ByteArrayOutputStream();
        List<Integer> offsets = new ArrayList<>();
        writeAscii(pdf, "%PDF-1.4\n");
        offsets.add(pdf.size());
        writeAscii(pdf, "1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n");
        offsets.add(pdf.size());
        writeAscii(pdf, "2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n");
        offsets.add(pdf.size());
        writeAscii(pdf, "3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >> endobj\n");
        offsets.add(pdf.size());
        writeAscii(pdf, "4 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Courier >> endobj\n");
        offsets.add(pdf.size());
        writeAscii(pdf, "5 0 obj << /Length " + contentBytes.length + " >> stream\n");
        pdf.write(contentBytes, 0, contentBytes.length);
        writeAscii(pdf, "endstream endobj\n");

        int xrefPos = pdf.size();
        writeAscii(pdf, "xref\n0 " + (offsets.size() + 1) + "\n0000000000 65535 f \n");
        for (int off : offsets) {
            writeAscii(pdf, String.format("%010d 00000 n \n", off));
        }
        writeAscii(pdf, "trailer << /Size " + (offsets.size() + 1) + " /Root 1 0 R >>\nstartxref\n" + xrefPos + "\n%%EOF\n");
        return pdf.toByteArray();
    }

    private static void writeAscii(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.ISO_8859_1);
        out.write(b, 0, b.length);
    }

    private static double percentile(List<Double> sorted, double p) {
        if (sorted.isEmpty()) return 0.0;
        int idx = (int) Math.ceil(p * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, idx)));
    }

    private static String normalizeRange(String range) {
        if ("24h".equalsIgnoreCase(range)) return "24h";
        if ("7d".equalsIgnoreCase(range)) return "7d";
        return "30d";
    }

    private static double round1(double v) { return Math.round(v * 10.0) / 10.0; }
    private static double round3(double v) { return Math.round(v * 1000.0) / 1000.0; }
    private static String csv(String s) { return s == null ? "" : "\"" + s.replace("\"", "\"\"") + "\""; }
    private static String truncate(String s, int max) { return s == null ? "" : (s.length() <= max ? s : s.substring(0, max)); }
}
