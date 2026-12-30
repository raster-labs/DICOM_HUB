package com.kauvery.dicomhub.security.auth;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.domain.entity.HubUser;
import com.kauvery.dicomhub.domain.entity.RevokedJwtToken;
import com.kauvery.dicomhub.domain.repository.RevokedJwtTokenRepository;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Pure-Java RFC 7519 HS256 Signed JWT service supporting both Authorization Bearer headers
 * and HttpOnly SameSite=Lax cookies (DHUB_SESSION) for SSE streams, inline PDFs, and DICOM viewer tiles,
 * plus database-backed logout revocation.
 */
@Service
public class JwtTokenService {

    public static final String SESSION_COOKIE_NAME = "DHUB_SESSION";
    private static final String HMAC_ALGO = "HmacSHA256";
    private static final String JWT_HEADER_B64 = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));

    private final byte[] signingKey;
    private final long expirationMinutes;
    private final boolean cookieSecure;
    private final boolean oidcEnabled;
    private final RevokedJwtTokenRepository revokedTokenRepository;
    private final ObjectMapper objectMapper;

    public JwtTokenService(
            @Value("${hub.security.jwt-secret:${HUB_JWT_SECRET:Kauvery-DicomHub-Enterprise-JWT-HS256-Signing-Key-2026-ChangeInProd!}}")
            String rawSecret,
            @Value("${hub.security.jwt-expiration-minutes:480}")
            long expirationMinutes,
            @Value("${hub.security.cookie-secure:false}")
            boolean cookieSecure,
            @Value("${hub.security.oidc-enabled:false}")
            boolean oidcEnabled,
            RevokedJwtTokenRepository revokedTokenRepository,
            ObjectMapper objectMapper) {
        this.signingKey = deriveKey(rawSecret);
        this.expirationMinutes = Math.max(5L, expirationMinutes);
        this.cookieSecure = cookieSecure;
        this.oidcEnabled = oidcEnabled;
        this.revokedTokenRepository = revokedTokenRepository;
        this.objectMapper = objectMapper;
    }

    public record VerifiedJwtClaims(
            String jti,
            UUID userId,
            UUID siteId,
            String username,
            String role,
            Instant issuedAt,
            Instant expiresAt
    ) {}

    public boolean isOidcEnabled() {
        return oidcEnabled;
    }

    public long getExpirationMinutes() {
        return expirationMinutes;
    }

    public String generateToken(HubUser user) {
        Instant now = Instant.now();
        Instant exp = now.plus(Duration.ofMinutes(expirationMinutes));
        String jti = UUID.randomUUID().toString();

        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("jti", jti);
        claims.put("sub", user.getUsername());
        claims.put("uid", user.getId().toString());
        claims.put("siteId", user.getSiteId().toString());
        claims.put("role", user.getUserRole());
        claims.put("iat", now.getEpochSecond());
        claims.put("exp", exp.getEpochSecond());

        try {
            byte[] payloadBytes = objectMapper.writeValueAsBytes(claims);
            String payloadB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(payloadBytes);
            String signingInput = JWT_HEADER_B64 + "." + payloadB64;
            String signatureB64 = signHmacSha256(signingInput);
            return signingInput + "." + signatureB64;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to sign HS256 JWT token", e);
        }
    }

    public Optional<VerifiedJwtClaims> verifyToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String trimmed = token.trim();
        String[] parts = trimmed.split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }

        try {
            String signingInput = parts[0] + "." + parts[1];
            byte[] expectedSig = Base64.getUrlDecoder().decode(signHmacSha256(signingInput));
            byte[] actualSig = Base64.getUrlDecoder().decode(parts[2]);
            if (!MessageDigest.isEqual(expectedSig, actualSig)) {
                return Optional.empty();
            }

            byte[] headerBytes = Base64.getUrlDecoder().decode(parts[0]);
            Map<String, Object> header = objectMapper.readValue(headerBytes, new TypeReference<>() {});
            if (!"HS256".equals(header.get("alg"))) {
                return Optional.empty();
            }

            byte[] payloadBytes = Base64.getUrlDecoder().decode(parts[1]);
            Map<String, Object> claims = objectMapper.readValue(payloadBytes, new TypeReference<>() {});

            long expSec = toLong(claims.get("exp"));
            long iatSec = toLong(claims.get("iat"));
            Instant exp = Instant.ofEpochSecond(expSec);
            if (!exp.isAfter(Instant.now())) {
                return Optional.empty();
            }

            String jti = stringClaim(claims.get("jti"));
            String uidStr = stringClaim(claims.get("uid"));
            String siteIdStr = stringClaim(claims.get("siteId"));
            String sub = stringClaim(claims.get("sub"));
            String role = stringClaim(claims.get("role"));
            if (jti.isEmpty() || uidStr.isEmpty() || siteIdStr.isEmpty() || sub.isEmpty()) {
                return Optional.empty();
            }

            if (revokedTokenRepository.existsByJti(jti)) {
                return Optional.empty();
            }

            return Optional.of(new VerifiedJwtClaims(
                    jti,
                    UUID.fromString(uidStr),
                    UUID.fromString(siteIdStr),
                    sub,
                    role,
                    Instant.ofEpochSecond(iatSec),
                    exp));
        } catch (Exception ignored) {
            return Optional.empty();
        }
    }

    public Optional<String> extractTokenFromRequest(HttpServletRequest request) {
        if (request == null) {
            return Optional.empty();
        }
        String authHeader = request.getHeader("Authorization");
        if (authHeader != null && authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String candidate = authHeader.substring(7).trim();
            if (!candidate.isEmpty()) {
                return Optional.of(candidate);
            }
        }
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie c : cookies) {
                if (SESSION_COOKIE_NAME.equals(c.getName()) && c.getValue() != null && !c.getValue().isBlank()) {
                    return Optional.of(c.getValue().trim());
                }
            }
        }
        return Optional.empty();
    }

    public ResponseCookie buildSessionCookie(String jwtToken) {
        return ResponseCookie.from(SESSION_COOKIE_NAME, jwtToken)
                .httpOnly(true)
                .secure(cookieSecure)
                .sameSite("Lax")
                .path("/")
                .maxAge(Duration.ofMinutes(expirationMinutes))
                .build();
    }

    public ResponseCookie buildLogoutClearCookie() {
        return ResponseCookie.from(SESSION_COOKIE_NAME, "")
                .httpOnly(true)
                .secure(cookieSecure)
                .sameSite("Lax")
                .path("/")
                .maxAge(Duration.ZERO)
                .build();
    }

    @Transactional
    public void revokeToken(String rawToken, UUID fallbackSiteId, String fallbackUsername) {
        verifyToken(rawToken).ifPresent(claims -> {
            if (!revokedTokenRepository.existsByJti(claims.jti())) {
                RevokedJwtToken revoked = new RevokedJwtToken();
                revoked.setJti(claims.jti());
                revoked.setSiteId(claims.siteId() != null ? claims.siteId() : fallbackSiteId);
                revoked.setUsername(claims.username() != null ? claims.username() : fallbackUsername);
                revoked.setRevokedAt(OffsetDateTime.now(ZoneOffset.UTC));
                revoked.setExpiresAt(OffsetDateTime.ofInstant(claims.expiresAt(), ZoneOffset.UTC));
                revokedTokenRepository.save(revoked);
            }
        });
    }

    private String signHmacSha256(String data) throws Exception {
        Mac mac = Mac.getInstance(HMAC_ALGO);
        mac.init(new SecretKeySpec(signingKey, HMAC_ALGO));
        byte[] sig = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sig);
    }

    private static byte[] deriveKey(String rawSecret) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return digest.digest(rawSecret.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable for JWT signing key", e);
        }
    }

    private static long toLong(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        return value != null ? Long.parseLong(value.toString()) : 0L;
    }

    private static String stringClaim(Object value) {
        return value != null ? value.toString().trim() : "";
    }
}
