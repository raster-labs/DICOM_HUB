package com.kauvery.dicomhub.governance;

import com.kauvery.dicomhub.audit.AuditService;
import com.kauvery.dicomhub.domain.entity.AiResultRecord;
import com.kauvery.dicomhub.domain.entity.DpdpErasureRequest;
import com.kauvery.dicomhub.domain.entity.InstanceRecord;
import com.kauvery.dicomhub.domain.entity.PseudonymMapping;
import com.kauvery.dicomhub.domain.entity.RisUploadedReport;
import com.kauvery.dicomhub.domain.entity.StudyRecord;
import com.kauvery.dicomhub.domain.entity.VendorDeliveryJob;
import com.kauvery.dicomhub.domain.entity.VendorTransferAttempt;
import com.kauvery.dicomhub.domain.repository.AiResultRecordRepository;
import com.kauvery.dicomhub.domain.repository.DpdpErasureRequestRepository;
import com.kauvery.dicomhub.domain.repository.InstanceRecordRepository;
import com.kauvery.dicomhub.domain.repository.PseudonymMappingRepository;
import com.kauvery.dicomhub.domain.repository.RisUploadedReportRepository;
import com.kauvery.dicomhub.domain.repository.StudyRecordRepository;
import com.kauvery.dicomhub.domain.repository.VendorDeliveryJobRepository;
import com.kauvery.dicomhub.domain.repository.VendorTransferAttemptRepository;
import com.kauvery.dicomhub.security.PseudonymCryptoService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Feature #15: India DPDP Act 2023 Right-to-Erasure Execution Service.
 * - Matches site-scoped studies by patientIdHash (or SHA-256 of provided patientId).
 * - Strictly honors Legal Hold (`vendor_delivery_jobs.legal_hold = true`): never erases held studies.
 * - Erases original-repo files, working-copies, AI results, RIS PDFs, and AES-256 pseudonym mappings
 *   for eligible studies while preserving an immutable hash-chained erasure audit record (zero PHI).
 */
@Service
public class DpdpErasureService {

    private final StudyRecordRepository studyRepository;
    private final InstanceRecordRepository instanceRepository;
    private final VendorDeliveryJobRepository jobRepository;
    private final VendorTransferAttemptRepository attemptRepository;
    private final AiResultRecordRepository aiResultRepository;
    private final RisUploadedReportRepository risReportRepository;
    private final PseudonymMappingRepository pseudonymRepository;
    private final DpdpErasureRequestRepository erasureRequestRepository;
    private final PseudonymCryptoService cryptoService;
    private final AuditService auditService;

    public DpdpErasureService(
            StudyRecordRepository studyRepository,
            InstanceRecordRepository instanceRepository,
            VendorDeliveryJobRepository jobRepository,
            VendorTransferAttemptRepository attemptRepository,
            AiResultRecordRepository aiResultRepository,
            RisUploadedReportRepository risReportRepository,
            PseudonymMappingRepository pseudonymRepository,
            DpdpErasureRequestRepository erasureRequestRepository,
            PseudonymCryptoService cryptoService,
            AuditService auditService) {
        this.studyRepository = studyRepository;
        this.instanceRepository = instanceRepository;
        this.jobRepository = jobRepository;
        this.attemptRepository = attemptRepository;
        this.aiResultRepository = aiResultRepository;
        this.risReportRepository = risReportRepository;
        this.pseudonymRepository = pseudonymRepository;
        this.erasureRequestRepository = erasureRequestRepository;
        this.cryptoService = cryptoService;
        this.auditService = auditService;
    }

    public List<DpdpErasureRequest> listRequests(UUID siteId) {
        return erasureRequestRepository.findBySiteIdOrderByCreatedAtDesc(siteId);
    }

    @Transactional
    public DpdpErasureRequest executeRightToErasure(
            UUID siteId,
            String patientIdOrHash,
            String requestReference,
            String reason,
            String actorUsername,
            String actorRole) {

        if (patientIdOrHash == null || patientIdOrHash.isBlank()) {
            throw new IllegalArgumentException("patientId or patientIdHash is required");
        }
        String trimmed = patientIdOrHash.trim();
        String hash = trimmed.length() == 64 && trimmed.matches("[0-9a-fA-F]{64}")
                ? trimmed.toLowerCase()
                : cryptoService.sha256Hex(trimmed);

        List<StudyRecord> matchedStudies = studyRepository.findBySiteIdOrderByCreatedAtDesc(siteId).stream()
                .filter(s -> hash.equalsIgnoreCase(s.getPatientIdHash())
                        || trimmed.equalsIgnoreCase(s.getPatientId()))
                .toList();

        int studiesErased = 0;
        int filesErased = 0;
        int pseudonymsErased = 0;
        int legalHoldBlockedCount = 0;

        for (StudyRecord study : matchedStudies) {
            List<VendorDeliveryJob> jobs = jobRepository.findBySiteIdAndStudyId(siteId, study.getId());
            boolean hasLegalHold = jobs.stream().anyMatch(VendorDeliveryJob::isLegalHold);
            if (hasLegalHold) {
                legalHoldBlockedCount++;
                continue;
            }

            // 1. Delete RIS uploaded reports & files
            List<RisUploadedReport> risReports = risReportRepository
                    .findBySiteIdAndStudyIuidOrderByUploadedAtDesc(siteId, study.getStudyInstanceUid());
            for (RisUploadedReport rep : risReports) {
                filesErased += deleteFileQuietly(rep.getPdfFilePath());
                filesErased += deleteFileQuietly(rep.getDicomFilePath());
            }
            risReportRepository.deleteAll(risReports);

            // 2. Delete AI results & files
            List<AiResultRecord> results = aiResultRepository
                    .findBySiteIdAndStudyIdOrderByReceivedAtDesc(siteId, study.getId());
            for (AiResultRecord res : results) {
                filesErased += deleteFileQuietly(res.getStoragePath());
                filesErased += deleteFileQuietly(res.getPdfStoragePath());
                filesErased += deleteFileQuietly(res.getImageStoragePath());
                filesErased += deleteFileQuietly(res.getDicomStoragePath());
            }
            aiResultRepository.deleteAll(results);

            // 3. Delete Pseudonym Vault mappings
            List<PseudonymMapping> mappings = pseudonymRepository.findBySiteIdAndStudyId(siteId, study.getId());
            pseudonymsErased += mappings.size();
            pseudonymRepository.deleteAll(mappings);

            // 4. Delete Vendor transfer attempts, working copies & delivery jobs
            for (VendorDeliveryJob j : jobs) {
                List<VendorTransferAttempt> attempts = attemptRepository
                        .findBySiteIdAndJobIdOrderByAttemptNumberAsc(siteId, j.getId());
                attemptRepository.deleteAll(attempts);
                filesErased += deleteDirectoryQuietly(j.getWorkingCopyDir());
            }
            jobRepository.deleteAll(jobs);

            // 5. Delete Original DICOM Repository instances & files
            List<InstanceRecord> instances = instanceRepository
                    .findBySiteIdAndStudyIdOrderByReceivedAtAsc(siteId, study.getId());
            for (InstanceRecord inst : instances) {
                filesErased += deleteFileQuietly(inst.getOriginalRepoPath());
            }
            instanceRepository.deleteAll(instances);

            // 6. Delete StudyRecord itself (validation_dataset_items cascade automatically via FK)
            studyRepository.delete(study);
            studiesErased++;
        }

        String status;
        if (matchedStudies.isEmpty()) {
            status = "NO_RECORDS_FOUND";
        } else if (legalHoldBlockedCount > 0 && studiesErased == 0) {
            status = "BLOCKED_LEGAL_HOLD";
        } else if (legalHoldBlockedCount > 0) {
            status = "PARTIAL_LEGAL_HOLD";
        } else {
            status = "COMPLETED";
        }

        DpdpErasureRequest req = new DpdpErasureRequest();
        req.setId(UUID.randomUUID());
        req.setSiteId(siteId);
        req.setPatientIdHash(hash);
        req.setRequestReference((requestReference != null && !requestReference.isBlank())
                ? requestReference.trim()
                : "DPDP-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
        req.setReason(reason != null ? reason.trim() : "DPDP Act 2023 Right-to-Erasure request");
        req.setLegalHoldChecked(true);
        req.setStatus(status);
        req.setStudiesErased(studiesErased);
        req.setFilesErased(filesErased);
        req.setPseudonymsErased(pseudonymsErased);
        req.setRequestedBy(actorUsername);
        req.setExecutedBy(actorUsername);
        req.setCreatedAt(OffsetDateTime.now());
        req.setCompletedAt(OffsetDateTime.now());
        DpdpErasureRequest saved = erasureRequestRepository.save(req);

        auditService.recordWithSetting(
                siteId,
                actorUsername,
                actorRole,
                "DPDP_GOVERNANCE",
                "DPDP_RIGHT_TO_ERASURE_" + status,
                "DpdpErasureRequest",
                saved.getId().toString(),
                "BLOCKED_LEGAL_HOLD".equals(status) ? "BLOCKED" : "SUCCESS",
                "Ref " + saved.getRequestReference() + " (patientHash=" + hash.substring(0, 12) + "...)",
                "{\"patientIdHash\":\"" + hash + "\",\"studiesErased\":" + studiesErased
                        + ",\"filesErased\":" + filesErased + ",\"pseudonymsErased\":" + pseudonymsErased
                        + ",\"legalHoldBlocked\":" + legalHoldBlockedCount + "}");

        return saved;
    }

    private static int deleteFileQuietly(String pathStr) {
        if (pathStr == null || pathStr.isBlank()) return 0;
        try {
            return Files.deleteIfExists(Path.of(pathStr)) ? 1 : 0;
        } catch (IOException ex) {
            return 0;
        }
    }

    private static int deleteDirectoryQuietly(String dirStr) {
        if (dirStr == null || dirStr.isBlank()) return 0;
        Path dir = Path.of(dirStr);
        if (!Files.exists(dir)) return 0;
        int count = 0;
        try (Stream<Path> walk = Files.walk(dir)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path p : paths) {
                if (Files.isRegularFile(p)) count++;
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
        }
        return count;
    }
}
