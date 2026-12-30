package com.kauvery.dicomhub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.audit.AuditService;
import com.kauvery.dicomhub.deid.DicomPs315DeidentifierService;
import com.kauvery.dicomhub.deid.ocr.OcrEngineRunner;
import com.kauvery.dicomhub.deid.ocr.TesseractBurnedInTextInspector;
import com.kauvery.dicomhub.deid.spi.BurnedInTextInspector.InspectionResult;
import com.kauvery.dicomhub.dicom.DicomNetworkScpService;
import com.kauvery.dicomhub.dicom.DicomWorkflowOrchestratorService;
import com.kauvery.dicomhub.dicom.StorageCommitmentScpHandler;
import com.kauvery.dicomhub.domain.entity.AiResultRecord;
import com.kauvery.dicomhub.domain.entity.AuditEvent;
import com.kauvery.dicomhub.domain.entity.DeidProfile;
import com.kauvery.dicomhub.domain.entity.DicomNodeSettings;
import com.kauvery.dicomhub.domain.entity.InstanceRecord;
import com.kauvery.dicomhub.domain.entity.PseudonymMapping;
import com.kauvery.dicomhub.domain.entity.StudyRecord;
import com.kauvery.dicomhub.domain.entity.VendorConfig;
import com.kauvery.dicomhub.domain.entity.VendorDeliveryJob;
import com.kauvery.dicomhub.domain.repository.AiResultRecordRepository;
import com.kauvery.dicomhub.domain.repository.AuditEventRepository;
import com.kauvery.dicomhub.domain.repository.DeidProfileRepository;
import com.kauvery.dicomhub.domain.repository.InstanceRecordRepository;
import com.kauvery.dicomhub.domain.repository.PseudonymMappingRepository;
import com.kauvery.dicomhub.domain.repository.RoutingRuleRepository;
import com.kauvery.dicomhub.domain.repository.StorageCommitmentRecordRepository;
import com.kauvery.dicomhub.domain.repository.StudyRecordRepository;
import com.kauvery.dicomhub.domain.repository.VendorConfigRepository;
import com.kauvery.dicomhub.domain.repository.VendorDeliveryJobRepository;
import com.kauvery.dicomhub.governance.AuditIntegrityAndExportService;
import com.kauvery.dicomhub.security.PseudonymCryptoService;
import com.kauvery.dicomhub.vendor.DicomCStoreVendorConnector;
import com.kauvery.dicomhub.vendor.VendorHttpAuthFactory;
import com.kauvery.dicomhub.vendor.spi.VendorUploadReceipt;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Sequence;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.io.DicomOutputStream;
import org.dcm4che3.net.Device;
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
class OcrTlsMarketplaceAndDpdpIntegrationTest {

    private static final UUID DEFAULT_SITE = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private TesseractBurnedInTextInspector tesseractInspector;
    @Autowired private DicomPs315DeidentifierService deidentifierService;
    @Autowired private DicomNetworkScpService scpService;
    @Autowired private DicomCStoreVendorConnector cStoreConnector;
    @Autowired private DicomWorkflowOrchestratorService orchestratorService;
    @Autowired private VendorHttpAuthFactory authFactory;
    @Autowired private AuditService auditService;
    @Autowired private AuditIntegrityAndExportService auditIntegrityService;
    @Autowired private PseudonymCryptoService cryptoService;
    @Autowired private AuditEventRepository auditEventRepository;
    @Autowired private StudyRecordRepository studyRecordRepository;
    @Autowired private InstanceRecordRepository instanceRecordRepository;
    @Autowired private StorageCommitmentRecordRepository stgCmtRepository;
    @Autowired private VendorConfigRepository vendorConfigRepository;
    @Autowired private DeidProfileRepository deidProfileRepository;
    @Autowired private RoutingRuleRepository routingRuleRepository;
    @Autowired private VendorDeliveryJobRepository jobRepository;
    @Autowired private AiResultRecordRepository aiResultRepository;
    @Autowired private PseudonymMappingRepository pseudonymMappingRepository;

    @Test
    void ocrDetectsBurnedInPhiWhitelistsMarkersFailsClosedAndMasksTargetedBbox() throws Exception {
        OcrEngineRunner originalRunner = tesseractInspector.getOcrEngineRunner();
        try {
            Attributes ds = buildGray8Dicom(128, 128, (byte) 180);
            DeidProfile profile = new DeidProfile();
            profile.setOcrPixelScanEnabled(true);
            profile.setOcrConfidenceThreshold(55.0);
            profile.setOcrSafeMarkersWhitelist("L,R,PA,AP,LAT");

            // 1. Safe orientation markers ONLY ("L", "PA") -> passes OCR
            tesseractInspector.setOcrEngineRunner(png ->
                    "level\tpage_num\tblock_num\tpar_num\tline_num\tword_num\tleft\ttop\twidth\theight\tconf\ttext\n"
                            + "5\t1\t1\t1\t1\t1\t5\t5\t10\t12\t95.0\tL\n"
                            + "5\t1\t1\t1\t1\t2\t100\t5\t18\t12\t92.0\tPA\n");
            InspectionResult cleanRes = tesseractInspector.inspect(null, ds, profile);
            assertThat(cleanRes.safe()).isTrue();

            // 2. Burned-in patient name detected at box (10, 10, 40, 12) -> blocked with bbox
            tesseractInspector.setOcrEngineRunner(png ->
                    "level\tpage_num\tblock_num\tpar_num\tline_num\tword_num\tleft\ttop\twidth\theight\tconf\ttext\n"
                            + "5\t1\t1\t1\t1\t1\t10\t10\t40\t12\t91.5\tPATIENT:\n"
                            + "5\t1\t1\t1\t1\t2\t55\t10\t36\t12\t89.0\tJOHN_DOE\n");
            InspectionResult phiRes = tesseractInspector.inspect(null, ds, profile);
            assertThat(phiRes.safe()).isFalse();
            assertThat(phiRes.riskReason()).contains("FR-14 OCR Blocked");
            assertThat(phiRes.detectedRegions()).hasSize(2);

            // 3. Targeted bbox masking blacks out ONLY OCR boxes (+4px pad), preserving center clinical pixels!
            boolean masked = deidentifierService.maskTargetedPixelRegions(ds, null, phiRes.detectedRegions());
            assertThat(masked).isTrue();
            byte[] afterMask = ds.getBytes(Tag.PixelData);
            assertThat(afterMask[12 * 128 + 15]).isEqualTo((byte) 0); // inside OCR box -> blacked out
            assertThat(afterMask[64 * 128 + 64]).isEqualTo((byte) 180); // center anatomy -> 100% preserved!
            assertThat(ds.getString(Tag.BurnedInAnnotation)).isEqualTo("NO");

            // 4. Fail-Closed when OCR binary is missing / throws IOException
            tesseractInspector.setOcrEngineRunner(png -> {
                throw new IOException("tesseract binary unavailable");
            });
            InspectionResult failClosed = tesseractInspector.inspect(null, ds, profile);
            assertThat(failClosed.safe()).isFalse();
            assertThat(failClosed.riskReason()).contains("FR-14 Fail-Closed");
        } finally {
            tesseractInspector.setOcrEngineRunner(originalRunner);
        }
    }

    @Test
    void loopbackDicomTls13CStoreAndStorageCommitmentVerificationWork() throws Exception {
        Path tempDir = Files.createTempDirectory("wave3-tls-");
        Path p12Path = tempDir.resolve("dicomhub-test.p12");
        String storePass = "changeit123";

        // Generate self-signed PKCS12 keystore/truststore via JDK keytool
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process proc = new ProcessBuilder(
                keytool, "-genkeypair", "-alias", "dicomhub", "-keyalg", "RSA", "-keysize", "2048",
                "-storetype", "PKCS12", "-keystore", p12Path.toString(),
                "-storepass", storePass, "-keypass", storePass,
                "-dname", "CN=localhost,OU=Radiology,O=Kauvery,C=IN", "-validity", "30")
                .redirectErrorStream(true)
                .start();
        assertThat(proc.waitFor()).isEqualTo(0);

        int freePort;
        try (ServerSocket ss = new ServerSocket(0)) {
            freePort = ss.getLocalPort();
        }

        DicomNodeSettings tlsSettings = new DicomNodeSettings();
        tlsSettings.setTlsEnabled(true);
        tlsSettings.setTlsKeystorePath(p12Path.toString());
        tlsSettings.setTlsKeystorePasswordEnc(authFactory.encryptSecretIfPlaintext(storePass));
        tlsSettings.setTlsTruststorePath(p12Path.toString());
        tlsSettings.setTlsTruststorePasswordEnc(authFactory.encryptSecretIfPlaintext(storePass));
        tlsSettings.setTlsRequireClientAuth(false);

        Device tlsScp = scpService.createStandaloneScpDevice("TLS_SCP_AE", "127.0.0.1", freePort, tlsSettings);
        tlsScp.bindConnections();
        try {
            // Prepare a synthetic CT DICOM file
            Attributes ds = buildGray8Dicom(32, 32, (byte) 100);
            String sopUid = ds.getString(Tag.SOPInstanceUID);
            Path dcmFile = tempDir.resolve("tls-ct.dcm");
            try (DicomOutputStream dos = new DicomOutputStream(dcmFile.toFile())) {
                dos.writeDataset(ds.createFileMetaInformation(UID.ExplicitVRLittleEndian), ds);
            }

            // Send over real DICOM TLS 1.2/1.3 using DicomCStoreVendorConnector
            VendorConfig tlsTarget = new VendorConfig();
            tlsTarget.setSiteId(DEFAULT_SITE);
            tlsTarget.setVendorCode("TLS-TARGET");
            tlsTarget.setDestinationType("DICOM_ROUTER");
            tlsTarget.setDestinationAeTitle("TLS_SCP_AE");
            tlsTarget.setDestinationHost("127.0.0.1");
            tlsTarget.setDestinationPort(freePort);
            tlsTarget.setTlsEnabled(true);
            tlsTarget.setMtlsKeystorePath(p12Path.toString());
            tlsTarget.setMtlsKeystorePasswordEnc(authFactory.encryptSecretIfPlaintext(storePass));
            tlsTarget.setMtlsTruststorePath(p12Path.toString());

            VendorUploadReceipt receipt = cStoreConnector.uploadWorkingCopy(tlsTarget, null, List.of(dcmFile), "TLS-IDEMP-1");
            assertThat(receipt.accepted()).isTrue();
            assertThat(instanceRecordRepository.findBySiteIdAndSopInstanceUid(DEFAULT_SITE, sopUid)).isPresent();

            // Storage Commitment evaluation (1 valid committed SOP + 1 missing SOP -> PARTIAL)
            StorageCommitmentScpHandler stgHandler = new StorageCommitmentScpHandler(
                    ae -> DEFAULT_SITE, instanceRecordRepository, stgCmtRepository, cryptoService, auditService, objectMapper);
            Attributes reqInfo = new Attributes();
            String txUid = UIDUtils.createUID();
            reqInfo.setString(Tag.TransactionUID, VR.UI, txUid);
            Sequence refs = reqInfo.newSequence(Tag.ReferencedSOPSequence, 2);
            Attributes validRef = new Attributes();
            validRef.setString(Tag.ReferencedSOPClassUID, VR.UI, UID.CTImageStorage);
            validRef.setString(Tag.ReferencedSOPInstanceUID, VR.UI, sopUid);
            refs.add(validRef);
            Attributes missingRef = new Attributes();
            missingRef.setString(Tag.ReferencedSOPClassUID, VR.UI, UID.CTImageStorage);
            missingRef.setString(Tag.ReferencedSOPInstanceUID, VR.UI, "2.25.99999999999999999");
            refs.add(missingRef);

            Attributes eventInfo = stgHandler.evaluateCommitment(DEFAULT_SITE, "MOD_TLS_SCU", txUid, reqInfo);
            assertThat(eventInfo.getSequence(Tag.ReferencedSOPSequence)).hasSize(1);
            assertThat(eventInfo.getSequence(Tag.FailedSOPSequence)).hasSize(1);
            assertThat(stgCmtRepository.findTop50BySiteIdOrderByCreatedAtDesc(DEFAULT_SITE))
                    .anyMatch(r -> txUid.equals(r.getTransactionUid())
                            && r.getCommittedCount() == 1 && r.getFailedCount() == 1 && "PARTIAL".equals(r.getStatus()));
        } finally {
            tlsScp.unbindConnections();
        }
    }

    @Test
    void marketplaceShadowInstallDriftAnalyticsAuditHashChainAndDpdpErasureWorkEndToEnd() throws Exception {
        String jwt = loginAsAdminAndGetJwt();

        // 1. Vendor Marketplace Catalog + Atomic Shadow Mode Install
        MvcResult catalogRes = mockMvc.perform(get("/api/v1/marketplace/templates")
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode catalog = objectMapper.readTree(catalogRes.getResponse().getContentAsString());
        assertThat(catalog.size()).isGreaterThanOrEqualTo(8);

        MvcResult installRes = mockMvc.perform(post("/api/v1/marketplace/templates/CT-BRAIN-ICH-LVO/install")
                        .header("Authorization", "Bearer " + jwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"createRoutingRule\":true}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode instJson = objectMapper.readTree(installRes.getResponse().getContentAsString());
        assertThat(instJson.get("installed").asBoolean()).isTrue();
        assertThat(instJson.get("shadowMode").asBoolean()).isTrue();
        UUID installedRuleId = UUID.fromString(instJson.get("routingRuleId").asText());
        UUID installedVendorId = UUID.fromString(instJson.get("vendorId").asText());

        // Immediately deactivate test marketplace rule so other CT tests remain unaffected
        routingRuleRepository.findById(installedRuleId).ifPresent(r -> {
            r.setActive(false);
            routingRuleRepository.save(r);
        });

        // 2. Drift Analytics: inject 3 baseline negative results (15d ago) + 3 recent STAT positive results (today)
        DeidProfile profile = deidProfileRepository.findBySiteIdOrderByProfileCodeAsc(DEFAULT_SITE).getFirst();
        Attributes baseDs = buildGray8Dicom(32, 32, (byte) 80);
        InstanceRecord analyticsInst = orchestratorService.ingestDicomInstance(
                DEFAULT_SITE, "CT_DRIFT", "DICOMHUB_AE",
                baseDs.createFileMetaInformation(UID.ExplicitVRLittleEndian), baseDs);
        VendorDeliveryJob driftJob = new VendorDeliveryJob();
        driftJob.setId(UUID.randomUUID());
        driftJob.setSiteId(DEFAULT_SITE);
        driftJob.setStudyId(analyticsInst.getStudyId());
        driftJob.setVendorId(installedVendorId);
        driftJob.setDeidProfileId(profile.getId());
        driftJob.setStatus("COMPLETED");
        driftJob = jobRepository.save(driftJob);

        for (int i = 0; i < 3; i++) {
            saveAnalyticsResult(installedVendorId, driftJob.getId(), analyticsInst.getStudyId(),
                    "ROUTINE", "{\"positive\":false,\"confidence\":0.20,\"findings\":[]}",
                    "ACCEPTED", OffsetDateTime.now().minusDays(15));
            saveAnalyticsResult(installedVendorId, driftJob.getId(), analyticsInst.getStudyId(),
                    "STAT", "{\"positive\":true,\"confidence\":0.94,\"findings\":[{\"label\":\"ICH\",\"severity\":\"CRITICAL\",\"confidence\":0.94}]}",
                    "ACCEPTED", OffsetDateTime.now().minusHours(2));
        }

        MvcResult analyticsRes = mockMvc.perform(get("/api/v1/analytics/overview?range=30d")
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode ov = objectMapper.readTree(analyticsRes.getResponse().getContentAsString());
        assertThat(ov.get("driftAlertsCount").asInt()).isGreaterThanOrEqualTo(1);

        // Verify pure-Java PDF export starts with %PDF-1.4
        MvcResult pdfRes = mockMvc.perform(get("/api/v1/analytics/export?range=30d&format=pdf")
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(new String(pdfRes.getResponse().getContentAsByteArray(), 0, 8)).startsWith("%PDF-1.4");

        // 3. Tamper-Evident Audit SHA-256 Hash Chain + Tamper Detection + Signed Export
        AuditEvent chained1 = auditService.record(DEFAULT_SITE, "admin", "SUPER_USER", "SECURITY",
                "CHAIN_TEST_1", "Audit", "1", "SUCCESS", "{\"step\":1}");
        AuditEvent chained2 = auditService.record(DEFAULT_SITE, "admin", "SUPER_USER", "SECURITY",
                "CHAIN_TEST_2", "Audit", "2", "SUCCESS", "{\"step\":2}");
        assertThat(chained1.getEventHash()).hasSize(64);
        assertThat(chained2.getPrevEventHash()).isEqualTo(chained1.getEventHash());

        MvcResult verifyOk = mockMvc.perform(get("/api/v1/audit-events/verify-chain")
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(verifyOk.getResponse().getContentAsString()).get("valid").asBoolean()).isTrue();

        // Tamper with chained1 and verify chain immediately detects tampering
        String originalAction = chained1.getAction();
        chained1.setAction("TAMPERED_MALICIOUS_EDIT");
        auditEventRepository.save(chained1);
        try {
            var broken = auditIntegrityService.verifyChain(DEFAULT_SITE);
            assertThat(broken.valid()).isFalse();
            assertThat(broken.brokenEventId()).isEqualTo(chained1.getId());
        } finally {
            chained1.setAction(originalAction);
            auditEventRepository.save(chained1);
        }

        mockMvc.perform(get("/api/v1/audit-events/export?format=csv")
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Audit-Bundle-SHA256"))
                .andExpect(header().string("X-Audit-Chain-Valid", "true"));

        // 4. Disk Quota Check
        mockMvc.perform(get("/api/v1/governance/disk-quota")
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk());

        // 5. DPDP Act 2023 Right-to-Erasure honoring Legal Hold
        String erasurePatId = "DPDP-PAT-" + UUID.randomUUID().toString().substring(0, 8);
        Attributes eligibleDs = buildGray8Dicom(32, 32, (byte) 55);
        eligibleDs.setString(Tag.PatientID, VR.LO, erasurePatId);
        InstanceRecord eligibleInst = orchestratorService.ingestDicomInstance(
                DEFAULT_SITE, "DPDP_MOD", "DICOMHUB_AE",
                eligibleDs.createFileMetaInformation(UID.ExplicitVRLittleEndian), eligibleDs);
        Path eligibleOrigFile = Path.of(eligibleInst.getOriginalRepoPath());
        assertThat(Files.exists(eligibleOrigFile)).isTrue();

        PseudonymMapping pm = new PseudonymMapping();
        pm.setId(UUID.randomUUID());
        pm.setSiteId(DEFAULT_SITE);
        pm.setStudyId(eligibleInst.getStudyId());
        pm.setVendorId(installedVendorId);
        pm.setEncryptedRealPatientId(cryptoService.encrypt(erasurePatId));
        pm.setEncryptedRealAccession(cryptoService.encrypt("ACC-DPDP"));
        pm.setOriginalStudyUid(eligibleDs.getString(Tag.StudyInstanceUID));
        pm.setPseudoPatientId("PSEUDO-DPDP-1");
        pm.setPseudoAccessionNumber("PACC-DPDP-1");
        pm.setPseudoStudyUid(UIDUtils.createUID());
        pseudonymMappingRepository.save(pm);

        // Second study for same patient WITH legal_hold = true -> must be protected!
        Attributes heldDs = buildGray8Dicom(32, 32, (byte) 66);
        heldDs.setString(Tag.PatientID, VR.LO, erasurePatId);
        InstanceRecord heldInst = orchestratorService.ingestDicomInstance(
                DEFAULT_SITE, "DPDP_MOD", "DICOMHUB_AE",
                heldDs.createFileMetaInformation(UID.ExplicitVRLittleEndian), heldDs);
        VendorDeliveryJob heldJob = new VendorDeliveryJob();
        heldJob.setId(UUID.randomUUID());
        heldJob.setSiteId(DEFAULT_SITE);
        heldJob.setStudyId(heldInst.getStudyId());
        heldJob.setVendorId(installedVendorId);
        heldJob.setDeidProfileId(profile.getId());
        heldJob.setStatus("COMPLETED");
        heldJob.setLegalHold(true);
        jobRepository.save(heldJob);

        MvcResult dpdpRes = mockMvc.perform(post("/api/v1/governance/dpdp-erasure")
                        .header("Authorization", "Bearer " + jwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"patientIdOrHash\":\"" + erasurePatId + "\",\"requestReference\":\"DPDP-REQ-42\",\"reason\":\"Patient erasure request\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode dpdpJson = objectMapper.readTree(dpdpRes.getResponse().getContentAsString());
        assertThat(dpdpJson.get("status").asText()).isEqualTo("PARTIAL_LEGAL_HOLD");
        assertThat(dpdpJson.get("studiesErased").asInt()).isEqualTo(1);
        assertThat(dpdpJson.get("pseudonymsErased").asInt()).isEqualTo(1);
        assertThat(Files.exists(eligibleOrigFile)).isFalse();
        assertThat(studyRecordRepository.findById(eligibleInst.getStudyId())).isEmpty();
        assertThat(studyRecordRepository.findById(heldInst.getStudyId())).isPresent(); // Legal Hold preserved!
    }

    private void saveAnalyticsResult(
            UUID vendorId, UUID jobId, UUID studyId, String urgency, String json, String disposition, OffsetDateTime receivedAt) {
        AiResultRecord r = new AiResultRecord();
        r.setId(UUID.randomUUID());
        r.setSiteId(DEFAULT_SITE);
        r.setJobId(jobId);
        r.setStudyId(studyId);
        r.setVendorId(vendorId);
        r.setResultType("DICOM_SR");
        r.setModelName("NeuroRapid-ICH");
        r.setModelVersion("3.1");
        r.setSeriesDescriptionLabel("AI-generated – not verified");
        r.setStoragePath("/tmp/analytics-sr.dcm");
        r.setFindingsJson(json);
        r.setUrgencyLevel(urgency);
        r.setRadiologistDisposition(disposition);
        r.setReidentified(true);
        r.setPacsForwarded(true);
        r.setReceivedAt(receivedAt);
        aiResultRepository.save(r);
    }

    private String loginAsAdminAndGetJwt() throws Exception {
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"admin\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(login.getResponse().getContentAsString()).get("token").asText();
    }

    private static Attributes buildGray8Dicom(int rows, int cols, byte fillValue) {
        Attributes ds = new Attributes();
        ds.setString(Tag.SOPClassUID, VR.UI, UID.CTImageStorage);
        ds.setString(Tag.SOPInstanceUID, VR.UI, UIDUtils.createUID());
        ds.setString(Tag.StudyInstanceUID, VR.UI, UIDUtils.createUID());
        ds.setString(Tag.SeriesInstanceUID, VR.UI, UIDUtils.createUID());
        ds.setString(Tag.Modality, VR.CS, "CT");
        ds.setString(Tag.StudyDescription, VR.LO, "WAVE3 TEST STUDY");
        ds.setString(Tag.PatientID, VR.LO, "KH-W3-" + UUID.randomUUID().toString().substring(0, 6));
        ds.setString(Tag.PatientName, VR.PN, "WAVE3^PATIENT");
        ds.setString(Tag.AccessionNumber, VR.SH, "ACC-W3");
        ds.setInt(Tag.Rows, VR.US, rows);
        ds.setInt(Tag.Columns, VR.US, cols);
        ds.setInt(Tag.SamplesPerPixel, VR.US, 1);
        ds.setString(Tag.PhotometricInterpretation, VR.CS, "MONOCHROME2");
        ds.setInt(Tag.BitsAllocated, VR.US, 8);
        ds.setInt(Tag.BitsStored, VR.US, 8);
        ds.setInt(Tag.HighBit, VR.US, 7);
        ds.setInt(Tag.PixelRepresentation, VR.US, 0);
        byte[] pixels = new byte[rows * cols];
        Arrays.fill(pixels, fillValue);
        ds.setBytes(Tag.PixelData, VR.OB, pixels);
        return ds;
    }
}
