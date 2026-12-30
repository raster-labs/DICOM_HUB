package com.kauvery.dicomhub.ingest;

import com.kauvery.dicomhub.api.CommandCentreController;
import com.kauvery.dicomhub.audit.AuditService;
import com.kauvery.dicomhub.config.HubProperties;
import com.kauvery.dicomhub.dicom.DicomNetworkScpService;
import com.kauvery.dicomhub.dicom.DicomWorkflowOrchestratorService;
import com.kauvery.dicomhub.domain.entity.HubUser;
import com.kauvery.dicomhub.domain.entity.InstanceRecord;
import com.kauvery.dicomhub.domain.entity.VendorDeliveryJob;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.io.DicomInputStream;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/**
 * Feature #4: HTTP Drag-and-Drop .dcm & .zip Study Uploader.
 * Feeds uploaded DICOM objects through the exact same immutable Original DICOM Repository
 * SHA-256 ingestion, deduplication, FR-07 validation, and routing pipeline as C-STORE SCP.
 */
@RestController
@RequestMapping("/api/v1/studies")
@CrossOrigin(originPatterns = "*", allowCredentials = "true")
public class StudyHttpUploadController {

    private static final int MAX_ZIP_ENTRIES = 2000;
    private static final long MAX_UNCOMPRESSED_ZIP_BYTES = 512L * 1024L * 1024L; // 512 MiB
    private static final Set<String> ALLOWED_UPLOAD_ROLES = Set.of(
            "SUPER_USER", "ADMINISTRATOR", "SYSTEM_ADMIN", "PACS_IT_ADMIN", "TECHNOLOGIST", "OPERATIONS");

    private final HubProperties hubProperties;
    private final DicomWorkflowOrchestratorService orchestratorService;
    private final DicomNetworkScpService dicomNetworkScpService;
    private final CommandCentreController commandCentreController;
    private final AuditService auditService;

    public StudyHttpUploadController(
            HubProperties hubProperties,
            DicomWorkflowOrchestratorService orchestratorService,
            DicomNetworkScpService dicomNetworkScpService,
            CommandCentreController commandCentreController,
            AuditService auditService) {
        this.hubProperties = hubProperties;
        this.orchestratorService = orchestratorService;
        this.dicomNetworkScpService = dicomNetworkScpService;
        this.commandCentreController = commandCentreController;
        this.auditService = auditService;
    }

    public record UploadFileErrorDto(String fileName, String reason) {}

    public record StudyUploadResponseDto(
            UUID siteId,
            int totalFilesProcessed,
            int storedInstances,
            int duplicateInstances,
            int failedFilesCount,
            List<UUID> studyIds,
            int jobsCreated,
            List<UploadFileErrorDto> errors,
            String message
    ) {}

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public StudyUploadResponseDto uploadDicomOrZipStudies(
            @RequestParam(required = false) UUID siteId,
            @RequestParam(defaultValue = "MODALITY") String sourceType,
            @RequestParam(required = false) String callingAeTitle,
            @RequestParam(defaultValue = "true") boolean autoRoute,
            @RequestParam(value = "files", required = false) List<MultipartFile> files) {

        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser actor = commandCentreController.resolveActingUser(sid);
        String role = actor.getUserRole() != null ? actor.getUserRole().toUpperCase(Locale.ROOT) : "";
        if (!actor.isActive() || !ALLOWED_UPLOAD_ROLES.contains(role)) {
            auditService.recordWithSetting(
                    sid, actor.getUsername(), actor.getUserRole(), "SECURITY",
                    "HTTP_UPLOAD_ACCESS_DENIED", "StudyRecord", "HTTP_UPLOAD",
                    "BLOCKED", "HTTP DICOM Study Upload",
                    "{\"role\":\"" + actor.getUserRole() + "\"}");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Role '" + actor.getUserRole() + "' is not authorized to upload DICOM studies.");
        }

        if (files == null || files.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "At least one .dcm or .zip file must be provided in 'files'.");
        }

        String normSourceType = "RIS_PACS".equalsIgnoreCase(sourceType) ? "RIS_PACS" : "MODALITY";
        String effectiveCallingAe = (callingAeTitle != null && !callingAeTitle.isBlank())
                ? callingAeTitle.trim().toUpperCase(Locale.ROOT)
                : ("RIS_PACS".equals(normSourceType) ? "HTTP_RIS_PACS" : "HTTP_UPLOAD_MOD");
        String activeCalledAe = dicomNetworkScpService.getActiveAeTitle();

        int processed = 0;
        int stored = 0;
        int duplicates = 0;
        Set<UUID> touchedStudyIds = new LinkedHashSet<>();
        List<UploadFileErrorDto> errors = new ArrayList<>();

        for (MultipartFile mf : files) {
            if (mf == null || mf.isEmpty()) {
                continue;
            }
            String origName = mf.getOriginalFilename() != null ? mf.getOriginalFilename() : "upload.dcm";
            String lower = origName.toLowerCase(Locale.ROOT);
            try {
                byte[] bytes = mf.getBytes();
                if (lower.endsWith(".zip") || isZipMagic(bytes)) {
                    ZipIngestOutcome zRes = ingestZipArchive(
                            sid, effectiveCallingAe, activeCalledAe, origName, bytes, touchedStudyIds, errors);
                    processed += zRes.processed();
                    stored += zRes.stored();
                    duplicates += zRes.duplicates();
                } else {
                    processed++;
                    SingleIngestOutcome sRes = ingestSingleDicomBytes(
                            sid, effectiveCallingAe, activeCalledAe, origName, bytes);
                    if (sRes.error() != null) {
                        errors.add(new UploadFileErrorDto(origName, sRes.error()));
                    } else {
                        if (sRes.duplicate()) {
                            duplicates++;
                        } else {
                            stored++;
                        }
                        if (sRes.studyId() != null) {
                            touchedStudyIds.add(sRes.studyId());
                        }
                    }
                }
            } catch (ResponseStatusException rse) {
                throw rse;
            } catch (Exception ex) {
                processed++;
                errors.add(new UploadFileErrorDto(origName, ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName()));
            }
        }

        int jobsCreated = 0;
        if (autoRoute && !touchedStudyIds.isEmpty()) {
            for (UUID studyId : touchedStudyIds) {
                try {
                    List<VendorDeliveryJob> jobs = orchestratorService.completeValidateAndRouteStudy(sid, studyId, false);
                    jobsCreated += jobs.size();
                    for (VendorDeliveryJob job : jobs) {
                        if ("QUEUED".equals(job.getStatus())) {
                            orchestratorService.processOutboundJob(sid, job.getId(), false);
                        }
                    }
                } catch (Exception ex) {
                    errors.add(new UploadFileErrorDto("study:" + studyId, "Auto-route failed: " + ex.getMessage()));
                }
            }
        }

        auditService.recordWithSetting(
                sid,
                actor.getUsername(),
                actor.getUserRole(),
                "STUDY_LIFECYCLE",
                "HTTP_DICOM_UPLOAD_COMPLETED",
                "StudyRecord",
                touchedStudyIds.isEmpty() ? "NONE" : touchedStudyIds.iterator().next().toString(),
                errors.isEmpty() ? "SUCCESS" : (stored > 0 ? "PARTIAL" : "FAILURE"),
                "HTTP Upload (" + effectiveCallingAe + "): " + stored + " stored, " + duplicates + " duplicates, "
                        + errors.size() + " errors",
                "{\"stored\":" + stored + ",\"duplicates\":" + duplicates
                        + ",\"errors\":" + errors.size() + ",\"studies\":" + touchedStudyIds.size()
                        + ",\"jobsCreated\":" + jobsCreated + "}");

        String summary = String.format(
                "HTTP upload complete: %d unique DICOM instance(s) committed to Original Repository, %d duplicate(s) skipped, %d error(s), %d study(ies) updated, %d AI/router job(s) created.",
                stored, duplicates, errors.size(), touchedStudyIds.size(), jobsCreated);

        return new StudyUploadResponseDto(
                sid,
                processed,
                stored,
                duplicates,
                errors.size(),
                new ArrayList<>(touchedStudyIds),
                jobsCreated,
                errors,
                summary);
    }

    private record SingleIngestOutcome(UUID studyId, boolean duplicate, String error) {}
    private record ZipIngestOutcome(int processed, int stored, int duplicates) {}

    private ZipIngestOutcome ingestZipArchive(
            UUID siteId,
            String callingAe,
            String calledAe,
            String zipFileName,
            byte[] zipBytes,
            Set<UUID> touchedStudyIds,
            List<UploadFileErrorDto> errors) throws IOException {

        int processed = 0;
        int stored = 0;
        int duplicates = 0;
        int entryCount = 0;
        long totalBytes = 0L;

        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String entryName = entry.getName();
                if (isUnsafeZipEntryPath(entryName)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Unsafe ZIP entry path rejected (zip-slip protection): " + entryName);
                }
                if (entry.isDirectory() || isIgnoredMetadataEntry(entryName)) {
                    zis.closeEntry();
                    continue;
                }
                entryCount++;
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "ZIP archive exceeds maximum entry limit (" + MAX_ZIP_ENTRIES + ")");
                }

                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = zis.read(buffer)) != -1) {
                    totalBytes += read;
                    if (totalBytes > MAX_UNCOMPRESSED_ZIP_BYTES) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                                "ZIP archive exceeds maximum uncompressed size limit (512 MiB)");
                    }
                    baos.write(buffer, 0, read);
                }
                zis.closeEntry();

                processed++;
                String label = zipFileName + "!" + entryName;
                SingleIngestOutcome res = ingestSingleDicomBytes(
                        siteId, callingAe, calledAe, label, baos.toByteArray());
                if (res.error() != null) {
                    errors.add(new UploadFileErrorDto(label, res.error()));
                } else {
                    if (res.duplicate()) {
                        duplicates++;
                    } else {
                        stored++;
                    }
                    if (res.studyId() != null) {
                        touchedStudyIds.add(res.studyId());
                    }
                }
            }
        }

        return new ZipIngestOutcome(processed, stored, duplicates);
    }

    private SingleIngestOutcome ingestSingleDicomBytes(
            UUID siteId,
            String callingAe,
            String calledAe,
            String fileName,
            byte[] bytes) {
        if (bytes == null || bytes.length < 32) {
            return new SingleIngestOutcome(null, false, "File too small to be a valid DICOM object");
        }
        try (DicomInputStream dis = new DicomInputStream(new ByteArrayInputStream(bytes))) {
            Attributes fmi = dis.readFileMetaInformation();
            Attributes dataset = dis.readDataset();
            if (dataset == null || dataset.isEmpty()) {
                return new SingleIngestOutcome(null, false, "Empty or unreadable DICOM dataset");
            }
            if (!dataset.containsValue(Tag.StudyInstanceUID)
                    || !dataset.containsValue(Tag.SeriesInstanceUID)
                    || !dataset.containsValue(Tag.SOPInstanceUID)) {
                return new SingleIngestOutcome(null, false,
                        "Missing mandatory StudyInstanceUID, SeriesInstanceUID, or SOPInstanceUID");
            }
            if (fmi == null) {
                String tsuid = dis.getTransferSyntax() != null && !dis.getTransferSyntax().isBlank()
                        ? dis.getTransferSyntax()
                        : UID.ExplicitVRLittleEndian;
                fmi = dataset.createFileMetaInformation(tsuid);
            }

            InstanceRecord rec = orchestratorService.ingestDicomInstance(
                    siteId, callingAe, calledAe, fmi, dataset);
            boolean wasDuplicate = rec.getDuplicateCount() > 0;
            return new SingleIngestOutcome(rec.getStudyId(), wasDuplicate, null);
        } catch (Exception ex) {
            return new SingleIngestOutcome(null, false,
                    "Invalid DICOM file (" + fileName + "): "
                            + (ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName()));
        }
    }

    private static boolean isZipMagic(byte[] bytes) {
        return bytes != null && bytes.length >= 4
                && bytes[0] == 0x50 && bytes[1] == 0x4B
                && (bytes[2] == 0x03 || bytes[2] == 0x05 || bytes[2] == 0x07)
                && (bytes[3] == 0x04 || bytes[3] == 0x06 || bytes[3] == 0x08);
    }

    private static boolean isUnsafeZipEntryPath(String entryName) {
        if (entryName == null || entryName.isBlank()) {
            return true;
        }
        if (entryName.startsWith("/") || entryName.startsWith("\\") || entryName.contains(":")) {
            return true;
        }
        String normalized = entryName.replace('\\', '/');
        for (String segment : normalized.split("/")) {
            if ("..".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isIgnoredMetadataEntry(String entryName) {
        String norm = entryName.replace('\\', '/');
        String base = norm.contains("/") ? norm.substring(norm.lastIndexOf('/') + 1) : norm;
        return norm.startsWith("__MACOSX/")
                || norm.contains("/__MACOSX/")
                || base.startsWith(".")
                || "DICOMDIR".equalsIgnoreCase(base)
                || "Thumbs.db".equalsIgnoreCase(base);
    }
}
