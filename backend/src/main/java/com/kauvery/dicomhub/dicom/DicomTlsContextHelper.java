package com.kauvery.dicomhub.dicom;

import com.kauvery.dicomhub.vendor.VendorHttpAuthFactory;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Arrays;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.TrustManagerFactory;
import org.dcm4che3.net.Connection;
import org.dcm4che3.net.Device;
import org.springframework.stereotype.Component;

/**
 * Feature #12: Shared dcm4che DICOM TLS 1.2 / TLS 1.3 KeyManager & TrustManager configuration helper.
 */
@Component
public class DicomTlsContextHelper {

    public static final String[] DEFAULT_TLS_PROTOCOLS = {"TLSv1.3", "TLSv1.2"};
    public static final String[] DEFAULT_TLS_CIPHERS = {
            "TLS_AES_256_GCM_SHA384",
            "TLS_AES_128_GCM_SHA256",
            "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384",
            "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256",
            "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384"
    };

    private final VendorHttpAuthFactory authFactory;

    public DicomTlsContextHelper(VendorHttpAuthFactory authFactory) {
        this.authFactory = authFactory;
    }

    public void configureDeviceAndConnectionTls(
            Device device,
            Connection connection,
            String keystorePath,
            String keystorePasswordOrEnc,
            String truststorePath,
            String truststorePasswordOrEnc,
            String cipherSuitesCsv,
            boolean needClientAuth) throws Exception {

        if (keystorePath != null && !keystorePath.isBlank()) {
            Path ksPath = Path.of(keystorePath.trim());
            if (!Files.exists(ksPath)) {
                throw new IllegalStateException("DICOM TLS keystore file not found: " + ksPath);
            }
            char[] ksPass = authFactory.decryptSecretIfNeeded(keystorePasswordOrEnc).toCharArray();
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (InputStream is = Files.newInputStream(ksPath)) {
                ks.load(is, ksPass);
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, ksPass);
            device.setKeyManager(kmf.getKeyManagers()[0]);
        }

        if (truststorePath != null && !truststorePath.isBlank()) {
            Path tsPath = Path.of(truststorePath.trim());
            if (!Files.exists(tsPath)) {
                throw new IllegalStateException("DICOM TLS truststore file not found: " + tsPath);
            }
            String rawTsPass = (truststorePasswordOrEnc != null && !truststorePasswordOrEnc.isBlank())
                    ? authFactory.decryptSecretIfNeeded(truststorePasswordOrEnc)
                    : authFactory.decryptSecretIfNeeded(keystorePasswordOrEnc);
            char[] tsPass = rawTsPass.toCharArray();
            KeyStore ts = KeyStore.getInstance("PKCS12");
            try (InputStream is = Files.newInputStream(tsPath)) {
                ts.load(is, tsPass);
            }
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(ts);
            device.setTrustManager(tmf.getTrustManagers()[0]);
        }

        String[] ciphers = DEFAULT_TLS_CIPHERS;
        if (cipherSuitesCsv != null && !cipherSuitesCsv.isBlank()) {
            String[] parsed = Arrays.stream(cipherSuitesCsv.split("[,;\\s]+"))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toArray(String[]::new);
            if (parsed.length > 0) {
                ciphers = parsed;
            }
        }
        connection.setTlsProtocols(DEFAULT_TLS_PROTOCOLS);
        connection.setTlsCipherSuites(ciphers);
        connection.setTlsNeedClientAuth(needClientAuth);
    }
}
