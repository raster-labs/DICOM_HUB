package com.kauvery.dicomhub.dicomweb;

import com.kauvery.dicomhub.api.CommandCentreController;
import com.kauvery.dicomhub.audit.AuditService;
import com.kauvery.dicomhub.dicom.DicomNetworkScpService;
import com.kauvery.dicomhub.dicom.DicomWorkflowOrchestratorService;
import com.kauvery.dicomhub.domain.entity.HubUser;
import com.kauvery.dicomhub.domain.entity.InstanceRecord;
import com.kauvery.dicomhub.domain.entity.Site;
import com.kauvery.dicomhub.domain.entity.StudyRecord;
import com.kauvery.dicomhub.domain.repository.InstanceRecordRepository;
import com.kauvery.dicomhub.domain.repository.SiteRepository;
import com.kauvery.dicomhub.domain.repository.StudyRecordRepository;
import com.kauvery.dicomhub.viewer.DicomSliceRenderService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.io.DicomInputStream;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Feature #7: Standards-Compliant Inbound DICOMweb Server (PS3.18 STOW-RS, QIDO-RS, WADO-RS)
 * scoped strictly per hospital site_code -> site_id with SHA-256 Original Repo ingestion and full audit trails.
 */
@RestController
@RequestMapping("/api/v1/dicomweb/sites/{siteCode}")
@CrossOrigin(originPatterns = "*", allowCredentials = "true")
public class DicomWebController {

    private static final String DICOM_JSON_MEDIA_TYPE = "application/dicom+json";
    private static final String DICOM_MEDIA_TYPE = "application/dicom";

    private final SiteRepository siteRepository;
    private final StudyRecordRepository studyRecordRepository;
    private final InstanceRecordRepository instanceRecordRepository;
    private final DicomWorkflowOrchestratorService orchestratorService;
    private final DicomNetworkScpService dicomNetworkScpService;
    private final DicomSliceRenderService sliceRenderService;
    private final CommandCentreController commandCentreController;
    private final AuditService auditService;

    public DicomWebController(
            SiteRepository siteRepository,
            StudyRecordRepository studyRecordRepository,
            InstanceRecordRepository instanceRecordRepository,
            DicomWorkflowOrchestratorService orchestratorService,
            DicomNetworkScpService dicomNetworkScpService,
            DicomSliceRenderService sliceRenderService,
            CommandCentreController commandCentreController,
            AuditService auditService) {
        this.siteRepository = siteRepository;
        this.studyRecordRepository = studyRecordRepository;
        this.instanceRecordRepository = instanceRecordRepository;
        this.orchestratorService = orchestratorService;
        this.dicomNetworkScpService = dicomNetworkScpService;
        this.sliceRenderService = sliceRenderService;
        this.commandCentreController = commandCentreController;
        this.auditService = auditService;
    }

    /**
     * STOW-RS: Store Instances over the Web.
     * Supports multipart/related; type="application/dicom" and single application/dicom payloads.
     */
    @PostMapping(
            value = {"/studies", "/studies/{expectedStudyUid}"},
            produces = {DICOM_JSON_MEDIA_TYPE, MediaType.APPLICATION_JSON_VALUE})
    public ResponseEntity<Map<String, Object>> stowStudies(
            @PathVariable String siteCode,
            @PathVariable(required = false) String expectedStudyUid,
            @RequestParam(defaultValue = "MODALITY") String sourceType,
            HttpServletRequest request) throws IOException {

        Site site = resolveSite(siteCode);
        UUID siteId = site.getId();
        HubUser actor = commandCentreController.resolveActingUser(siteId);
        byte[] rawBody = request.getInputStream().readAllBytes();
        String contentType = request.getContentType() != null ? request.getContentType() : "";

        List<byte[]> parts;
        if (contentType.toLowerCase(Locale.ROOT).contains("multipart/")) {
            String boundary = extractBoundary(contentType);
            if (boundary == null || boundary.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing multipart boundary in Content-Type");
            }
            parts = parseMultipartBodies(rawBody, boundary);
        } else if (rawBody.length > 0) {
            parts = List.of(rawBody);
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Empty STOW-RS request body");
        }

        String callingAe = "RIS_PACS".equalsIgnoreCase(sourceType) ? "DICOMWEB_RIS_PACS" : "DICOMWEB_STOW";
        String calledAe = dicomNetworkScpService.getActiveAeTitle();

        List<Map<String, Object>> referencedSops = new ArrayList<>();
        List<Map<String, Object>> failedSops = new ArrayList<>();

        for (byte[] dicomBytes : parts) {
            if (dicomBytes == null || dicomBytes.length < 32) {
                failedSops.add(buildFailedSopItem("", "", 0xC000, "Payload too small to be a valid DICOM object"));
                continue;
            }
            try (DicomInputStream dis = new DicomInputStream(new ByteArrayInputStream(dicomBytes))) {
                Attributes fmi = dis.readFileMetaInformation();
                Attributes ds = dis.readDataset();
                String studyUid = ds.getString(Tag.StudyInstanceUID, "");
                String seriesUid = ds.getString(Tag.SeriesInstanceUID, "");
                String sopUid = ds.getString(Tag.SOPInstanceUID, "");
                String sopClassUid = ds.getString(Tag.SOPClassUID, UID.SecondaryCaptureImageStorage);

                if (studyUid.isBlank() || seriesUid.isBlank() || sopUid.isBlank()) {
                    failedSops.add(buildFailedSopItem(sopClassUid, sopUid, 0xC001, "Missing mandatory DICOM UIDs"));
                    continue;
                }
                if (expectedStudyUid != null && !expectedStudyUid.isBlank() && !expectedStudyUid.equals(studyUid)) {
                    failedSops.add(buildFailedSopItem(sopClassUid, sopUid, 0xC002,
                            "StudyInstanceUID mismatch against STOW-RS target URL"));
                    continue;
                }
                if (fmi == null) {
                    String tsuid = dis.getTransferSyntax() != null && !dis.getTransferSyntax().isBlank()
                            ? dis.getTransferSyntax()
                            : UID.ExplicitVRLittleEndian;
                    fmi = ds.createFileMetaInformation(tsuid);
                }

                InstanceRecord rec = orchestratorService.ingestDicomInstance(siteId, callingAe, calledAe, fmi, ds);

                Map<String, Object> refItem = new LinkedHashMap<>();
                refItem.put("00081150", dicomAttr("UI", sopClassUid));
                refItem.put("00081155", dicomAttr("UI", rec.getSopInstanceUid()));
                refItem.put("00081190", dicomAttr("UR",
                        "/api/v1/dicomweb/sites/" + site.getSiteCode()
                                + "/studies/" + studyUid
                                + "/series/" + seriesUid
                                + "/instances/" + rec.getSopInstanceUid()));
                referencedSops.add(refItem);
            } catch (Exception ex) {
                failedSops.add(buildFailedSopItem("", "", 0xC000, ex.getMessage()));
            }
        }

        auditService.record(
                siteId, actor.getUsername(), actor.getUserRole(), "STUDY_LIFECYCLE",
                "DICOMWEB_STOW_RS_RECEIVED", "StudyRecord", site.getSiteCode(),
                failedSops.isEmpty() ? "SUCCESS" : (referencedSops.isEmpty() ? "FAILURE" : "PARTIAL"),
                "{\"stored\":" + referencedSops.size() + ",\"failed\":" + failedSops.size() + "}");

        Map<String, Object> responseBody = new LinkedHashMap<>();
        if (!referencedSops.isEmpty()) {
            responseBody.put("00081199", Map.of("vr", "SQ", "Value", referencedSops));
        }
        if (!failedSops.isEmpty()) {
            responseBody.put("00081198", Map.of("vr", "SQ", "Value", failedSops));
        }

        HttpStatus httpStatus = failedSops.isEmpty()
                ? HttpStatus.OK
                : (referencedSops.isEmpty() ? HttpStatus.CONFLICT : HttpStatus.ACCEPTED);

        return ResponseEntity.status(httpStatus)
                .contentType(MediaType.parseMediaType(DICOM_JSON_MEDIA_TYPE))
                .body(responseBody);
    }

    /**
     * QIDO-RS: Query for Studies (returns application/dicom+json array).
     */
    @GetMapping(value = "/studies", produces = {DICOM_JSON_MEDIA_TYPE, MediaType.APPLICATION_JSON_VALUE})
    public ResponseEntity<List<Map<String, Object>>> qidoSearchStudies(
            @PathVariable String siteCode,
            @RequestParam(name = "Modality", required = false) String modality,
            @RequestParam(name = "00080060", required = false) String modalityTag,
            @RequestParam(name = "PatientID", required = false) String patientId,
            @RequestParam(name = "00100020", required = false) String patientIdTag,
            @RequestParam(name = "AccessionNumber", required = false) String accession,
            @RequestParam(name = "00080050", required = false) String accessionTag,
            @RequestParam(name = "StudyDescription", required = false) String studyDescription,
            @RequestParam(name = "StudyInstanceUID", required = false) String studyUid,
            @RequestParam(defaultValue = "100") int limit) {

        Site site = resolveSite(siteCode);
        String effModality = firstNonBlank(modality, modalityTag);
        String effPatId = firstNonBlank(patientId, patientIdTag);
        String effAcc = firstNonBlank(accession, accessionTag);

        List<StudyRecord> all = studyRecordRepository.findBySiteIdOrderByCreatedAtDesc(site.getId());
        List<Map<String, Object>> results = new ArrayList<>();

        for (StudyRecord s : all) {
            if (effModality != null && (s.getModality() == null || !s.getModality().equalsIgnoreCase(effModality))) {
                continue;
            }
            if (effPatId != null && (s.getPatientId() == null || !wildcardMatch(s.getPatientId(), effPatId))) {
                continue;
            }
            if (effAcc != null && (s.getAccessionNumber() == null || !wildcardMatch(s.getAccessionNumber(), effAcc))) {
                continue;
            }
            if (studyDescription != null && !studyDescription.isBlank()
                    && (s.getStudyDescription() == null || !wildcardMatch(s.getStudyDescription(), studyDescription))) {
                continue;
            }
            if (studyUid != null && !studyUid.isBlank() && !studyUid.equals(s.getStudyInstanceUid())) {
                continue;
            }

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("0020000D", dicomAttr("UI", s.getStudyInstanceUid()));
            item.put("00080061", dicomAttr("CS", s.getModality() != null ? s.getModality() : ""));
            item.put("00081030", dicomAttr("LO", s.getStudyDescription() != null ? s.getStudyDescription() : ""));
            item.put("00100020", dicomAttr("LO", s.getPatientId() != null ? s.getPatientId() : ""));
            item.put("00100010", Map.of("vr", "PN", "Value", List.of(Map.of("Alphabetic",
                    s.getPatientName() != null ? s.getPatientName() : ""))));
            item.put("00080050", dicomAttr("SH", s.getAccessionNumber() != null ? s.getAccessionNumber() : ""));
            item.put("00201206", Map.of("vr", "IS", "Value", List.of(s.getSeriesCount())));
            item.put("00201208", Map.of("vr", "IS", "Value", List.of(s.getInstanceCount())));
            item.put("00081190", dicomAttr("UR",
                    "/api/v1/dicomweb/sites/" + site.getSiteCode() + "/studies/" + s.getStudyInstanceUid()));
            results.add(item);
            if (results.size() >= Math.max(1, limit)) {
                break;
            }
        }

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(DICOM_JSON_MEDIA_TYPE))
                .body(results);
    }

    /**
     * QIDO-RS: Query Series inside a Study.
     */
    @GetMapping(
            value = "/studies/{studyUid}/series",
            produces = {DICOM_JSON_MEDIA_TYPE, MediaType.APPLICATION_JSON_VALUE})
    public ResponseEntity<List<Map<String, Object>>> qidoSearchSeries(
            @PathVariable String siteCode,
            @PathVariable String studyUid) {

        Site site = resolveSite(siteCode);
        StudyRecord study = studyRecordRepository.findBySiteIdAndStudyInstanceUid(site.getId(), studyUid)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Study not found for site"));

        List<InstanceRecord> instances = instanceRecordRepository
                .findBySiteIdAndStudyIdOrderByReceivedAtAsc(site.getId(), study.getId());

        Map<String, List<InstanceRecord>> bySeries = new LinkedHashMap<>();
        for (InstanceRecord inst : instances) {
            bySeries.computeIfAbsent(inst.getSeriesInstanceUid(), k -> new ArrayList<>()).add(inst);
        }

        List<Map<String, Object>> seriesJson = new ArrayList<>();
        int seriesIdx = 1;
        for (Map.Entry<String, List<InstanceRecord>> entry : bySeries.entrySet()) {
            InstanceRecord first = entry.getValue().getFirst();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("0020000D", dicomAttr("UI", study.getStudyInstanceUid()));
            item.put("0020000E", dicomAttr("UI", entry.getKey()));
            item.put("00080060", dicomAttr("CS", study.getModality() != null ? study.getModality() : ""));
            item.put("0008103E", dicomAttr("LO", first.getSeriesDescription() != null ? first.getSeriesDescription() : ""));
            item.put("00200011", Map.of("vr", "IS", "Value", List.of(seriesIdx++)));
            item.put("00201209", Map.of("vr", "IS", "Value", List.of(entry.getValue().size())));
            seriesJson.add(item);
        }

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(DICOM_JSON_MEDIA_TYPE))
                .body(seriesJson);
    }

    /**
     * WADO-RS: Retrieve original DICOM instance bytes with strict site_id isolation & audit tracking.
     */
    @GetMapping(
            value = "/studies/{studyUid}/series/{seriesUid}/instances/{sopUid}",
            produces = DICOM_MEDIA_TYPE)
    public ResponseEntity<byte[]> wadoRetrieveInstance(
            @PathVariable String siteCode,
            @PathVariable String studyUid,
            @PathVariable String seriesUid,
            @PathVariable String sopUid) throws IOException {

        Site site = resolveSite(siteCode);
        HubUser actor = commandCentreController.resolveActingUser(site.getId());
        InstanceRecord inst = resolveInstance(site.getId(), studyUid, seriesUid, sopUid);
        Path dcmPath = Path.of(inst.getOriginalRepoPath());
        if (!Files.exists(dcmPath)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Original DICOM object missing from repository");
        }
        byte[] bytes = Files.readAllBytes(dcmPath);

        auditService.record(
                site.getId(), actor.getUsername(), actor.getUserRole(), "STUDY_LIFECYCLE",
                "DICOMWEB_WADO_RS_RETRIEVE", "InstanceRecord", inst.getId().toString(),
                "SUCCESS", "{\"sopInstanceUid\":\"" + sopUid + "\",\"bytes\":" + bytes.length + "}");

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(DICOM_MEDIA_TYPE))
                .header("X-Original-SHA256", inst.getSha256Checksum() != null ? inst.getSha256Checksum() : "")
                .body(bytes);
    }

    /**
     * WADO-RS Rendered: Retrieve server-rendered PNG frame.
     */
    @GetMapping(
            value = "/studies/{studyUid}/series/{seriesUid}/instances/{sopUid}/rendered",
            produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> wadoRetrieveRendered(
            @PathVariable String siteCode,
            @PathVariable String studyUid,
            @PathVariable String seriesUid,
            @PathVariable String sopUid,
            @RequestParam(defaultValue = "DEFAULT") String preset,
            @RequestParam(defaultValue = "0") int frame) throws IOException {

        Site site = resolveSite(siteCode);
        HubUser actor = commandCentreController.resolveActingUser(site.getId());
        InstanceRecord inst = resolveInstance(site.getId(), studyUid, seriesUid, sopUid);
        byte[] png = sliceRenderService.renderInstanceToPng(
                inst.getId().toString(), Path.of(inst.getOriginalRepoPath()), preset, null, null, false, frame);

        auditService.record(
                site.getId(), actor.getUsername(), actor.getUserRole(), "STUDY_LIFECYCLE",
                "DICOMWEB_WADO_RS_RENDERED", "InstanceRecord", inst.getId().toString(),
                "SUCCESS", "{\"sopInstanceUid\":\"" + sopUid + "\",\"preset\":\"" + preset + "\"}");

        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .body(png);
    }

    private Site resolveSite(String siteCode) {
        return siteRepository.findBySiteCodeIgnoreCase(siteCode)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown hospital siteCode: " + siteCode));
    }

    private InstanceRecord resolveInstance(UUID siteId, String studyUid, String seriesUid, String sopUid) {
        StudyRecord study = studyRecordRepository.findBySiteIdAndStudyInstanceUid(siteId, studyUid)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Study not found for site"));
        return instanceRecordRepository.findBySiteIdAndSopInstanceUid(siteId, sopUid)
                .filter(i -> i.getStudyId().equals(study.getId()) && seriesUid.equals(i.getSeriesInstanceUid()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Instance not found for study/series/site"));
    }

    private static Map<String, Object> dicomAttr(String vr, String val) {
        return Map.of("vr", vr, "Value", List.of(val != null ? val : ""));
    }

    private static Map<String, Object> buildFailedSopItem(String sopClass, String sopUid, int failureReason, String message) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("00081150", dicomAttr("UI", sopClass));
        item.put("00081155", dicomAttr("UI", sopUid));
        item.put("00081197", Map.of("vr", "US", "Value", List.of(failureReason)));
        item.put("error", message != null ? message : "Store failed");
        return item;
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a.trim();
        if (b != null && !b.isBlank()) return b.trim();
        return null;
    }

    private static boolean wildcardMatch(String actual, String query) {
        String q = query.trim().replace("*", "").toLowerCase(Locale.ROOT);
        return q.isEmpty() || actual.toLowerCase(Locale.ROOT).contains(q);
    }

    private static String extractBoundary(String contentType) {
        for (String param : contentType.split(";")) {
            String trimmed = param.trim();
            if (trimmed.toLowerCase(Locale.ROOT).startsWith("boundary=")) {
                String val = trimmed.substring("boundary=".length()).trim();
                if (val.startsWith("\"") && val.endsWith("\"") && val.length() >= 2) {
                    val = val.substring(1, val.length() - 1);
                }
                return val;
            }
        }
        return null;
    }

    private static List<byte[]> parseMultipartBodies(byte[] raw, String boundary) {
        List<byte[]> results = new ArrayList<>();
        byte[] delim = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
        byte[] headerSep = "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);
        byte[] lfSep = "\n\n".getBytes(StandardCharsets.ISO_8859_1);

        int pos = indexOf(raw, delim, 0);
        while (pos >= 0) {
            int partStart = pos + delim.length;
            if (partStart + 1 < raw.length && raw[partStart] == '-' && raw[partStart + 1] == '-') {
                break; // closing boundary --boundary--
            }
            if (partStart + 1 < raw.length && raw[partStart] == '\r' && raw[partStart + 1] == '\n') {
                partStart += 2;
            } else if (partStart < raw.length && raw[partStart] == '\n') {
                partStart += 1;
            }

            int nextDelim = indexOf(raw, delim, partStart);
            if (nextDelim < 0) {
                break;
            }
            int partEnd = nextDelim;
            if (partEnd >= 2 && raw[partEnd - 2] == '\r' && raw[partEnd - 1] == '\n') {
                partEnd -= 2;
            } else if (partEnd >= 1 && raw[partEnd - 1] == '\n') {
                partEnd -= 1;
            }

            int bodyStart = indexOf(raw, headerSep, partStart);
            if (bodyStart >= 0 && bodyStart < partEnd) {
                bodyStart += 4;
            } else {
                int lfIdx = indexOf(raw, lfSep, partStart);
                bodyStart = (lfIdx >= 0 && lfIdx < partEnd) ? lfIdx + 2 : partStart;
            }

            if (bodyStart < partEnd) {
                results.add(Arrays.copyOfRange(raw, bodyStart, partEnd));
            }
            pos = nextDelim;
        }
        return results;
    }

    private static int indexOf(byte[] haystack, byte[] needle, int fromIndex) {
        outer:
        for (int i = fromIndex; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
