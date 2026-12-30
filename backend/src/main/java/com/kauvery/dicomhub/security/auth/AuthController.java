package com.kauvery.dicomhub.security.auth;

import com.kauvery.dicomhub.api.CommandCentreController;
import com.kauvery.dicomhub.audit.AuditService;
import com.kauvery.dicomhub.config.HubProperties;
import com.kauvery.dicomhub.domain.entity.HubUser;
import com.kauvery.dicomhub.domain.repository.HubUserRepository;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Dedicated authentication management endpoints (Strangler pattern alongside CommandCentreController):
 * - GET  /api/v1/auth/config           (public auth mode discovery: local vs OIDC)
 * - GET  /api/v1/auth/me               (authenticated session identity & permissions)
 * - POST /api/v1/auth/change-password  (BCrypt password change with complexity enforcement)
 * - POST /api/v1/auth/unlock/{userId}  (admin unlock for brute-force locked accounts)
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final HubProperties hubProperties;
    private final HubUserRepository hubUserRepository;
    private final PasswordMigrationRunner passwordMigrationRunner;
    private final JwtTokenService jwtTokenService;
    private final CommandCentreController commandCentreController;
    private final AuditService auditService;

    public AuthController(
            HubProperties hubProperties,
            HubUserRepository hubUserRepository,
            PasswordMigrationRunner passwordMigrationRunner,
            JwtTokenService jwtTokenService,
            CommandCentreController commandCentreController,
            AuditService auditService) {
        this.hubProperties = hubProperties;
        this.hubUserRepository = hubUserRepository;
        this.passwordMigrationRunner = passwordMigrationRunner;
        this.jwtTokenService = jwtTokenService;
        this.commandCentreController = commandCentreController;
        this.auditService = auditService;
    }

    public record ChangePasswordRequestDto(String currentPassword, String newPassword) {}

    @GetMapping("/config")
    public Map<String, Object> getAuthConfig() {
        return Map.of(
                "authMode", jwtTokenService.isOidcEnabled() ? "HYBRID_OIDC_LOCAL" : "LOCAL_JWT_BCRYPT",
                "oidcEnabled", jwtTokenService.isOidcEnabled(),
                "sessionExpirationMinutes", jwtTokenService.getExpirationMinutes());
    }

    @GetMapping("/me")
    public Map<String, Object> getAuthenticatedSession(@RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser user = commandCentreController.resolveActingUser(sid);
        return Map.of(
                "authenticated", true,
                "siteId", user.getSiteId(),
                "mustChangePassword", user.isMustChangePassword(),
                "authProvider", user.getAuthProvider() != null ? user.getAuthProvider() : "LOCAL",
                "oidcEnabled", jwtTokenService.isOidcEnabled(),
                "user", user);
    }

    @PostMapping("/change-password")
    public Map<String, Object> changePassword(
            @RequestParam(required = false) UUID siteId,
            @RequestBody ChangePasswordRequestDto req) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser acting = commandCentreController.resolveActingUser(sid);
        if (req == null || req.currentPassword() == null || req.currentPassword().isBlank()
                || req.newPassword() == null || req.newPassword().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Both currentPassword and newPassword are required.");
        }
        if (req.newPassword().length() < 8) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "New password must be at least 8 characters long.");
        }

        HubUser persisted = hubUserRepository.findById(acting.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User account not found."));

        if (!passwordMigrationRunner.matchesPassword(persisted, req.currentPassword())) {
            auditService.recordWithSetting(
                    sid, persisted.getUsername(), persisted.getUserRole(), "SECURITY",
                    "PASSWORD_CHANGE_FAILED", "HubUser", persisted.getId().toString(),
                    "BLOCKED", "Change Password",
                    "{\"reason\":\"Current password verification failed\"}");
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Current password is incorrect.");
        }

        passwordMigrationRunner.setNewPassword(persisted, req.newPassword());
        persisted.setMustChangePassword(false);
        persisted.setFailedLoginAttempts(0);
        persisted.setLockedUntil(null);
        hubUserRepository.save(persisted);

        auditService.recordWithSetting(
                sid, persisted.getUsername(), persisted.getUserRole(), "SECURITY",
                "PASSWORD_CHANGED", "HubUser", persisted.getId().toString(),
                "SUCCESS", "Password updated with BCrypt hash",
                "{\"username\":\"" + persisted.getUsername() + "\"}");

        return Map.of(
                "updated", true,
                "username", persisted.getUsername(),
                "mustChangePassword", false,
                "message", "Password updated successfully.");
    }

    @PostMapping("/unlock/{userId}")
    public HubUser unlockUser(
            @PathVariable UUID userId,
            @RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser actor = commandCentreController.enforceUserManagementAccess(
                sid, "Unlock User Account: " + userId, userId.toString());
        HubUser target = hubUserRepository.findById(userId)
                .filter(u -> u.getSiteId().equals(sid))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found for site"));
        target.setFailedLoginAttempts(0);
        target.setLockedUntil(null);
        target.setActive(true);
        HubUser saved = hubUserRepository.save(target);

        auditService.recordWithSetting(
                sid, actor.getUsername(), actor.getUserRole(), "SECURITY",
                "USER_ACCOUNT_UNLOCKED", "HubUser", saved.getId().toString(),
                "SUCCESS", "Unlocked user @" + saved.getUsername(),
                "{\"unlockedAt\":\"" + OffsetDateTime.now() + "\"}");
        return saved;
    }
}
