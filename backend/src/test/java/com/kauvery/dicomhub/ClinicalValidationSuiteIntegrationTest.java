package com.kauvery.dicomhub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.config.HubProperties;
import com.kauvery.dicomhub.dicom.DicomWorkflowOrchestratorService;
import com.kauvery.dicomhub.domain.entity.HubUser;
import com.kauvery.dicomhub.domain.entity.InstanceRecord;
import com.kauvery.dicomhub.domain.repository.HubUserRepository;
import com.kauvery.dicomhub.domain.repository.RisUploadedReportRepository;
import com.kauvery.dicomhub.security.auth.JwtTokenService;
import com.kauvery.dicomhub.validation.ValidationMetricsCalculator;
import com.kauvery.dicomhub.validation.ValidationMetricsCalculator.CaseScore;
import com.kauvery.dicomhub.validation.ValidationMetricsCalculator.ValidationMetricsDto;
import com.kauvery.dicomhub.worker.RetentionCleanupWorkerService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.util.UIDUtils;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
class ClinicalValidationSuiteIntegrationTest {

    private static final UUID GROK_XRAY_VENDOR_ID = UUID.fromString("55555555-5555-5555-5555-555555555555");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private HubProperties hubProperties;

    @Autowired
    private HubUserRepository hubUserRepository;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private DicomWorkflowOrchestratorService orchestratorService;

    @Autowired
    private RisUploadedReportRepository risUploadedReportRepository;

    @Autowired
    private ValidationMetricsCalculator metricsCalculator;

    @Autowired
    private RetentionCleanupWorkerService cleanupWorkerService;

    @Test
    void shouldComputeExactRocAucAndConfusionMetricsAcrossThresholdsAndDegenerateCohorts() {
        // 1. Perfect separation
        List<CaseScore> perfect = List.of(
                new CaseScore(1, 0.95),
                new CaseScore(1, 0.85),
                new CaseScore(1, 0.72),
                new CaseScore(0, 0.25),
                new CaseScore(0, 0.12),
                new CaseScore(0, 0.04));
        ValidationMetricsDto mPerfect = metricsCalculator.compute(perfect, 0.5);
        assertThat(mPerfect.auc()).isEqualTo(1.0);
        assertThat(mPerfect.sensitivity()).isEqualTo(1.0);
        assertThat(mPerfect.specificity()).isEqualTo(1.0);
        assertThat(mPerfect.f1()).isEqualTo(1.0);
        assertThat(mPerfect.confusion().tp()).isEqualTo(3);
        assertThat(mPerfect.confusion().tn()).isEqualTo(3);
        assertThat(mPerfect.confusion().fp()).isZero();
        assertThat(mPerfect.confusion().fn()).isZero();

        // 2. Raising threshold to 0.90 turns 2 positives into FN -> sensitivity drops to 1/3
        ValidationMetricsDto mHighThresh = metricsCalculator.compute(perfect, 0.90);
        assertThat(mHighThresh.auc()).isEqualTo(1.0); // AUC is threshold-independent
        assertThat(mHighThresh.confusion().tp()).isEqualTo(1);
        assertThat(mHighThresh.confusion().fn()).isEqualTo(2);
        assertThat(mHighThresh.specificity()).isEqualTo(1.0);

        // 3. Single-class degenerate cohort returns null AUC safely without exception
        ValidationMetricsDto mDegenerate = metricsCalculator.compute(
                List.of(new CaseScore(0, 0.2), new CaseScore(0, 0.1)), 0.5);
        assertThat(mDegenerate.auc()).isNull();
        assertThat(mDegenerate.specificity()).isEqualTo(1.0);
    }

    @Test
    void shouldExecuteShadowLiveReplayValidationThroughPs315GateWithoutClinicalRisDispatch() throws Exception {
        UUID siteId = hubProperties.defaultSiteId();
        HubUser admin = hubUserRepository.findFirstBySiteIdAndUsernameIgnoreCase(siteId, "admin").orElseThrow();
        String jwt = jwtTokenService.generateToken(admin);

        List<UUID> createdStudies = new ArrayList<>();
        UUID createdDatasetId = null;

        try {
            // Ingest 2 positive cases (KUB calculus -> Grok mock flags MODERATE 0.91) and 2 negative cases (Chest PA -> NORMAL 0.97 => prob 0.03)
            for (int i = 0; i < 4; i++) {
                boolean isPositiveCase = i < 2;
                Attributes ds = new Attributes();
                ds.setString(Tag.PatientName, VR.PN, "VAL^COHORT^CASE" + i);
                ds.setString(Tag.PatientID, VR.LO, "KH-VAL-PAT-" + i);
                ds.setString(Tag.AccessionNumber, VR.SH, "KH-VAL-ACC-" + i);
                ds.setString(Tag.Modality, VR.CS, "DX");
                ds.setString(Tag.StudyDescription, VR.LO, isPositiveCase ? "X-RAY KUB ABDOMEN" : "X-RAY CHEST PA");
                ds.setString(Tag.BodyPartExamined, VR.CS, isPositiveCase ? "ABDOMEN" : "CHEST");
                ds.setDouble(Tag.SliceThickness, VR.DS, 1.5);
                ds.setString(Tag.StudyInstanceUID, VR.UI, UIDUtils.createUID());
                ds.setString(Tag.SeriesInstanceUID, VR.UI, UIDUtils.createUID());
                ds.setString(Tag.SOPInstanceUID, VR.UI, UIDUtils.createUID());
                ds.setString(Tag.SOPClassUID, VR.UI, UID.DigitalXRayImageStorageForPresentation);

                InstanceRecord inst = orchestratorService.ingestDicomInstance(
                        siteId, "KAUVERY_DX01", "DICOMHUB_AE",
                        ds.createFileMetaInformation(UID.ExplicitVRLittleEndian), ds);
                createdStudies.add(inst.getStudyId());
            }

            long risCountBefore = risUploadedReportRepository.findBySiteIdOrderByUploadedAtDesc(siteId).size();

            // 1. Create validation dataset
            MvcResult dsRes = mockMvc.perform(post("/api/v1/validation/datasets")
                            .param("siteId", siteId.toString())
                            .header("Authorization", "Bearer " + jwt)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"X-Ray Calculus vs Normal Cohort\",\"modality\":\"DX\",\"targetFinding\":\"Calculi / Abnormal\"}"))
                    .andExpect(status().isOk())
                    .andReturn();
            createdDatasetId = UUID.fromString(objectMapper.readTree(dsRes.getResponse().getContentAsString()).get("id").asText());

            // 2. Add ground-truth labeled items
            String itemsPayload = "["
                    + "{\"studyId\":\"" + createdStudies.get(0) + "\",\"groundTruthLabel\":1,\"notes\":\"Confirmed calculus\"},"
                    + "{\"studyId\":\"" + createdStudies.get(1) + "\",\"groundTruthLabel\":1,\"notes\":\"Confirmed calculus\"},"
                    + "{\"studyId\":\"" + createdStudies.get(2) + "\",\"groundTruthLabel\":0,\"notes\":\"Normal CXR\"},"
                    + "{\"studyId\":\"" + createdStudies.get(3) + "\",\"groundTruthLabel\":0,\"notes\":\"Normal CXR\"}"
                    + "]";
            mockMvc.perform(post("/api/v1/validation/datasets/" + createdDatasetId + "/items")
                            .param("siteId", siteId.toString())
                            .header("Authorization", "Bearer " + jwt)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(itemsPayload))
                    .andExpect(status().isOk());

            // 3. Execute SHADOW_LIVE_REPLAY validation run
            MvcResult runRes = mockMvc.perform(post("/api/v1/validation/runs")
                            .param("siteId", siteId.toString())
                            .header("Authorization", "Bearer " + jwt)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"datasetId\":\"" + createdDatasetId + "\",\"vendorId\":\"" + GROK_XRAY_VENDOR_ID
                                    + "\",\"executionMode\":\"SHADOW_LIVE_REPLAY\",\"threshold\":0.5}"))
                    .andExpect(status().isOk())
                    .andReturn();

            JsonNode runJson = objectMapper.readTree(runRes.getResponse().getContentAsString());
            assertThat(runJson.get("status").asText()).isEqualTo("COMPLETED");
            assertThat(runJson.get("completedCases").asInt()).isEqualTo(4);
            assertThat(runJson.get("metrics").get("auc").asDouble()).isEqualTo(1.0);
            assertThat(runJson.get("metrics").get("sensitivity").asDouble()).isEqualTo(1.0);
            assertThat(runJson.get("metrics").get("specificity").asDouble()).isEqualTo(1.0);

            // 4. Shadow validation MUST NOT dispatch any clinical RIS report
            long risCountAfter = risUploadedReportRepository.findBySiteIdOrderByUploadedAtDesc(siteId).size();
            assertThat(risCountAfter).isEqualTo(risCountBefore);

            // 5. Dynamic threshold recomputation at 0.99 shifts all predictions to negative
            String runId = runJson.get("id").asText();
            MvcResult highThreshRes = mockMvc.perform(get("/api/v1/validation/runs/" + runId)
                            .param("siteId", siteId.toString())
                            .param("threshold", "0.99")
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode highJson = objectMapper.readTree(highThreshRes.getResponse().getContentAsString());
            assertThat(highJson.get("metrics").get("confusion").get("tp").asInt()).isZero();
            assertThat(highJson.get("metrics").get("confusion").get("fn").asInt()).isEqualTo(2);

            // 6. Export CSV report
            MvcResult csvRes = mockMvc.perform(get("/api/v1/validation/runs/" + runId + "/export.csv")
                            .param("siteId", siteId.toString())
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isOk())
                    .andReturn();
            assertThat(csvRes.getResponse().getContentAsString())
                    .contains("study_id,patient_id,accession,modality")
                    .contains("KH-VAL-PAT-0");
        } finally {
            if (createdDatasetId != null) {
                mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/validation/datasets/" + createdDatasetId)
                        .param("siteId", siteId.toString())
                        .header("Authorization", "Bearer " + jwt));
            }
            for (UUID sid : createdStudies) {
                cleanupWorkerService.deleteSingleStudyAndLogs(siteId, sid, "TEST_CLEANUP");
            }
        }
    }
}
