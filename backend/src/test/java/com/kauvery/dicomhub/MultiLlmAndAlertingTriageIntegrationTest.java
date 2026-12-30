package com.kauvery.dicomhub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.alerts.SlaAndStatTriageService;
import com.kauvery.dicomhub.dicom.DicomWorkflowOrchestratorService;
import com.kauvery.dicomhub.domain.entity.AiResultRecord;
import com.kauvery.dicomhub.domain.entity.AlertDeliveryLog;
import com.kauvery.dicomhub.domain.entity.AlertNotificationChannel;
import com.kauvery.dicomhub.domain.entity.DeidProfile;
import com.kauvery.dicomhub.domain.entity.LlmApprovedModel;
import com.kauvery.dicomhub.domain.entity.StudyRecord;
import com.kauvery.dicomhub.domain.entity.VendorConfig;
import com.kauvery.dicomhub.domain.entity.VendorDeliveryJob;
import com.kauvery.dicomhub.domain.repository.AlertDeliveryLogRepository;
import com.kauvery.dicomhub.domain.repository.AlertNotificationChannelRepository;
import com.kauvery.dicomhub.domain.repository.DeidProfileRepository;
import com.kauvery.dicomhub.domain.repository.StudyRecordRepository;
import com.kauvery.dicomhub.domain.repository.VendorConfigRepository;
import com.kauvery.dicomhub.domain.repository.VendorDeliveryJobRepository;
import com.kauvery.dicomhub.llm.LlmPromptGatewayService;
import com.kauvery.dicomhub.llm.RealSliceWindowConverter;
import com.kauvery.dicomhub.llm.spi.LlmConnectorSpi.LlmInferenceResponse;
import com.kauvery.dicomhub.llm.spi.SliceWindowConverter.WindowedSliceSet;
import com.kauvery.dicomhub.vendor.VendorHttpAuthFactory;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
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
class MultiLlmAndAlertingTriageIntegrationTest {

    private static final UUID DEFAULT_SITE = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private LlmPromptGatewayService llmGatewayService;
    @Autowired private RealSliceWindowConverter sliceWindowConverter;
    @Autowired private VendorHttpAuthFactory authFactory;
    @Autowired private SlaAndStatTriageService statTriageService;
    @Autowired private DicomWorkflowOrchestratorService orchestratorService;
    @Autowired private StudyRecordRepository studyRecordRepository;
    @Autowired private VendorConfigRepository vendorConfigRepository;
    @Autowired private DeidProfileRepository deidProfileRepository;
    @Autowired private VendorDeliveryJobRepository jobRepository;
    @Autowired private AlertNotificationChannelRepository channelRepository;
    @Autowired private AlertDeliveryLogRepository deliveryLogRepository;

    @Test
    void multiProviderVisionLlmAdaptersEnforceFr38ApprovalAc9ZeroPhiAndRealPngWindowing() throws Exception {
        AtomicReference<String> openAiReqBody = new AtomicReference<>();
        AtomicReference<String> geminiReqBody = new AtomicReference<>();
        AtomicReference<String> geminiApiKeyHdr = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        String baseUrl = "http://127.0.0.1:" + port;

        server.createContext("/openai/chat", ex -> {
            openAiReqBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String respJson = """
                    {"choices":[{"message":{"content":"{\\"findings\\":[{\\"label\\":\\"Pulmonary Nodule\\",\\"severity\\":\\"MODERATE\\",\\"confidence\\":0.87}],\\"urgency_level\\":\\"URGENT\\",\\"impression_draft\\":\\"8 mm RUL nodule candidate.\\"}"}}]}
                    """;
            byte[] b = respJson.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });

        server.createContext("/gemini/generate", ex -> {
            geminiApiKeyHdr.set(ex.getRequestHeaders().getFirst("x-goog-api-key"));
            geminiReqBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String respJson = """
                    {"candidates":[{"content":{"parts":[{"text":"{\\"findings\\":[{\\"label\\":\\"Subdural Hematoma\\",\\"severity\\":\\"CRITICAL\\",\\"confidence\\":0.94}],\\"urgency_level\\":\\"STAT\\",\\"impression_draft\\":\\"Acute right subdural hemorrhage.\\"}"}]}}]}
                    """;
            byte[] b = respJson.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });

        server.setExecutor(Executors.newCachedThreadPool());
        server.start();

        Path tempDir = Files.createTempDirectory("wave2-llm-slices-");
        try {
            // Create 5 de-identified synthetic DICOM slices and verify evenly spaced PNG rendering (maxSlices=3)
            List<Path> dicoms = List.of(
                    writeDicom(tempDir.resolve("s1.dcm")),
                    writeDicom(tempDir.resolve("s2.dcm")),
                    writeDicom(tempDir.resolve("s3.dcm")),
                    writeDicom(tempDir.resolve("s4.dcm")),
                    writeDicom(tempDir.resolve("s5.dcm")));

            WindowedSliceSet sliceSet = sliceWindowConverter.convertKeySlices(dicoms, "BRAIN", 3);
            assertThat(sliceSet.selectedSliceCount()).isEqualTo(3);
            byte[] firstPng = Files.readAllBytes(sliceSet.exportedImagePaths().getFirst());
            assertThat(firstPng[0]).isEqualTo((byte) 0x89);
            assertThat(firstPng[1]).isEqualTo((byte) 0x50);

            // 1. Unapproved model blocked (FR-38)
            LlmApprovedModel unapproved = new LlmApprovedModel();
            unapproved.setSiteId(DEFAULT_SITE);
            unapproved.setModelIdentifier("unapproved-llm");
            unapproved.setPinnedVersion("0.1");
            unapproved.setApprovedByRadiology(false);
            unapproved.setApprovedByLegal(false);
            unapproved.setActive(true);
            LlmInferenceResponse blockedFr38 = llmGatewayService.invokeMultimodalDraftAssist(
                    unapproved, null, "Analyze brain CT", sliceSet.exportedImagePaths(), List.of());
            assertThat(blockedFr38.valid()).isFalse();
            assertThat(blockedFr38.validationError()).contains("FR-38");

            // 2. Approved OpenAI-compatible Vision Adapter
            LlmApprovedModel openAiModel = new LlmApprovedModel();
            openAiModel.setSiteId(DEFAULT_SITE);
            openAiModel.setProviderName("Azure OpenAI India");
            openAiModel.setProviderType("OPENAI_COMPATIBLE");
            openAiModel.setModelIdentifier("gpt-4o-radiology");
            openAiModel.setPinnedVersion("2026-01");
            openAiModel.setApiEndpointUrl(baseUrl + "/openai/chat");
            openAiModel.setApiKeyEnc(authFactory.encryptSecretIfPlaintext("openai-secret"));
            openAiModel.setMaxSlicesPerRequest(3);
            openAiModel.setApprovedByRadiology(true);
            openAiModel.setApprovedByLegal(true);
            openAiModel.setActive(true);

            // AC-9 PHI prompt rejection before network call
            LlmInferenceResponse blockedPhi = llmGatewayService.invokeMultimodalDraftAssist(
                    openAiModel, null, "Analyze scan for KH-PAT-998877", sliceSet.exportedImagePaths(), List.of("KH-PAT-998877"));
            assertThat(blockedPhi.valid()).isFalse();
            assertThat(blockedPhi.validationError()).contains("AC-9");

            // Valid sanitized OpenAI-compatible call
            LlmInferenceResponse openAiResp = llmGatewayService.invokeMultimodalDraftAssist(
                    openAiModel, null, "Evaluate de-identified CT thorax slices.", sliceSet.exportedImagePaths(), List.of("KH-PAT-998877"));
            assertThat(openAiResp.valid()).isTrue();
            assertThat(openAiResp.rawJsonReply()).contains("Pulmonary Nodule");
            assertThat(openAiReqBody.get()).contains("data:image/png;base64,");

            // 3. Approved Google Gemini Vision Adapter
            LlmApprovedModel geminiModel = new LlmApprovedModel();
            geminiModel.setSiteId(DEFAULT_SITE);
            geminiModel.setProviderName("Google Gemini Vision");
            geminiModel.setProviderType("GEMINI_VISION");
            geminiModel.setModelIdentifier("gemini-2.5-flash");
            geminiModel.setPinnedVersion("2026-06");
            geminiModel.setApiEndpointUrl(baseUrl + "/gemini/generate");
            geminiModel.setApiKeyEnc(authFactory.encryptSecretIfPlaintext("gemini-key-abc"));
            geminiModel.setMaxSlicesPerRequest(2);
            geminiModel.setApprovedByRadiology(true);
            geminiModel.setApprovedByLegal(true);
            geminiModel.setActive(true);

            LlmInferenceResponse geminiResp = llmGatewayService.invokeMultimodalDraftAssist(
                    geminiModel, null, "Evaluate de-identified CT brain slices.", sliceSet.exportedImagePaths(), List.of());
            assertThat(geminiResp.valid()).isTrue();
            assertThat(geminiResp.rawJsonReply()).contains("Subdural Hematoma");
            assertThat(geminiApiKeyHdr.get()).isEqualTo("gemini-key-abc");
            assertThat(geminiReqBody.get()).contains("inlineData").contains("application/json");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void statCriticalFindingDispatchesWebhookSlackTeamsSmtpAndSupportsAuditedAcknowledge() throws Exception {
        String jwt = loginAsAdminAndGetJwt();

        AtomicReference<String> webhookSig = new AtomicReference<>();
        AtomicReference<String> slackBody = new AtomicReference<>();
        AtomicReference<String> teamsBody = new AtomicReference<>();
        AtomicBoolean smtpDelivered = new AtomicBoolean(false);

        HttpServer alertServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int alertPort = alertServer.getAddress().getPort();
        String alertBase = "http://127.0.0.1:" + alertPort;

        alertServer.createContext("/webhook", ex -> {
            webhookSig.set(ex.getRequestHeaders().getFirst("X-DicomHub-Signature-256"));
            ex.getRequestBody().readAllBytes();
            ex.sendResponseHeaders(200, 2);
            ex.getResponseBody().write("OK".getBytes(StandardCharsets.UTF_8));
            ex.close();
        });
        alertServer.createContext("/slack", ex -> {
            slackBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(200, 2);
            ex.getResponseBody().write("ok".getBytes(StandardCharsets.UTF_8));
            ex.close();
        });
        alertServer.createContext("/teams", ex -> {
            teamsBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(200, 1);
            ex.getResponseBody().write("1".getBytes(StandardCharsets.UTF_8));
            ex.close();
        });
        alertServer.setExecutor(Executors.newCachedThreadPool());
        alertServer.start();

        ServerSocket smtpServer = new ServerSocket(0);
        int smtpPort = smtpServer.getLocalPort();
        Thread smtpThread = new Thread(() -> {
            try (Socket s = smtpServer.accept()) {
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                BufferedWriter out = new BufferedWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8));
                out.write("220 localhost ESMTP Mock\r\n");
                out.flush();
                String line;
                boolean inData = false;
                while ((line = in.readLine()) != null) {
                    if (inData) {
                        if (".".equals(line)) {
                            inData = false;
                            smtpDelivered.set(true);
                            out.write("250 OK Queued\r\n");
                            out.flush();
                        }
                        continue;
                    }
                    if (line.startsWith("EHLO")) { out.write("250-localhost\r\n250 OK\r\n"); out.flush(); }
                    else if (line.startsWith("MAIL FROM") || line.startsWith("RCPT TO")) { out.write("250 OK\r\n"); out.flush(); }
                    else if (line.startsWith("DATA")) { inData = true; out.write("354 End data with .\r\n"); out.flush(); }
                    else if (line.startsWith("QUIT")) { out.write("221 Bye\r\n"); out.flush(); break; }
                }
            } catch (Exception ignored) {}
        });
        smtpThread.start();

        try {
            // Register all 4 channels via API/Repo
            AlertNotificationChannel chWebhook = saveChannel("STAT Webhook", "WEBHOOK", alertBase + "/webhook", "wh-secret-1", null, null, null);
            AlertNotificationChannel chSlack = saveChannel("STAT Slack", "SLACK", alertBase + "/slack", null, null, null, null);
            AlertNotificationChannel chTeams = saveChannel("STAT Teams", "TEAMS", alertBase + "/teams", null, null, null, null);
            AlertNotificationChannel chSmtp = saveChannel("STAT Email", "EMAIL_SMTP", null, null, "127.0.0.1", smtpPort, "oncall@kauveryhospital.com");

            // Create a study & evaluate a STAT tension pneumothorax AI result
            Path tempDcm = Files.createTempFile("wave2-stat-", ".dcm");
            writeDicom(tempDcm);
            Attributes ds;
            try (var dis = new org.dcm4che3.io.DicomInputStream(tempDcm.toFile())) {
                ds = dis.readDataset();
            }
            var inst = orchestratorService.ingestDicomInstance(
                    DEFAULT_SITE, "ER_XRAY_01", "DICOMHUB_AE",
                    ds.createFileMetaInformation(UID.ExplicitVRLittleEndian), ds);
            StudyRecord study = studyRecordRepository.findById(inst.getStudyId()).orElseThrow();
            VendorConfig vendor = vendorConfigRepository.findBySiteIdOrderByVendorCodeAsc(DEFAULT_SITE).getFirst();
            DeidProfile profile = deidProfileRepository.findBySiteIdOrderByProfileCodeAsc(DEFAULT_SITE).getFirst();
            VendorDeliveryJob statJob = new VendorDeliveryJob();
            statJob.setId(UUID.randomUUID());
            statJob.setSiteId(DEFAULT_SITE);
            statJob.setStudyId(study.getId());
            statJob.setVendorId(vendor.getId());
            statJob.setDeidProfileId(profile.getId());
            statJob.setStatus("COMPLETED");
            statJob = jobRepository.save(statJob);

            AiResultRecord statRes = new AiResultRecord();
            statRes.setId(UUID.randomUUID());
            statRes.setSiteId(DEFAULT_SITE);
            statRes.setJobId(statJob.getId());
            statRes.setStudyId(study.getId());
            statRes.setVendorId(vendor.getId());
            statRes.setResultType("DICOM_SR");
            statRes.setModelName("ChestTriageSTAT");
            statRes.setModelVersion("4.0");
            statRes.setSeriesDescriptionLabel("AI-generated – not verified");
            statRes.setStoragePath(tempDcm.toAbsolutePath().toString());
            statRes.setFindingsJson("{\"urgency_level\":\"STAT\",\"impression_draft\":\"Large right tension pneumothorax with mediastinal shift.\","
                    + "\"findings\":[{\"label\":\"Pneumothorax\",\"severity\":\"CRITICAL\",\"confidence\":0.98,\"observation\":\"Right pleural air\"}]}");

            AiResultRecord escalated = statTriageService.evaluateAndEscalateResult(DEFAULT_SITE, study, null, statRes);
            smtpThread.join(3000);

            assertThat(escalated.getUrgencyLevel()).isEqualTo("STAT");
            assertThat(escalated.getSlaDeadlineAt()).isNotNull();
            assertThat(webhookSig.get()).startsWith("sha256=");
            assertThat(slackBody.get()).contains("blocks").contains("tension pneumothorax");
            assertThat(teamsBody.get()).contains("MessageCard").contains("STAT");
            assertThat(smtpDelivered.get()).isTrue();

            List<AlertDeliveryLog> logs = deliveryLogRepository.findTop100BySiteIdOrderBySentAtDesc(DEFAULT_SITE);
            assertThat(logs.stream().filter(l -> "DELIVERED".equals(l.getOutcome())).count()).isGreaterThanOrEqualTo(4);

            // Verify GET /api/v1/triage/stat-queue shows the unacknowledged STAT finding
            MvcResult queueRes = mockMvc.perform(get("/api/v1/triage/stat-queue")
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isOk())
                    .andReturn();
            assertThat(queueRes.getResponse().getContentAsString())
                    .contains(escalated.getId().toString())
                    .contains("STAT");

            // Acknowledge via POST /api/v1/results/{id}/acknowledge-stat
            MvcResult ackRes = mockMvc.perform(post("/api/v1/results/" + escalated.getId() + "/acknowledge-stat")
                            .header("Authorization", "Bearer " + jwt)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"note\":\"ER physician notified immediately\"}"))
                    .andExpect(status().isOk())
                    .andReturn();
            assertThat(ackRes.getResponse().getContentAsString()).contains("\"statAcknowledgedBy\":\"admin\"");

            // Verify no longer in active unacknowledged queue
            MvcResult queueAfter = mockMvc.perform(get("/api/v1/triage/stat-queue")
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isOk())
                    .andReturn();
            assertThat(queueAfter.getResponse().getContentAsString()).doesNotContain(escalated.getId().toString());

            // Clean up test channels so other tests aren't affected
            channelRepository.deleteAll(List.of(chWebhook, chSlack, chTeams, chSmtp));
            Files.deleteIfExists(tempDcm);
        } finally {
            alertServer.stop(0);
            smtpServer.close();
        }
    }

    private AlertNotificationChannel saveChannel(
            String name, String type, String url, String secret, String smtpHost, Integer smtpPort, String rcpts) {
        AlertNotificationChannel ch = new AlertNotificationChannel();
        ch.setId(UUID.randomUUID());
        ch.setSiteId(DEFAULT_SITE);
        ch.setChannelName(name);
        ch.setChannelType(type);
        ch.setTargetEndpoint(url);
        if (secret != null) ch.setAuthSecretEnc(authFactory.encryptSecretIfPlaintext(secret));
        ch.setSmtpHost(smtpHost);
        ch.setSmtpPort(smtpPort);
        ch.setSmtpFrom("dicomhub@kauveryhospital.local");
        ch.setRecipients(rcpts);
        ch.setTriggerEvents("STAT_FINDING_DETECTED,JOB_FAILED");
        ch.setActive(true);
        return channelRepository.save(ch);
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

    private static Path writeDicom(Path path) throws Exception {
        Attributes ds = new Attributes();
        ds.setString(Tag.SOPClassUID, VR.UI, UID.DigitalXRayImageStorageForPresentation);
        ds.setString(Tag.SOPInstanceUID, VR.UI, UIDUtils.createUID());
        ds.setString(Tag.StudyInstanceUID, VR.UI, UIDUtils.createUID());
        ds.setString(Tag.SeriesInstanceUID, VR.UI, UIDUtils.createUID());
        ds.setString(Tag.Modality, VR.CS, "DX");
        ds.setString(Tag.StudyDescription, VR.LO, "CHEST X-RAY ER STAT");
        ds.setString(Tag.PatientID, VR.LO, "KH-STAT-001");
        ds.setString(Tag.PatientName, VR.PN, "EMERGENCY^STAT^CASE");
        ds.setInt(Tag.Rows, VR.US, 32);
        ds.setInt(Tag.Columns, VR.US, 32);
        ds.setInt(Tag.SamplesPerPixel, VR.US, 1);
        ds.setString(Tag.PhotometricInterpretation, VR.CS, "MONOCHROME2");
        ds.setInt(Tag.BitsAllocated, VR.US, 8);
        ds.setInt(Tag.BitsStored, VR.US, 8);
        ds.setInt(Tag.HighBit, VR.US, 7);
        ds.setInt(Tag.PixelRepresentation, VR.US, 0);
        ds.setBytes(Tag.PixelData, VR.OB, new byte[32 * 32]);
        try (DicomOutputStream dos = new DicomOutputStream(path.toFile())) {
            dos.writeDataset(ds.createFileMetaInformation(UID.ExplicitVRLittleEndian), ds);
        }
        return path;
    }
}
