package com.kauvery.dicomhub.vendor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.domain.entity.VendorConfig;
import com.kauvery.dicomhub.domain.entity.VendorDeliveryJob;
import com.kauvery.dicomhub.vendor.spi.VendorConnector;
import com.kauvery.dicomhub.vendor.spi.VendorUploadReceipt;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Feature #6: Live DICOMweb STOW-RS (PS3.18 multipart/related; type="application/dicom")
 * vendor connector with OAuth2 Client Credentials, mTLS, transient/permanent HTTP error
 * classification, and safe offline fallback strictly for seeded placeholder hosts.
 */
@Component
public class DicomWebStowVendorConnector implements VendorConnector {

    private final VendorHttpAuthFactory authFactory;
    private final ObjectMapper objectMapper;

    public DicomWebStowVendorConnector(
            VendorHttpAuthFactory authFactory,
            ObjectMapper objectMapper) {
        this.authFactory = authFactory;
        this.objectMapper = objectMapper;
    }

    @Override
    public String connectorType() {
        return "DICOMWEB_STOW";
    }

    @Override
    public VendorUploadReceipt uploadWorkingCopy(
            VendorConfig vendor,
            VendorDeliveryJob job,
            List<Path> deidentifiedDicomFiles,
            String idempotencyKey) {
        if (deidentifiedDicomFiles == null || deidentifiedDicomFiles.isEmpty()) {
            return new VendorUploadReceipt(false, null, 0, "No de-identified DICOM instances for STOW-RS transaction");
        }

        String baseUrl = vendor.getApiBaseUrl();
        if (authFactory.isSimulatedPlaceholderUrl(baseUrl)) {
            String stowTransactionId = vendor.getVendorCode() + "-STOW-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            return new VendorUploadReceipt(
                    true,
                    stowTransactionId,
                    deidentifiedDicomFiles.size(),
                    "DICOMweb STOW-RS 200 OK (simulated placeholder): all " + deidentifiedDicomFiles.size()
                            + " instances stored at " + baseUrl + " (idempotencyKey=" + idempotencyKey + ")");
        }

        String targetUrl = normalizeStowUrl(baseUrl);
        String boundary = "DICOMHUB-STOW-" + UUID.randomUUID().toString().replace("-", "");

        try {
            byte[] body = buildMultipartRelatedDicomBody(deidentifiedDicomFiles, boundary);
            HttpClient client = authFactory.buildHttpClient(vendor);

            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(targetUrl))
                    .timeout(Duration.ofSeconds(60))
                    .header("Content-Type", "multipart/related; type=\"application/dicom\"; boundary=" + boundary)
                    .header("Accept", "application/dicom+json, application/json")
                    .header("Idempotency-Key", idempotencyKey != null ? idempotencyKey : UUID.randomUUID().toString())
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));

            authFactory.applyAuthHeaders(reqBuilder, vendor, client);

            HttpResponse<String> response = client.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            String respBody = response.body() != null ? response.body() : "";

            if (status == 200 || status == 202) {
                int confirmed = deidentifiedDicomFiles.size();
                int failed = 0;
                String vendorJobId = vendor.getVendorCode() + "-STOW-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

                if (!respBody.isBlank() && respBody.trim().startsWith("{")) {
                    try {
                        JsonNode root = objectMapper.readTree(respBody);
                        if (root.has("00081199") && root.get("00081199").has("Value") && root.get("00081199").get("Value").isArray()) {
                            confirmed = root.get("00081199").get("Value").size();
                        }
                        if (root.has("00081198") && root.get("00081198").has("Value") && root.get("00081198").get("Value").isArray()) {
                            failed = root.get("00081198").get("Value").size();
                        }
                        if (root.has("jobId") && !root.get("jobId").asText("").isBlank()) {
                            vendorJobId = root.get("jobId").asText();
                        } else if (root.has("transactionId") && !root.get("transactionId").asText("").isBlank()) {
                            vendorJobId = root.get("transactionId").asText();
                        }
                    } catch (Exception ignored) {
                    }
                }

                boolean allOk = confirmed > 0 && failed == 0;
                return new VendorUploadReceipt(
                        allOk || (status == 202 && confirmed > 0),
                        vendorJobId,
                        confirmed,
                        "LIVE STOW-RS HTTP " + status + ": " + confirmed + " stored, " + failed + " failed at " + targetUrl);
            }

            if (status == 429 || status >= 500) {
                return new VendorUploadReceipt(
                        false,
                        null,
                        0,
                        "TRANSIENT_HTTP_" + status + " from STOW-RS " + targetUrl + ": " + truncate(respBody, 240));
            }
            return new VendorUploadReceipt(
                    false,
                    null,
                    0,
                    "PERMANENT_HTTP_" + status + " from STOW-RS " + targetUrl + ": " + truncate(respBody, 240));
        } catch (Exception ex) {
            return new VendorUploadReceipt(
                    false,
                    null,
                    0,
                    "TRANSIENT_IO_ERROR calling STOW-RS " + targetUrl + ": " + ex.getMessage());
        }
    }

    @Override
    public boolean testConnection(VendorConfig vendor) {
        if (vendor == null) {
            return false;
        }
        String url = vendor.getApiBaseUrl();
        if (authFactory.isSimulatedPlaceholderUrl(url)) {
            boolean hasDicomEndpoint = vendor.getDestinationAeTitle() != null && !vendor.getDestinationAeTitle().isBlank()
                    && vendor.getDestinationHost() != null && !vendor.getDestinationHost().isBlank()
                    && vendor.getDestinationPort() != null && vendor.getDestinationPort() > 0;
            boolean hasUrl = url != null && (url.startsWith("http") || url.startsWith("dicom://"));
            return hasDicomEndpoint || hasUrl;
        }
        try {
            HttpClient client = authFactory.buildHttpClient(vendor);
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(url.trim()))
                    .timeout(Duration.ofSeconds(10))
                    .method("GET", HttpRequest.BodyPublishers.noBody());
            authFactory.applyAuthHeaders(reqBuilder, vendor, client);
            HttpResponse<Void> resp = client.send(reqBuilder.build(), HttpResponse.BodyHandlers.discarding());
            return resp.statusCode() < 500;
        } catch (Exception ex) {
            return false;
        }
    }

    private static String normalizeStowUrl(String baseUrl) {
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed.endsWith("/studies") ? trimmed : trimmed + "/studies";
    }

    private static byte[] buildMultipartRelatedDicomBody(List<Path> files, String boundary) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] crlf = "\r\n".getBytes(StandardCharsets.US_ASCII);
        for (Path p : files) {
            byte[] dicomBytes = Files.readAllBytes(p);
            out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write("Content-Type: application/dicom\r\n".getBytes(StandardCharsets.US_ASCII));
            out.write(("Content-Length: " + dicomBytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(dicomBytes);
            out.write(crlf);
        }
        out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
