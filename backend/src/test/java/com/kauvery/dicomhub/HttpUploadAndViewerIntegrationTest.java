package com.kauvery.dicomhub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.config.HubProperties;
import com.kauvery.dicomhub.domain.entity.HubUser;
import com.kauvery.dicomhub.domain.repository.HubUserRepository;
import com.kauvery.dicomhub.security.auth.JwtTokenService;
import com.kauvery.dicomhub.worker.RetentionCleanupWorkerService;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
class HttpUploadAndViewerIntegrationTest {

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
    private RetentionCleanupWorkerService cleanupWorkerService;

    private byte[] buildSyntheticDicomWithPixels(
            String studyUid, String seriesUid, String sopUid,
            int instanceNum, String patientName, String patientId,
            String modality, String studyDesc, String photometric) throws Exception {
        int rows = 64;
        int cols = 64;
        byte[] pixels16 = new byte[rows * cols * 2];
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < cols; x++) {
                int val = ((x + y + instanceNum * 10) * 16) & 0x0FFF;
                int idx = (y * cols + x) * 2;
                pixels16[idx] = (byte) (val & 0xFF);
                pixels16[idx + 1] = (byte) ((val >> 8) & 0xFF);
            }
        }

        Attributes ds = new Attributes();
        ds.setString(Tag.PatientName, VR.PN, patientName);
        ds.setString(Tag.PatientID, VR.LO, patientId);
        ds.setString(Tag.AccessionNumber, VR.SH, "ACC-UP-" + instanceNum);
        ds.setString(Tag.Modality, VR.CS, modality);
        ds.setString(Tag.StudyDescription, VR.LO, studyDesc);
        ds.setString(Tag.BodyPartExamined, VR.CS, "CHEST");
        ds.setString(Tag.SeriesDescription, VR.LO, "PA VIEW SERIES");
        ds.setInt(Tag.SeriesNumber, VR.IS, 1);
        ds.setInt(Tag.InstanceNumber, VR.IS, instanceNum);
        ds.setDouble(Tag.SliceLocation, VR.DS, instanceNum * 2.5);
        ds.setDouble(Tag.SliceThickness, VR.DS, 1.5);
        ds.setString(Tag.StudyInstanceUID, VR.UI, studyUid);
        ds.setString(Tag.SeriesInstanceUID, VR.UI, seriesUid);
        ds.setString(Tag.SOPInstanceUID, VR.UI, sopUid);
        ds.setString(Tag.SOPClassUID, VR.UI, UID.DigitalXRayImageStorageForPresentation);
        ds.setInt(Tag.SamplesPerPixel, VR.US, 1);
        ds.setString(Tag.PhotometricInterpretation, VR.CS, photometric);
        ds.setInt(Tag.Rows, VR.US, rows);
        ds.setInt(Tag.Columns, VR.US, cols);
        ds.setInt(Tag.BitsAllocated, VR.US, 16);
        ds.setInt(Tag.BitsStored, VR.US, 12);
        ds.setInt(Tag.HighBit, VR.US, 11);
        ds.setInt(Tag.PixelRepresentation, VR.US, 0);
        ds.setDouble(Tag.WindowCenter, VR.DS, 1024.0);
        ds.setDouble(Tag.WindowWidth, VR.DS, 2048.0);
        ds.setBytes(Tag.PixelData, VR.OW, pixels16);

        Attributes fmi = ds.createFileMetaInformation(UID.ExplicitVRLittleEndian);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DicomOutputStream dos = new DicomOutputStream(baos, UID.ExplicitVRLittleEndian)) {
            dos.writeDataset(fmi, ds);
        }
        return baos.toByteArray();
    }

    @Test
    void shouldUploadDicomAndZipBlockZipSlipAndRenderWindowedViewerSlicesWithoutPhi() throws Exception {
        UUID siteId = hubProperties.defaultSiteId();
        HubUser admin = hubUserRepository.findFirstBySiteIdAndUsernameIgnoreCase(siteId, "admin").orElseThrow();
        String jwt = jwtTokenService.generateToken(admin);

        String studyUid = UIDUtils.createUID();
        String seriesUid = UIDUtils.createUID();
        String sop1 = UIDUtils.createUID();
        String sop2 = UIDUtils.createUID();
        String secretPatientName = "CONFIDENTIAL^VIEWER^TEST";
        String secretPatientId = "KH-VIEW-998877";

        byte[] dcm1 = buildSyntheticDicomWithPixels(
                studyUid, seriesUid, sop1, 1, secretPatientName, secretPatientId, "DX", "X-RAY CHEST PA", "MONOCHROME2");
        byte[] dcm2 = buildSyntheticDicomWithPixels(
                studyUid, seriesUid, sop2, 2, secretPatientName, secretPatientId, "DX", "X-RAY CHEST PA", "MONOCHROME1");

        // Build valid ZIP archive containing both slices
        ByteArrayOutputStream zipOut = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(zipOut)) {
            zos.putNextEntry(new ZipEntry("series1/slice1.dcm"));
            zos.write(dcm1);
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("series1/slice2.dcm"));
            zos.write(dcm2);
            zos.closeEntry();
        }

        UUID uploadedStudyId = null;
        try {
            // 1. Upload ZIP archive via POST /api/v1/studies/upload
            MockMultipartFile zipPart = new MockMultipartFile(
                    "files", "chest-study.zip", "application/zip", zipOut.toByteArray());
            MvcResult upRes = mockMvc.perform(multipart("/api/v1/studies/upload")
                            .file(zipPart)
                            .param("siteId", siteId.toString())
                            .param("sourceType", "MODALITY")
                            .param("autoRoute", "true")
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isOk())
                    .andReturn();

            JsonNode upJson = objectMapper.readTree(upRes.getResponse().getContentAsString());
            assertThat(upJson.get("storedInstances").asInt()).isEqualTo(2);
            assertThat(upJson.get("duplicateInstances").asInt()).isZero();
            assertThat(upJson.get("failedFilesCount").asInt()).isZero();
            assertThat(upJson.get("studyIds").size()).isEqualTo(1);
            uploadedStudyId = UUID.fromString(upJson.get("studyIds").get(0).asText());

            // 2. Re-uploading same .dcm file deduplicates cleanly
            MockMultipartFile dupPart = new MockMultipartFile("files", "slice1.dcm", "application/dicom", dcm1);
            MvcResult dupRes = mockMvc.perform(multipart("/api/v1/studies/upload")
                            .file(dupPart)
                            .param("siteId", siteId.toString())
                            .param("autoRoute", "false")
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode dupJson = objectMapper.readTree(dupRes.getResponse().getContentAsString());
            assertThat(dupJson.get("storedInstances").asInt()).isZero();
            assertThat(dupJson.get("duplicateInstances").asInt()).isEqualTo(1);

            // 3. Zip-slip malicious archive MUST be rejected with 400 Bad Request
            ByteArrayOutputStream evilZip = new ByteArrayOutputStream();
            try (ZipOutputStream zos = new ZipOutputStream(evilZip)) {
                zos.putNextEntry(new ZipEntry("../../etc/passwd.dcm"));
                zos.write(dcm1);
                zos.closeEntry();
            }
            MockMultipartFile evilPart = new MockMultipartFile("files", "evil.zip", "application/zip", evilZip.toByteArray());
            mockMvc.perform(multipart("/api/v1/studies/upload")
                            .file(evilPart)
                            .param("siteId", siteId.toString())
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isBadRequest());

            // 4. Viewer Manifest returns sorted 2 slices + presets + AI overlays
            MvcResult manifestRes = mockMvc.perform(get("/api/v1/viewer/studies/" + uploadedStudyId + "/manifest")
                            .param("siteId", siteId.toString())
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isOk())
                    .andReturn();

            JsonNode manifest = objectMapper.readTree(manifestRes.getResponse().getContentAsString());
            assertThat(manifest.get("totalInstances").asInt()).isEqualTo(2);
            assertThat(manifest.get("series").size()).isEqualTo(1);
            JsonNode instances = manifest.get("series").get(0).get("instances");
            assertThat(instances.size()).isEqualTo(2);
            assertThat(instances.get(0).get("instanceNumber").asInt()).isEqualTo(1);
            assertThat(instances.get(1).get("instanceNumber").asInt()).isEqualTo(2);
            assertThat(manifest.get("presets").size()).isGreaterThanOrEqualTo(5);

            String inst1Id = instances.get(0).get("instanceId").asText();
            String inst2Id = instances.get(1).get("instanceId").asText();

            // 5. Render slices across DEFAULT, LUNG, BRAIN, custom WL/WW, and MONOCHROME1 invert
            for (String preset : new String[]{"DEFAULT", "LUNG", "BRAIN", "CHEST_XRAY"}) {
                MvcResult pngRes = mockMvc.perform(get("/api/v1/viewer/instances/" + inst1Id + "/render")
                                .param("siteId", siteId.toString())
                                .param("preset", preset)
                                .header("Authorization", "Bearer " + jwt))
                        .andExpect(status().isOk())
                        .andReturn();
                byte[] pngBytes = pngRes.getResponse().getContentAsByteArray();
                assertThat(pngBytes.length).isGreaterThan(100);
                // Verify PNG magic signature: 89 50 4E 47
                assertThat(pngBytes[0]).isEqualTo((byte) 0x89);
                assertThat(pngBytes[1]).isEqualTo((byte) 0x50);
                assertThat(pngBytes[2]).isEqualTo((byte) 0x4E);
                assertThat(pngBytes[3]).isEqualTo((byte) 0x47);
                // Zero PHI leaked inside PNG payload
                String rawStr = new String(pngBytes, StandardCharsets.ISO_8859_1);
                assertThat(rawStr).doesNotContain(secretPatientName).doesNotContain(secretPatientId);
            }

            // Custom WL/WW + invert on MONOCHROME1 slice
            MvcResult customRes = mockMvc.perform(get("/api/v1/viewer/instances/" + inst2Id + "/render")
                            .param("siteId", siteId.toString())
                            .param("wc", "500")
                            .param("ww", "1200")
                            .param("invert", "true")
                            .header("Authorization", "Bearer " + jwt))
                    .andExpect(status().isOk())
                    .andReturn();
            assertThat(customRes.getResponse().getContentAsByteArray()[0]).isEqualTo((byte) 0x89);
        } finally {
            if (uploadedStudyId != null) {
                cleanupWorkerService.deleteSingleStudyAndLogs(siteId, uploadedStudyId, "TEST_CLEANUP");
            }
        }
    }
}
