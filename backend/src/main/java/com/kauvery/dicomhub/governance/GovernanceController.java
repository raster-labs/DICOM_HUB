package com.kauvery.dicomhub.governance;

import com.kauvery.dicomhub.api.CommandCentreController;
import com.kauvery.dicomhub.config.HubProperties;
import com.kauvery.dicomhub.domain.entity.DpdpErasureRequest;
import com.kauvery.dicomhub.domain.entity.HubUser;
import com.kauvery.dicomhub.domain.entity.StorageCommitmentRecord;
import com.kauvery.dicomhub.domain.repository.StorageCommitmentRecordRepository;
import com.kauvery.dicomhub.governance.AuditIntegrityAndExportService.HashChainVerificationDto;
import com.kauvery.dicomhub.governance.AuditIntegrityAndExportService.SignedAuditBundleDto;
import com.kauvery.dicomhub.governance.DiskQuotaMonitorService.DiskQuotaStatusDto;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Feature #15 & #12: Tamper-Evident Audit Hash Chain, Signed Audit Bundle Export,
 * Disk Quota Guardrails, DPDP Act 2023 Right-to-Erasure, and Storage Commitment Ledger REST API.
 */
@RestController
@RequestMapping("/api/v1")
@CrossOrigin(originPatterns = "*", allowCredentials = "true")
public class GovernanceController {

    private final HubProperties hubProperties;
    private final AuditIntegrityAndExportService auditIntegrityService;
    private final DiskQuotaMonitorService diskQuotaService;
    private final DpdpErasureService dpdpErasureService;
    private final StorageCommitmentRecordRepository stgCmtRepository;
    private final CommandCentreController commandCentreController;

    public GovernanceController(
            HubProperties hubProperties,
            AuditIntegrityAndExportService auditIntegrityService,
            DiskQuotaMonitorService diskQuotaService,
            DpdpErasureService dpdpErasureService,
            StorageCommitmentRecordRepository stgCmtRepository,
            CommandCentreController commandCentreController) {
        this.hubProperties = hubProperties;
        this.auditIntegrityService = auditIntegrityService;
        this.diskQuotaService = diskQuotaService;
        this.dpdpErasureService = dpdpErasureService;
        this.stgCmtRepository = stgCmtRepository;
        this.commandCentreController = commandCentreController;
    }

    public record DpdpErasureCommandDto(String patientIdOrHash, String requestReference, String reason) {}

    @GetMapping("/audit-events/verify-chain")
    public HashChainVerificationDto verifyAuditChain(@RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        return auditIntegrityService.verifyChain(sid);
    }

    @GetMapping("/audit-events/export")
    public ResponseEntity<byte[]> exportSignedAuditBundle(
            @RequestParam(required = false) UUID siteId,
            @RequestParam(defaultValue = "csv") String format) throws Exception {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        SignedAuditBundleDto bundle = auditIntegrityService.exportSignedBundle(sid, format);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + bundle.fileName() + "\"")
                .header("X-Audit-Bundle-SHA256", bundle.bundleSha256())
                .header("X-Audit-Chain-Valid", String.valueOf(bundle.chainValid()))
                .contentType(MediaType.parseMediaType(bundle.contentType()))
                .body(bundle.content());
    }

    @GetMapping("/governance/disk-quota")
    public DiskQuotaStatusDto getDiskQuota(@RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        return diskQuotaService.evaluateDiskQuota(sid, false);
    }

    @PostMapping("/governance/disk-quota/emergency-cleanup")
    public Map<String, Object> triggerEmergencyCleanup(@RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser actor = commandCentreController.resolveActingUser(sid);
        int cleaned = diskQuotaService.executeEmergencyWorkingCopyCleanup(sid, actor.getUsername());
        return Map.of("cleanedWorkingCopies", cleaned, "originalRepoUntouched", true);
    }

    @GetMapping("/governance/dpdp-erasure")
    public List<DpdpErasureRequest> listDpdpErasureRequests(@RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        return dpdpErasureService.listRequests(sid);
    }

    @PostMapping("/governance/dpdp-erasure")
    public DpdpErasureRequest executeDpdpErasure(
            @RequestParam(required = false) UUID siteId,
            @RequestBody DpdpErasureCommandDto req) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser actor = commandCentreController.enforceUserManagementAccess(
                sid, "DPDP Right-to-Erasure: " + (req != null ? req.requestReference() : ""), "DPDP");
        return dpdpErasureService.executeRightToErasure(
                sid,
                req.patientIdOrHash(),
                req.requestReference(),
                req.reason(),
                actor.getUsername(),
                actor.getUserRole());
    }

    @GetMapping("/governance/storage-commitments")
    public List<StorageCommitmentRecord> listStorageCommitments(@RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        return stgCmtRepository.findTop50BySiteIdOrderByCreatedAtDesc(sid);
    }
}
