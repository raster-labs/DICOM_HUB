package com.kauvery.dicomhub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.config.HubProperties;
import com.kauvery.dicomhub.domain.entity.HubUser;
import com.kauvery.dicomhub.domain.repository.HubUserRepository;
import com.kauvery.dicomhub.security.auth.JwtTokenService;
import com.kauvery.dicomhub.security.auth.PasswordMigrationRunner;
import jakarta.servlet.http.Cookie;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
class SecurityAuthRbacIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private HubProperties hubProperties;

    @Autowired
    private HubUserRepository hubUserRepository;

    @Autowired
    private PasswordMigrationRunner passwordMigrationRunner;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Test
    void shouldEnforceFailClosedJwtAuthBcryptMigrationRevocationLockoutAndRbac() throws Exception {
        UUID siteId = hubProperties.defaultSiteId();

        // 1. Verify startup migration hashed admin password with BCrypt and scrubbed plaintext
        HubUser admin = hubUserRepository.findFirstBySiteIdAndUsernameIgnoreCase(siteId, "admin").orElseThrow();
        assertThat(PasswordMigrationRunner.isBcryptHash(admin.getPasswordHash())).isTrue();
        assertThat(admin.getPassword()).isEqualTo(PasswordMigrationRunner.HASHED_SENTINEL);

        // 2. Fail-closed: unauthenticated request to /api/v1/studies MUST return 401
        mockMvc.perform(get("/api/v1/studies").param("siteId", siteId.toString()))
                .andExpect(status().isUnauthorized());

        // 3. Forged client headers (X-User-Role: SUPER_USER / X-User-Name: admin) MUST be rejected with 401
        mockMvc.perform(get("/api/v1/sources")
                        .param("siteId", siteId.toString())
                        .header("X-User-Role", "SUPER_USER")
                        .header("X-User-Name", "admin")
                        .header("X-User-Id", admin.getId().toString()))
                .andExpect(status().isUnauthorized());

        // 4. Valid login returns signed 3-part HS256 JWT + HttpOnly DHUB_SESSION cookie
        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"admin\",\"siteId\":\"" + siteId + "\"}"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode loginJson = objectMapper.readTree(loginResult.getResponse().getContentAsString());
        assertThat(loginJson.get("authenticated").asBoolean()).isTrue();
        String jwt = loginJson.get("token").asText();
        assertThat(jwt.split("\\.")).hasSize(3);
        assertThat(jwtTokenService.verifyToken(jwt)).isPresent();
        assertThat(loginResult.getResponse().getHeader("Set-Cookie"))
                .contains("DHUB_SESSION=")
                .contains("HttpOnly");

        Cookie sessionCookie = new Cookie(JwtTokenService.SESSION_COOKIE_NAME, jwt);

        // 5. Protected endpoints succeed with Bearer JWT OR HttpOnly cookie
        mockMvc.perform(get("/api/v1/studies")
                        .param("siteId", siteId.toString())
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/auth/me")
                        .param("siteId", siteId.toString())
                        .cookie(sessionCookie))
                .andExpect(status().isOk());

        // 6. Logout revokes JWT jti so token replay immediately returns 401
        mockMvc.perform(post("/api/v1/auth/logout")
                        .param("siteId", siteId.toString())
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/studies")
                        .param("siteId", siteId.toString())
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isUnauthorized());

        // 7. Create a RADIOLOGIST user, test RBAC (200 on studies, 403 on DICOM config), password change, and brute-force lockout
        HubUser rad = new HubUser();
        rad.setId(UUID.randomUUID());
        rad.setSiteId(siteId);
        rad.setUsername("dr.sec.test." + UUID.randomUUID().toString().substring(0, 6));
        passwordMigrationRunner.setNewPassword(rad, "InitialPass123!");
        rad.setFullName("Dr Security Test");
        rad.setEmail("sec.rad@kauveryhospital.com");
        rad.setUserRole("RADIOLOGIST");
        rad.setCanViewDicomConfig(false);
        rad.setCanCreateDicomConfig(false);
        rad.setCanEditDicomConfig(false);
        rad.setCanDeleteDicomConfig(false);
        rad.setCanManageUsers(false);
        rad.setActive(true);
        rad.setCreatedAt(OffsetDateTime.now());
        rad = hubUserRepository.save(rad);

        try {
            MvcResult radLogin = mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"" + rad.getUsername() + "\",\"password\":\"InitialPass123!\",\"siteId\":\"" + siteId + "\"}"))
                    .andExpect(status().isOk())
                    .andReturn();
            String radJwt = objectMapper.readTree(radLogin.getResponse().getContentAsString()).get("token").asText();

            // Radiologist can view studies but is FORBIDDEN (403) on DICOM config endpoints
            mockMvc.perform(get("/api/v1/studies")
                            .param("siteId", siteId.toString())
                            .header("Authorization", "Bearer " + radJwt))
                    .andExpect(status().isOk());

            mockMvc.perform(get("/api/v1/sources")
                            .param("siteId", siteId.toString())
                            .header("Authorization", "Bearer " + radJwt))
                    .andExpect(status().isForbidden());

            // Change password requires >= 8 chars and updates BCrypt hash
            mockMvc.perform(post("/api/v1/auth/change-password")
                            .header("Authorization", "Bearer " + radJwt)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"currentPassword\":\"InitialPass123!\",\"newPassword\":\"short\"}"))
                    .andExpect(status().isBadRequest());

            mockMvc.perform(post("/api/v1/auth/change-password")
                            .header("Authorization", "Bearer " + radJwt)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"currentPassword\":\"InitialPass123!\",\"newPassword\":\"RotatedStrongPass99!\"}"))
                    .andExpect(status().isOk());

            // Login succeeds with new password
            mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"" + rad.getUsername() + "\",\"password\":\"RotatedStrongPass99!\",\"siteId\":\"" + siteId + "\"}"))
                    .andExpect(status().isOk());

            // 5 consecutive wrong passwords lock the account (6th attempt returns 423 LOCKED)
            for (int i = 0; i < 5; i++) {
                mockMvc.perform(post("/api/v1/auth/login")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"username\":\"" + rad.getUsername() + "\",\"password\":\"WrongPass!\",\"siteId\":\"" + siteId + "\"}"))
                        .andExpect(status().isUnauthorized());
            }
            mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"" + rad.getUsername() + "\",\"password\":\"RotatedStrongPass99!\",\"siteId\":\"" + siteId + "\"}"))
                    .andExpect(status().isLocked());

            // Admin unlocks user via /api/v1/auth/unlock/{userId}
            String freshAdminJwt = jwtTokenService.generateToken(admin);
            mockMvc.perform(post("/api/v1/auth/unlock/" + rad.getId())
                            .param("siteId", siteId.toString())
                            .header("Authorization", "Bearer " + freshAdminJwt))
                    .andExpect(status().isOk());

            mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"" + rad.getUsername() + "\",\"password\":\"RotatedStrongPass99!\",\"siteId\":\"" + siteId + "\"}"))
                    .andExpect(status().isOk());
        } finally {
            hubUserRepository.deleteById(rad.getId());
        }
    }
}
