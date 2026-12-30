package com.kauvery.dicomhub.governance;

import com.kauvery.dicomhub.alerts.AlertNotificationDispatcher;
import com.kauvery.dicomhub.audit.AuditService;
import com.kauvery.dicomhub.config.HubProperties;
import com.kauvery.dicomhub.domain.entity.RecordRetentionSettings;
import com.kauvery.dicomhub.domain.entity.VendorDeliveryJob;
import com.kauvery.dicomhub.domain.repository.RecordRetentionSettingsRepository;
import com.kauvery.dicomhub.domain.repository.VendorDeliveryJobRepository;
import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Feature #15: Storage Disk Quota Guardrails & Emergency Working-Copy-Only Purge.
 * NEVER touches Original DICOM Repository (storage/original-repo/**) or legal-hold jobs.
 */
@Service
public class DiskQuotaMonitorService {

    private final HubProperties hubProperties;
    private final RecordRetentionSettingsRepository retentionRepository;
    private final VendorDeliveryJobRepository jobRepository;
    private final AlertNotificationDispatcher alertDispatcher;
    private final AuditService auditService;

    public DiskQuotaMonitorService(
            HubProperties hubProperties,
            RecordRetentionSettingsRepository retentionRepository,
            VendorDeliveryJobRepository jobRepository,
            AlertNotificationDispatcher alertDispatcher,
            AuditService auditService) {
        this.hubProperties = hubProperties;
        this.retentionRepository = retentionRepository;
        this.jobRepository = jobRepository;
        this.alertDispatcher = alertDispatcher;
        this.auditService = auditService;
    }

    public record DiskQuotaStatusDto(
            UUID siteId,
            String storageRoot,
            long totalBytes,
            long usableBytes,
            long usedBytes,
            double usedPercent,
            int warnThresholdPercent,
            int criticalThresholdPercent,
            boolean autoEmergencyPurgeEnabled,
            String healthStatus,
            int emergencyCleanedJobs
    ) {}

    @Scheduled(fixedDelayString = "${hub.workers.disk-quota-check-ms:300000}")
    public void scheduledDiskQuotaCheck() {
        evaluateDiskQuota(hubProperties.defaultSiteId(), true);
    }

    public DiskQuotaStatusDto evaluateDiskQuota(UUID siteId, boolean executeGuardrails) {
        RecordRetentionSettings cfg = retentionRepository.findBySiteId(siteId).orElse(null);
        int warnPct = cfg != null ? cfg.getDiskWarnPercent() : 80;
        int critPct = cfg != null ? cfg.getDiskCriticalPercent() : 90;
        boolean autoPurge = cfg == null || cfg.isAutoEmergencyWorkingCopyPurge();

        Path root = Path.of(hubProperties.storage().rootDir());
        long total = 0L;
        long usable = 0L;
        try {
            Files.createDirectories(root);
            FileStore fs = Files.getFileStore(root);
            total = fs.getTotalSpace();
            usable = fs.getUsableSpace();
        } catch (IOException ignored) {
        }

        long used = Math.max(0L, total - usable);
        double usedPct = total > 0 ? Math.round((used * 1000.0) / total) / 10.0 : 0.0;

        String status = usedPct >= critPct ? "CRITICAL" : (usedPct >= warnPct ? "WARNING" : "HEALTHY");
        int cleanedJobs = 0;

        if (executeGuardrails && !"HEALTHY".equals(status)) {
            alertDispatcher.dispatchEvent(
                    siteId,
                    "DISK_QUOTA_WARNING",
                    status,
                    "DICOM Hub Storage Disk Quota " + status + " (" + usedPct + "% used)",
                    "Storage root " + root + " is at " + usedPct + "% capacity (warn=" + warnPct + "%, crit=" + critPct + "%).",
                    "DISK-QUOTA-" + status,
                    Map.of("usedPercent", usedPct, "usableBytes", usable));

            if ("CRITICAL".equals(status) && autoPurge) {
                cleanedJobs = executeEmergencyWorkingCopyCleanup(siteId, "DISK_QUOTA_GUARDRAIL");
            }
        }

        return new DiskQuotaStatusDto(
                siteId,
                root.toAbsolutePath().toString(),
                total,
                usable,
                used,
                usedPct,
                warnPct,
                critPct,
                autoPurge,
                status,
                cleanedJobs);
    }

    /**
     * Emergency cleanup strictly deletes ONLY eligible completed/accepted vendor working copies.
     * NEVER deletes Original DICOM Repository, pseudonym mappings, legal-hold jobs, or audit logs.
     */
    public int executeEmergencyWorkingCopyCleanup(UUID siteId, String actor) {
        Path workingCopiesRoot = Path.of(hubProperties.storage().rootDir(), "working-copies").toAbsolutePath().normalize();
        List<VendorDeliveryJob> jobs = jobRepository.findBySiteIdOrderByCreatedAtDesc(siteId);
        int cleaned = 0;

        for (VendorDeliveryJob job : jobs) {
            if (job.isLegalHold() || job.getWorkingCopyCleanedAt() != null) {
                continue;
            }
            if (!"COMPLETED".equals(job.getStatus()) && !"VENDOR_ACCEPTED".equals(job.getStatus())) {
                continue;
            }
            if (job.getWorkingCopyDir() == null || job.getWorkingCopyDir().isBlank()) {
                continue;
            }
            Path dir = Path.of(job.getWorkingCopyDir()).toAbsolutePath().normalize();
            // Safety invariant: strictly verify path is inside working-copies/ and NEVER original-repo/
            if (!dir.startsWith(workingCopiesRoot)) {
                continue;
            }
            deleteDirectoryTree(dir);
            job.setWorkingCopyCleanedAt(OffsetDateTime.now());
            jobRepository.save(job);
            cleaned++;
        }

        auditService.record(
                siteId, actor != null ? actor : "SYSTEM", "SYSTEM", "CLEANUP",
                "EMERGENCY_WORKING_COPY_PURGE", "StorageVolume", workingCopiesRoot.toString(),
                "SUCCESS", "{\"workingCopiesCleaned\":" + cleaned + ",\"originalRepoUntouched\":true}");
        return cleaned;
    }

    private static void deleteDirectoryTree(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }
}
