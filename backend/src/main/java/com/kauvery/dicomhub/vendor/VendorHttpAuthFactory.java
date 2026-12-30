package com.kauvery.dicomhub.vendor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.domain.entity.VendorConfig;
import com.kauvery.dicomhub.security.PseudonymCryptoService;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.springframework.stereotype.Service;

/**
 * Feature #6: Shared resilient HTTP client & auth header factory for AI Vendor connectors.
 * Supports:
 * - OAuth2 Client Credentials with thread-safe token caching & 60s early refresh
 * - Mutual TLS (mTLS) via PKCS12 keystore/truststore
 * - Bearer Token / API Key headers
 * - AES-256-GCM secret decryption via PseudonymCryptoService
 */
@Service
public class VendorHttpAuthFactory {

    private record CachedOAuthToken(String accessToken, Instant expiresAt) {}

    private final PseudonymCryptoService cryptoService;
    private final ObjectMapper objectMapper;
    private final HttpClient defaultClient;
    private final Map<String, CachedOAuthToken> tokenCache = new ConcurrentHashMap<>();

    public VendorHttpAuthFactory(
            PseudonymCryptoService cryptoService,
            ObjectMapper objectMapper) {
        this.cryptoService = cryptoService;
        this.objectMapper = objectMapper;
        this.defaultClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public boolean isSimulatedPlaceholderUrl(String url) {
        if (url == null || url.isBlank()) {
            return true;
        }
        String lower = url.trim().toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return true;
        }
        return lower.contains("://10.10.")
                || lower.contains("://10.20.")
                || lower.contains(".example.com")
                || lower.contains(".invalid")
                || lower.contains("mock-vendor.local");
    }

    public String decryptSecretIfNeeded(String rawOrEncrypted) {
        if (rawOrEncrypted == null || rawOrEncrypted.isBlank()) {
            return "";
        }
        if (rawOrEncrypted.startsWith("ENC:")) {
            return cryptoService.decrypt(rawOrEncrypted.substring(4));
        }
        try {
            return cryptoService.decrypt(rawOrEncrypted);
        } catch (Exception ignored) {
            return rawOrEncrypted;
        }
    }

    public String encryptSecretIfPlaintext(String secret) {
        if (secret == null || secret.isBlank()) {
            return null;
        }
        if (secret.startsWith("ENC:")) {
            return secret;
        }
        return "ENC:" + cryptoService.encrypt(secret);
    }

    public HttpClient buildHttpClient(VendorConfig vendor) {
        if (vendor == null
                || vendor.getMtlsKeystorePath() == null
                || vendor.getMtlsKeystorePath().isBlank()) {
            return defaultClient;
        }
        try {
            Path ksPath = Path.of(vendor.getMtlsKeystorePath().trim());
            if (!Files.exists(ksPath)) {
                throw new IllegalStateException("mTLS keystore not found: " + ksPath);
            }
            String ksPassword = decryptSecretIfNeeded(vendor.getMtlsKeystorePasswordEnc());
            char[] passChars = ksPassword.toCharArray();

            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (InputStream is = Files.newInputStream(ksPath)) {
                ks.load(is, passChars);
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, passChars);

            TrustManagerFactory tmf = null;
            if (vendor.getMtlsTruststorePath() != null && !vendor.getMtlsTruststorePath().isBlank()) {
                Path tsPath = Path.of(vendor.getMtlsTruststorePath().trim());
                if (Files.exists(tsPath)) {
                    KeyStore ts = KeyStore.getInstance("PKCS12");
                    try (InputStream is = Files.newInputStream(tsPath)) {
                        ts.load(is, passChars);
                    }
                    tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                    tmf.init(ts);
                }
            }

            SSLContext sslContext = SSLContext.getInstance("TLSv1.3");
            sslContext.init(kmf.getKeyManagers(), tmf != null ? tmf.getTrustManagers() : null, null);
            return HttpClient.newBuilder()
                    .sslContext(sslContext)
                    .connectTimeout(Duration.ofSeconds(15))
                    .build();
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to initialize mTLS HttpClient: " + ex.getMessage(), ex);
        }
    }

    public void applyAuthHeaders(HttpRequest.Builder reqBuilder, VendorConfig vendor, HttpClient client) {
        if (vendor == null) {
            return;
        }
        String authType = vendor.getAuthType() != null
                ? vendor.getAuthType().trim().toUpperCase(Locale.ROOT)
                : "NONE";

        switch (authType) {
            case "OAUTH2_CLIENT_CREDENTIALS", "OAUTH2" -> {
                if (vendor.getOauth2TokenUrl() != null && !vendor.getOauth2TokenUrl().isBlank()) {
                    String token = fetchOrReuseOAuth2Token(vendor, client);
                    reqBuilder.header("Authorization", "Bearer " + token);
                } else if (vendor.getApiKeySecret() != null && !vendor.getApiKeySecret().isBlank()) {
                    reqBuilder.header("Authorization", "Bearer " + decryptSecretIfNeeded(vendor.getApiKeySecret()));
                }
            }
            case "API_KEY" -> {
                String key = decryptSecretIfNeeded(vendor.getApiKeySecret());
                if (!key.isBlank()) {
                    reqBuilder.header("X-API-Key", key);
                    reqBuilder.header("Authorization", "Bearer " + key);
                }
            }
            case "BEARER", "BEARER_TOKEN" -> {
                String key = decryptSecretIfNeeded(vendor.getApiKeySecret());
                if (!key.isBlank()) {
                    reqBuilder.header("Authorization", "Bearer " + key);
                }
            }
            default -> {
                // MTLS or NONE
            }
        }
    }

    public String fetchOrReuseOAuth2Token(VendorConfig vendor, HttpClient client) {
        String cacheKey = vendor.getId() + "|" + vendor.getOauth2TokenUrl() + "|" + vendor.getOauth2ClientId();
        CachedOAuthToken cached = tokenCache.get(cacheKey);
        if (cached != null && cached.expiresAt().isAfter(Instant.now().plusSeconds(60))) {
            return cached.accessToken();
        }

        synchronized (tokenCache) {
            CachedOAuthToken recheck = tokenCache.get(cacheKey);
            if (recheck != null && recheck.expiresAt().isAfter(Instant.now().plusSeconds(60))) {
                return recheck.accessToken();
            }

            try {
                String clientId = vendor.getOauth2ClientId() != null ? vendor.getOauth2ClientId().trim() : "";
                String clientSecret = decryptSecretIfNeeded(vendor.getOauth2ClientSecretEnc());
                if (clientSecret.isBlank()) {
                    clientSecret = decryptSecretIfNeeded(vendor.getApiKeySecret());
                }
                StringBuilder form = new StringBuilder("grant_type=client_credentials");
                if (!clientId.isBlank()) {
                    form.append("&client_id=").append(URLEncoder.encode(clientId, StandardCharsets.UTF_8));
                }
                if (!clientSecret.isBlank()) {
                    form.append("&client_secret=").append(URLEncoder.encode(clientSecret, StandardCharsets.UTF_8));
                }
                if (vendor.getOauth2Scope() != null && !vendor.getOauth2Scope().isBlank()) {
                    form.append("&scope=").append(URLEncoder.encode(vendor.getOauth2Scope().trim(), StandardCharsets.UTF_8));
                }

                HttpRequest tokenReq = HttpRequest.newBuilder()
                        .uri(URI.create(vendor.getOauth2TokenUrl().trim()))
                        .timeout(Duration.ofSeconds(15))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .header("Accept", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(form.toString()))
                        .build();

                HttpResponse<String> resp = client.send(tokenReq, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                    throw new IllegalStateException("OAuth2 token endpoint returned HTTP " + resp.statusCode() + ": " + resp.body());
                }
                JsonNode root = objectMapper.readTree(resp.body());
                String accessToken = root.path("access_token").asText("");
                if (accessToken.isBlank()) {
                    throw new IllegalStateException("OAuth2 token response missing access_token");
                }
                long expiresIn = root.path("expires_in").asLong(3600L);
                CachedOAuthToken fresh = new CachedOAuthToken(accessToken, Instant.now().plusSeconds(Math.max(90L, expiresIn)));
                tokenCache.put(cacheKey, fresh);
                return accessToken;
            } catch (Exception ex) {
                throw new IllegalStateException("OAuth2 Client Credentials fetch failed: " + ex.getMessage(), ex);
            }
        }
    }

    public void evictTokenCache(UUID vendorId) {
        if (vendorId == null) {
            return;
        }
        String prefix = vendorId + "|";
        tokenCache.keySet().removeIf(k -> k.startsWith(prefix));
    }
}
