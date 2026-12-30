package com.kauvery.dicomhub.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.config.HubProperties;
import com.kauvery.dicomhub.domain.entity.AiResultRecord;
import com.kauvery.dicomhub.domain.entity.InstanceRecord;
import com.kauvery.dicomhub.domain.entity.StudyRecord;
import com.kauvery.dicomhub.domain.repository.InstanceRecordRepository;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Sequence;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.io.DicomOutputStream;
import org.dcm4che3.util.UIDUtils;
import org.springframework.stereotype.Service;

/**
 * Feature #8: Standards-Compliant DICOM PS3.16 TID 1500 Measurement Report Builder.
 * Produces a valid Comprehensive SR (1.2.840.10008.5.1.4.1.1.88.33) DICOM Part-10 object
 * carrying VerificationFlag=UNVERIFIED, CompletionFlag=PARTIAL, and mandatory
 * "AI-generated – not verified" governance labeling. Never auto-verifies reports.
 */
@Service
public class DicomSrTid1500Builder {

    private static final DateTimeFormatter DA_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter TM_FMT = DateTimeFormatter.ofPattern("HHmmss");

    private final HubProperties hubProperties;
    private final InstanceRecordRepository instanceRecordRepository;
    private final ObjectMapper objectMapper;

    public DicomSrTid1500Builder(
            HubProperties hubProperties,
            InstanceRecordRepository instanceRecordRepository,
            ObjectMapper objectMapper) {
        this.hubProperties = hubProperties;
        this.instanceRecordRepository = instanceRecordRepository;
        this.objectMapper = objectMapper;
    }

    public Path buildAndSaveTid1500Sr(
            StudyRecord study,
            AiResultRecord result,
            String restoredPatientId,
            String restoredAccession) throws IOException {

        Attributes sr = buildTid1500Dataset(study, result, restoredPatientId, restoredAccession);

        Path dir = Path.of(hubProperties.storage().rootDir(), "ai-results",
                study.getSiteId().toString(), study.getId().toString());
        Files.createDirectories(dir);
        Path srPath = dir.resolve("tid1500-sr-" + (result.getId() != null ? result.getId() : "draft") + ".dcm");

        Attributes fmi = sr.createFileMetaInformation(UID.ExplicitVRLittleEndian);
        try (DicomOutputStream dos = new DicomOutputStream(srPath.toFile())) {
            dos.writeDataset(fmi, sr);
        }
        return srPath;
    }

    public Attributes buildTid1500Dataset(
            StudyRecord study,
            AiResultRecord result,
            String restoredPatientId,
            String restoredAccession) {

        LocalDateTime now = LocalDateTime.now();
        String sopInstanceUid = UIDUtils.createUID();
        String seriesInstanceUid = UIDUtils.createUID();

        String seriesDesc = result.getSeriesDescriptionLabel();
        if (seriesDesc == null || seriesDesc.isBlank()
                || (!seriesDesc.toLowerCase().contains("not verified") && !seriesDesc.toLowerCase().contains("ai-generated"))) {
            seriesDesc = "AI-generated – not verified";
        }

        Attributes sr = new Attributes();
        sr.setString(Tag.SpecificCharacterSet, VR.CS, "ISO_IR 192");
        sr.setString(Tag.SOPClassUID, VR.UI, UID.ComprehensiveSRStorage);
        sr.setString(Tag.SOPInstanceUID, VR.UI, sopInstanceUid);
        sr.setString(Tag.StudyInstanceUID, VR.UI, study.getStudyInstanceUid());
        sr.setString(Tag.SeriesInstanceUID, VR.UI, seriesInstanceUid);
        sr.setString(Tag.Modality, VR.CS, "SR");
        sr.setString(Tag.SeriesDescription, VR.LO, seriesDesc);
        sr.setInt(Tag.SeriesNumber, VR.IS, 901);
        sr.setInt(Tag.InstanceNumber, VR.IS, 1);

        // Restored patient & study identification
        sr.setString(Tag.PatientID, VR.LO, restoredPatientId != null ? restoredPatientId : study.getPatientId());
        sr.setString(Tag.PatientName, VR.PN, study.getPatientName() != null ? study.getPatientName() : "UNKNOWN");
        sr.setString(Tag.AccessionNumber, VR.SH, restoredAccession != null ? restoredAccession : study.getAccessionNumber());
        sr.setString(Tag.StudyDescription, VR.LO, study.getStudyDescription() != null ? study.getStudyDescription() : "");
        sr.setString(Tag.ContentDate, VR.DA, now.format(DA_FMT));
        sr.setString(Tag.ContentTime, VR.TM, now.format(TM_FMT));
        sr.setString(Tag.Manufacturer, VR.LO, "DICOM Hub Clinical AI Gateway");
        sr.setString(Tag.ManufacturerModelName, VR.LO,
                (result.getModelName() != null ? result.getModelName() : "AI-Model")
                        + " " + (result.getModelVersion() != null ? result.getModelVersion() : ""));

        // Clinical Safety Invariant: NEVER auto-verify / auto-sign
        sr.setString(Tag.CompletionFlag, VR.CS, "PARTIAL");
        sr.setString(Tag.VerificationFlag, VR.CS, "UNVERIFIED");

        // TID 1500 Document Root Container
        sr.setString(Tag.ValueType, VR.CS, "CONTAINER");
        sr.setString(Tag.ContinuityOfContent, VR.CS, "SEPARATE");
        addCodeItem(sr.newSequence(Tag.ConceptNameCodeSequence, 1), "126000", "DCM", "Imaging Measurement Report");

        Sequence tmplSeq = sr.newSequence(Tag.ContentTemplateSequence, 1);
        Attributes tmpl = new Attributes();
        tmpl.setString(Tag.MappingResource, VR.CS, "DCMR");
        tmpl.setString(Tag.TemplateIdentifier, VR.CS, "1500");
        tmplSeq.add(tmpl);

        // Current Requested Procedure Evidence Sequence (links SR cleanly to source study instances)
        List<InstanceRecord> studyInstances = instanceRecordRepository
                .findBySiteIdAndStudyIdOrderByReceivedAtAsc(study.getSiteId(), study.getId());
        if (!studyInstances.isEmpty()) {
            Sequence evSeq = sr.newSequence(Tag.CurrentRequestedProcedureEvidenceSequence, 1);
            Attributes studyRef = new Attributes();
            studyRef.setString(Tag.StudyInstanceUID, VR.UI, study.getStudyInstanceUid());
            Sequence serRefSeq = studyRef.newSequence(Tag.ReferencedSeriesSequence, 1);
            InstanceRecord firstInst = studyInstances.getFirst();
            Attributes serRef = new Attributes();
            serRef.setString(Tag.SeriesInstanceUID, VR.UI, firstInst.getSeriesInstanceUid());
            Sequence sopRefSeq = serRef.newSequence(Tag.ReferencedSOPSequence, studyInstances.size());
            for (InstanceRecord inst : studyInstances) {
                Attributes sopRef = new Attributes();
                sopRef.setString(Tag.ReferencedSOPClassUID, VR.UI,
                        inst.getSopClassUid() != null ? inst.getSopClassUid() : UID.SecondaryCaptureImageStorage);
                sopRef.setString(Tag.ReferencedSOPInstanceUID, VR.UI, inst.getSopInstanceUid());
                sopRefSeq.add(sopRef);
            }
            serRefSeq.add(serRef);
            evSeq.add(studyRef);
        }

        // Structured ContentSequence (Governance Notice, Model Attribution, Impression Draft, Findings)
        Sequence contentSeq = sr.newSequence(Tag.ContentSequence, 8);
        contentSeq.add(buildTextItem("HAS CONCEPT MOD", "121058", "DCM", "Procedure reported",
                study.getStudyDescription() != null ? study.getStudyDescription() : study.getModality()));
        contentSeq.add(buildTextItem("CONTAINS", "121106", "DCM", "Comment",
                "AI-generated – not verified. Editable clinical draft from "
                        + (result.getModelName() != null ? result.getModelName() : "AI Vendor")
                        + " (" + (result.getModelVersion() != null ? result.getModelVersion() : "v1")
                        + "). Requires licensed radiologist verification before sign-off."));

        parseFindingsIntoContentSequence(contentSeq, result.getFindingsJson());
        return sr;
    }

    private void parseFindingsIntoContentSequence(Sequence contentSeq, String findingsJson) {
        if (findingsJson == null || findingsJson.isBlank()) {
            return;
        }
        try {
            JsonNode root = objectMapper.readTree(findingsJson);
            String impression = root.path("impression_draft").asText(root.path("impression").asText(""));
            if (!impression.isBlank()) {
                contentSeq.add(buildTextItem("CONTAINS", "121073", "DCM", "Impression", impression));
            }
            String summary = root.path("anatomical_summary").asText(root.path("summary").asText(""));
            if (!summary.isBlank()) {
                contentSeq.add(buildTextItem("CONTAINS", "121071", "DCM", "Finding", summary));
            }
            JsonNode findings = root.get("findings");
            if (findings != null && findings.isArray()) {
                Attributes measurementsContainer = new Attributes();
                measurementsContainer.setString(Tag.RelationshipType, VR.CS, "CONTAINS");
                measurementsContainer.setString(Tag.ValueType, VR.CS, "CONTAINER");
                measurementsContainer.setString(Tag.ContinuityOfContent, VR.CS, "SEPARATE");
                addCodeItem(measurementsContainer.newSequence(Tag.ConceptNameCodeSequence, 1),
                        "126010", "DCM", "Imaging Measurements");
                Sequence groupSeq = measurementsContainer.newSequence(Tag.ContentSequence, findings.size());

                int idx = 0;
                for (JsonNode f : findings) {
                    idx++;
                    String label = f.path("label").asText(f.path("region").asText(f.path("type").asText("Finding-" + idx)));
                    String obs = f.path("observation").asText(f.path("description").asText(""));
                    String sev = f.path("severity").asText("UNSPECIFIED");
                    double conf = f.has("confidence") ? f.get("confidence").asDouble(0.0) : f.path("score").asDouble(0.0);
                    String text = label + " [" + sev + ", conf=" + String.format("%.2f", conf) + "]"
                            + (!obs.isBlank() ? ": " + obs : "");
                    groupSeq.add(buildTextItem("CONTAINS", "121071", "DCM", "Finding", text));
                }
                contentSeq.add(measurementsContainer);
            }
        } catch (Exception ignored) {
            contentSeq.add(buildTextItem("CONTAINS", "121071", "DCM", "Finding", findingsJson));
        }
    }

    private static Attributes buildTextItem(
            String relationshipType, String codeValue, String scheme, String meaning, String textValue) {
        Attributes item = new Attributes();
        item.setString(Tag.RelationshipType, VR.CS, relationshipType);
        item.setString(Tag.ValueType, VR.CS, "TEXT");
        addCodeItem(item.newSequence(Tag.ConceptNameCodeSequence, 1), codeValue, scheme, meaning);
        item.setString(Tag.TextValue, VR.UT, textValue != null ? textValue : "");
        return item;
    }

    private static void addCodeItem(Sequence seq, String codeValue, String codingScheme, String codeMeaning) {
        Attributes code = new Attributes();
        code.setString(Tag.CodeValue, VR.SH, codeValue);
        code.setString(Tag.CodingSchemeDesignator, VR.SH, codingScheme);
        code.setString(Tag.CodeMeaning, VR.LO, codeMeaning);
        seq.add(code);
    }
}
