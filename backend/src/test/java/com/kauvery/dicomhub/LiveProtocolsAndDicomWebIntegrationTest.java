package com.kauvery.dicomhub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.dicom.DicomWorkflowOrchestratorService;
import com.kauvery.dicomhub.domain.entity.AiResultRecord;
import com.kauvery.dicomhub.domain.entity.DeidProfile;
import com.kauvery.dicomhub.domain.entity.PacsDestination;
import com.kauvery.dicomhub.domain.entity.RoutingRule;
import com.kauvery.dicomhub.domain.entity.StudyRecord;
import com.kauvery.dicomhub.domain.entity.VendorConfig;
import com.kauvery.dicomhub.domain.entity.VendorDeliveryJob;
import com.kauvery.dicomhub.domain.repository.DeidProfileRepository;
import com.kauvery.dicomhub.domain.repository.RoutingRuleRepository;
import com.kauvery.dicomhub.domain.repository.StudyRecordRepository;
import com.kauvery.dicomhub.domain.repository.VendorConfigRepository;
import com.kauvery.dicomhub.domain.repository.VendorDeliveryJobRepository;
import com.kauvery.dicomhub.report.DicomSrTid1500Builder;
import com.kauvery.dicomhub.report.ReportIntegrationDispatcher;
import com.kauvery.dicomhub.vendor.AsyncVendorResultPollerService;
import com.kauvery.dicomhub.vendor.DicomWebStowVendorConnector;
import com.kauvery.dicomhub.vendor.VendorHttpAuthFactory;
import com.kauvery.dicomhub.vendor.spi.VendorUploadReceipt;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.io.DicomInputStream;
import org.dcm4che3.io.DicomOutputStream;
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
class LiveProtocolsAndDicomWebIntegrationTest {

    private static final UUID DEFAULT_SITE = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private DicomWebStowVendorConnector stowConnector;
    @Autowired private VendorHttpAuthFactory authFactory;
    @Autowired private AsyncVendorResultPollerService pollerService;
    @Autowired private DicomWorkflowOrchestratorService orchestratorService;
    @Autowired private DicomSrTid1500Builder srBuilder;
    @Autowired private ReportIntegrationDispatcher reportDispatcher;
    @Autowired private DeidProfileRepository deidProfileRepository;
    @Autowired private VendorConfigRepository vendorConfigRepository;
    @Autowired private RoutingRuleRepository routingRuleRepository;
    @Autowired private StudyRecordRepository studyRecordRepository;
    @Autowired private VendorDeliveryJobRepository jobRepository;

    @Test
    void liveStowRsOAuth2CachingRest503RetryAndResultPollingWorkEndToEnd() throws Exception {
        AtomicInteger tokenCalls = new AtomicInteger();
        AtomicReference<String> receivedStowContentType = new AtomicReference<>();
        AtomicReference<String> receivedStowAuth = new AtomicReference<>();
        AtomicInteger restAttempts = new AtomicInteger();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        String baseUrl = "http://127.0.0.1:" + port;

        server.createContext("/oauth2/token", ex -> {
            tokenCalls.incrementAndGet();
            byte[] resp = "{\"access_token\":\"live-oauth-token-xyz\",\"expires_in\":3600}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        });

        server.createContext("/stow/studies", ex -> {
            receivedStowContentType.set(ex.getRequestHeaders().getFirst("Content-Type"));
            receivedStowAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
            ex.getRequestBody().readAllBytes();
            byte[] resp = "{\"00081199\":{\"vr\":\"SQ\",\"Value\":[{\"00081155\":{\"vr\":\"UI\",\"Value\":[\"1.2.3\"]}}]},\"transactionId\":\"STOW-LIVE-01\"}"
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/dicom+json");
            ex.sendResponseHeaders(200, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        });

        server.createContext("/rest/upload", ex -> {
            ex.getRequestBody().readAllBytes();
            int n = restAttempts.incrementAndGet();
            if (n == 1) {
                byte[] err = "{\"error\":\"temporary overload\"}".getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(503, err.length);
                ex.getResponseBody().write(err);
            } else {
                byte[] ok = "{\"jobId\":\"POLL-JOB-999\"}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, ok.length);
                ex.getResponseBody().write(ok);
            }
            ex.close();
        });

        server.createContext("/rest/poll/POLL-JOB-999", ex -> {
            byte[] ok = """
                    {"status":"COMPLETED","resultType":"DICOM_SR","modelName":"PollVision","modelVersion":"2.0",
                     "findingsJson":{"urgency_level":"ROUTINE","impression_draft":"No acute intracranial abnormality.","findings":[]}}
                    """.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, ok.length);
            ex.getResponseBody().write(ok);
            ex.close();
        });

        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        UUID createdRuleId = null;
        try {
            Path dcmFile = Files.createTempFile("wave2-stow-", ".dcm");
            Files.write(dcmFile, buildSyntheticDicomBytes("CT", "CT HEAD ROUTINE", "PAT-W2-1", "ACC-W2-1"));

            // 1. Live STOW-RS + OAuth2 caching
            VendorConfig stowVendor = new VendorConfig();
            stowVendor.setId(UUID.randomUUID());
            stowVendor.setSiteId(DEFAULT_SITE);
            stowVendor.setVendorCode("STOW-LIVE-V1");
            stowVendor.setVendorName("Live STOW AI");
            stowVendor.setUseCaseName("STOW Test");
            stowVendor.setConnectorType("DICOMWEB_STOW");
            stowVendor.setApiBaseUrl(baseUrl + "/stow");
            stowVendor.setAuthType("OAUTH2_CLIENT_CREDENTIALS");
            stowVendor.setOauth2TokenUrl(baseUrl + "/oauth2/token");
            stowVendor.setOauth2ClientId("hub-client");
            stowVendor.setOauth2ClientSecretEnc(authFactory.encryptSecretIfPlaintext("top-secret"));

            VendorUploadReceipt r1 = stowConnector.uploadWorkingCopy(stowVendor, null, List.of(dcmFile), "IDEMP-1");
            VendorUploadReceipt r2 = stowConnector.uploadWorkingCopy(stowVendor, null, List.of(dcmFile), "IDEMP-2");

            assertThat(r1.accepted()).isTrue();
            assertThat(r1.vendorJobId()).isEqualTo("STOW-LIVE-01");
            assertThat(receivedStowContentType.get()).contains("multipart/related").contains("application/dicom");
            assertThat(receivedStowAuth.get()).isEqualTo("Bearer live-oauth-token-xyz");
            assertThat(r2.accepted()).isTrue();
            assertThat(tokenCalls.get()).isEqualTo(1); // OAuth2 token cached!

            // 2. Live REST_MULTIPART 503 -> RETRY_WAIT -> 200 VENDOR_ACCEPTED -> Result Polling -> COMPLETED
            DeidProfile profile = deidProfileRepository.findBySiteIdOrderByProfileCodeAsc(DEFAULT_SITE).getFirst();
            VendorConfig restVendor = new VendorConfig();
            restVendor.setId(UUID.randomUUID());
            restVendor.setSiteId(DEFAULT_SITE);
            restVendor.setVendorCode("REST-POLL-" + UUID.randomUUID().toString().substring(0, 4));
            restVendor.setVendorName("Live REST Poller AI");
            restVendor.setUseCaseName("CT Polling");
            restVendor.setConnectorType("REST_MULTIPART");
            restVendor.setDestinationType("DICOM_UPLOADER");
            restVendor.setApiBaseUrl(baseUrl + "/rest/upload");
            restVendor.setAuthType("API_KEY");
            restVendor.setApiKeySecret(authFactory.encryptSecretIfPlaintext("api-key-123"));
            restVendor.setModality("CT");
            restVendor.setStudyDescriptions("WAVE2 POLL TEST");
            restVendor.setDeidProfileId(profile.getId());
            restVendor.setResultPollingEnabled(true);
            restVendor.setResultPollUrl(baseUrl + "/rest/poll/{vendorJobId}");
            restVendor.setShadowMode(true);
            restVendor.setActive(true);
            restVendor = vendorConfigRepository.save(restVendor);

            RoutingRule rule = new RoutingRule();
            rule.setId(UUID.randomUUID());
            rule.setSiteId(DEFAULT_SITE);
            rule.setRuleName("Wave2 Poll Rule");
            rule.setPriorityOrder(1);
            rule.setModality("CT");
            rule.setStudyDescriptionPattern("WAVE2 POLL TEST");
            rule.setBodyPartPattern("");
            rule.setMatchOperator("CONTAINS");
            rule.setVendorId(restVendor.getId());
            rule.setMaxSliceThicknessMm(5.0);
            rule.setAllowMultiVendor(true);
            rule.setActive(true);
            routingRuleRepository.save(rule);
            createdRuleId = rule.getId();

            Attributes ds = readDicom(dcmFile);
            ds.setString(Tag.StudyDescription, VR.LO, "WAVE2 POLL TEST");
            ds.setString(Tag.StudyInstanceUID, VR.UI, UIDUtils.createUID());
            ds.setString(Tag.SeriesInstanceUID, VR.UI, UIDUtils.createUID());
            ds.setString(Tag.SOPInstanceUID, VR.UI, UIDUtils.createUID());
            var inst = orchestratorService.ingestDicomInstance(
                    DEFAULT_SITE, "MOD_CT1", "DICOMHUB_AE",
                    ds.createFileMetaInformation(UID.ExplicitVRLittleEndian), ds);

            List<VendorDeliveryJob> jobs = orchestratorService.completeValidateAndRouteStudy(DEFAULT_SITE, inst.getStudyId(), false);
            UUID restVendorId = restVendor.getId();
            VendorDeliveryJob restJob = jobs.stream().filter(j -> j.getVendorId().equals(restVendorId)).findFirst().orElseThrow();

            // Attempt 1 -> 503 -> RETRY_WAIT
            VendorDeliveryJob after503 = orchestratorService.processOutboundJob(DEFAULT_SITE, restJob.getId(), false);
            assertThat(after503.getStatus()).isEqualTo("RETRY_WAIT");

            // Attempt 2 -> 200 -> VENDOR_ACCEPTED
            after503.setNextRetryAt(OffsetDateTime.now().minusSeconds(5));
            jobRepository.save(after503);
            VendorDeliveryJob after200 = orchestratorService.processOutboundJob(DEFAULT_SITE, restJob.getId(), false);
            assertThat(after200.getStatus()).isEqualTo("VENDOR_ACCEPTED");
            assertThat(after200.getVendorJobId()).isEqualTo("POLL-JOB-999");

            // Result Poller picks up COMPLETED result from /rest/poll/POLL-JOB-999
            int polled = pollerService.pollPendingVendorJobs();
            assertThat(polled).isGreaterThanOrEqualTo(1);
            VendorDeliveryJob completed = jobRepository.findById(restJob.getId()).orElseThrow();
            assertThat(completed.getStatus()).isEqualTo("COMPLETED");

            Files.deleteIfExists(dcmFile);
        } finally {
            if (createdRuleId != null) {
                routingRuleRepository.findById(createdRuleId).ifPresent(r -> {
                    r.setActive(false);
                    routingRuleRepository.save(r);
                });
            }
            server.stop(0);
        }
    }

    @Test
    void inboundDicomWebStowQidoWadoAndLiveReportDispatchersWorkEndToEnd() throws Exception {
        String jwt = loginAsAdminAndGetJwt();

        // 1. Inbound STOW-RS (multipart/related; type="application/dicom")
        byte[] dcm = buildSyntheticDicomBytes("MR", "MRI BRAIN WAVE2", "PAT-DICOMWEB-01", "ACC-DW-01");
        Attributes parsed = readDicomBytes(dcm);
        String studyUid = parsed.getString(Tag.StudyInstanceUID);
        String seriesUid = parsed.getString(Tag.SeriesInstanceUID);
        String sopUid = parsed.getString(Tag.SOPInstanceUID);

        String boundary = "TEST-STOW-BOUNDARY";
        ByteArrayOutputStream stowBody = new ByteArrayOutputStream();
        stowBody.write(("--" + boundary + "\r\nContent-Type: application/dicom\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        stowBody.write(dcm);
        stowBody.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));

        MvcResult stowRes = mockMvc.perform(post("/api/v1/dicomweb/sites/KAUVERY-HOSP/studies")
                        .header("Authorization", "Bearer " + jwt)
                        .contentType("multipart/related; type=\"application/dicom\"; boundary=" + boundary)
                        .content(stowBody.toByteArray()))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(stowRes.getResponse().getContentAsString()).contains("00081199").contains(sopUid);

        // 2. QIDO-RS Studies & Series
        MvcResult qidoStudies = mockMvc.perform(get("/api/v1/dicomweb/sites/KAUVERY-HOSP/studies")
                        .header("Authorization", "Bearer " + jwt)
                        .param("Modality", "MR")
                        .param("PatientID", "PAT-DICOMWEB-01"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(qidoStudies.getResponse().getContentAsString()).contains(studyUid);

        MvcResult qidoSeries = mockMvc.perform(get("/api/v1/dicomweb/sites/KAUVERY-HOSP/studies/" + studyUid + "/series")
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(qidoSeries.getResponse().getContentAsString()).contains(seriesUid);

        // 3. WADO-RS Raw DICOM & Rendered PNG
        MvcResult wadoRaw = mockMvc.perform(get("/api/v1/dicomweb/sites/KAUVERY-HOSP/studies/" + studyUid
                        + "/series/" + seriesUid + "/instances/" + sopUid)
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(wadoRaw.getResponse().getContentAsByteArray().length).isGreaterThan(132);

        MvcResult wadoPng = mockMvc.perform(get("/api/v1/dicomweb/sites/KAUVERY-HOSP/studies/" + studyUid
                        + "/series/" + seriesUid + "/instances/" + sopUid + "/rendered")
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andReturn();
        byte[] pngBytes = wadoPng.getResponse().getContentAsByteArray();
        assertThat(pngBytes[0]).isEqualTo((byte) 0x89);
        assertThat(pngBytes[1]).isEqualTo((byte) 0x50);

        // 4. Live Report Dispatchers: DICOM SR TID 1500, HL7 v2 MLLP, FHIR R4 Bundle
        StudyRecord study = studyRecordRepository.findBySiteIdAndStudyInstanceUid(DEFAULT_SITE, studyUid).orElseThrow();
        AiResultRecord aiResult = new AiResultRecord();
        aiResult.setId(UUID.randomUUID());
        aiResult.setSiteId(DEFAULT_SITE);
        aiResult.setStudyId(study.getId());
        aiResult.setModelName("NeuroTriageAI");
        aiResult.setModelVersion("3.1");
        aiResult.setSeriesDescriptionLabel("AI-generated – not verified");
        aiResult.setFindingsJson("{\"urgency_level\":\"URGENT\",\"impression_draft\":\"Focal hyperintensity noted.\","
                + "\"findings\":[{\"label\":\"Right MCA\",\"severity\":\"MODERATE\",\"confidence\":0.91,\"observation\":\"Suspected infarct\"}]}");

        // 4a. DICOM SR TID 1500
        Path srFile = srBuilder.buildAndSaveTid1500Sr(study, aiResult, "PAT-DICOMWEB-01", "ACC-DW-01");
        assertThat(Files.exists(srFile)).isTrue();
        Attributes srDs = readDicom(srFile);
        assertThat(srDs.getString(Tag.SOPClassUID)).isEqualTo(UID.ComprehensiveSRStorage);
        assertThat(srDs.getString(Tag.VerificationFlag)).isEqualTo("UNVERIFIED");
        assertThat(srDs.getString(Tag.CompletionFlag)).isEqualTo("PARTIAL");
        assertThat(srDs.getString(Tag.SeriesDescription)).contains("AI-generated – not verified");
        assertThat(srDs.getNestedDataset(Tag.ContentTemplateSequence).getString(Tag.TemplateIdentifier)).isEqualTo("1500");

        // 4b. Live HL7 v2 ORU^R01 over real TCP MLLP ServerSocket
        AtomicReference<String> receivedHl7 = new AtomicReference<>();
        try (ServerSocket mllpServer = new ServerSocket(0)) {
            int mllpPort = mllpServer.getLocalPort();
            Thread mllpThread = new Thread(() -> {
                try (Socket client = mllpServer.accept()) {
                    InputStream is = client.getInputStream();
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    int prev = -1;
                    int b;
                    while ((b = is.read()) != -1) {
                        if (b == 0x0B) continue;
                        if (prev == 0x1C && b == 0x0D) break;
                        if (b != 0x1C) buf.write(b);
                        prev = b;
                    }
                    receivedHl7.set(buf.toString(StandardCharsets.UTF_8));
                    OutputStream os = client.getOutputStream();
                    String ack = "MSH|^~\\&|RIS|KAUVERY|DICOMHUB|KAUVERY|20261217120000||ACK^R01|1|P|2.5.1\rMSA|AA|1\r";
                    os.write(0x0B);
                    os.write(ack.getBytes(StandardCharsets.UTF_8));
                    os.write(0x1C);
                    os.write(0x0D);
                    os.flush();
                } catch (Exception ignored) {}
            });
            mllpThread.start();

            PacsDestination hl7Dest = new PacsDestination();
            hl7Dest.setAeTitle("RIS_HL7");
            hl7Dest.setReportIntegrationStrategy("HL7_V2_ORU");
            hl7Dest.setReportEndpointUrl("mllp://127.0.0.1:" + mllpPort);

            String hl7Status = reportDispatcher.dispatchDraft(hl7Dest, study, aiResult, "PAT-DICOMWEB-01", "ACC-DW-01");
            mllpThread.join(3000);
            assertThat(hl7Status).isEqualTo("LIVE_HL7_MLLP_ACK_AA_PRELIMINARY_STATUS_P");
            assertThat(receivedHl7.get()).contains("ORU^R01").contains("|P\r").contains("AI-generated - not verified");
        }

        // 4c. Live FHIR R4 DiagnosticReport Transaction Bundle
        AtomicReference<String> receivedFhirBody = new AtomicReference<>();
        HttpServer fhirServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int fhirPort = fhirServer.getAddress().getPort();
        fhirServer.createContext("/fhir", ex -> {
            receivedFhirBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] ok = "{\"resourceType\":\"Bundle\",\"type\":\"transaction-response\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/fhir+json");
            ex.sendResponseHeaders(200, ok.length);
            ex.getResponseBody().write(ok);
            ex.close();
        });
        fhirServer.start();
        try {
            PacsDestination fhirDest = new PacsDestination();
            fhirDest.setAeTitle("FHIR_EHR");
            fhirDest.setReportIntegrationStrategy("FHIR_DIAGNOSTIC_REPORT");
            fhirDest.setReportEndpointUrl("http://127.0.0.1:" + fhirPort + "/fhir");

            String fhirStatus = reportDispatcher.dispatchDraft(fhirDest, study, aiResult, "PAT-DICOMWEB-01", "ACC-DW-01");
            assertThat(fhirStatus).isEqualTo("LIVE_FHIR_R4_HTTP_200_PRELIMINARY");
            assertThat(receivedFhirBody.get())
                    .contains("\"resourceType\":\"DiagnosticReport\"")
                    .contains("\"status\":\"preliminary\"")
                    .contains("AI-generated – not verified");
        } finally {
            fhirServer.stop(0);
        }
    }

    private String loginAsAdminAndGetJwt() throws Exception {
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"admin\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(login.getResponse().getContentAsString());
        return json.get("token").asText();
    }

    private static byte[] buildSyntheticDicomBytes(String modality, String desc, String patId, String acc) throws Exception {
        String sopClass = "CT".equalsIgnoreCase(modality)
                ? UID.CTImageStorage
                : ("MR".equalsIgnoreCase(modality) ? UID.MRImageStorage : UID.DigitalXRayImageStorageForPresentation);
        Attributes ds = new Attributes();
        ds.setString(Tag.SOPClassUID, VR.UI, sopClass);
        ds.setString(Tag.SOPInstanceUID, VR.UI, UIDUtils.createUID());
        ds.setString(Tag.StudyInstanceUID, VR.UI, UIDUtils.createUID());
        ds.setString(Tag.SeriesInstanceUID, VR.UI, UIDUtils.createUID());
        ds.setString(Tag.Modality, VR.CS, modality);
        ds.setString(Tag.StudyDescription, VR.LO, desc);
        ds.setString(Tag.PatientID, VR.LO, patId);
        ds.setString(Tag.PatientName, VR.PN, "WAVE2^TEST^PATIENT");
        ds.setString(Tag.AccessionNumber, VR.SH, acc);
        ds.setInt(Tag.Rows, VR.US, 32);
        ds.setInt(Tag.Columns, VR.US, 32);
        ds.setInt(Tag.SamplesPerPixel, VR.US, 1);
        ds.setString(Tag.PhotometricInterpretation, VR.CS, "MONOCHROME2");
        ds.setInt(Tag.BitsAllocated, VR.US, 8);
        ds.setInt(Tag.BitsStored, VR.US, 8);
        ds.setInt(Tag.HighBit, VR.US, 7);
        ds.setInt(Tag.PixelRepresentation, VR.US, 0);
        ds.setBytes(Tag.PixelData, VR.OB, new byte[32 * 32]);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DicomOutputStream dos = new DicomOutputStream(baos, UID.ExplicitVRLittleEndian)) {
            dos.writeDataset(ds.createFileMetaInformation(UID.ExplicitVRLittleEndian), ds);
        }
        return baos.toByteArray();
    }

    private static Attributes readDicom(Path path) throws Exception {
        try (DicomInputStream dis = new DicomInputStream(path.toFile())) {
            return dis.readDataset();
        }
    }

    private static Attributes readDicomBytes(byte[] bytes) throws Exception {
        try (DicomInputStream dis = new DicomInputStream(new java.io.ByteArrayInputStream(bytes))) {
            return dis.readDataset();
        }
    }
}
