package com.kauvery.dicomhub.security.auth;

import com.kauvery.dicomhub.domain.entity.HubUser;
import com.kauvery.dicomhub.domain.repository.HubUserRepository;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Automatically migrates any legacy plaintext passwords in hub_users to BCrypt hashes
 * stored in password_hash on application startup, scrubbing plaintext values from the DB.
 */
@Component
public class PasswordMigrationRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(PasswordMigrationRunner.class);
    public static final String HASHED_SENTINEL = "[HASHED]";

    private final HubUserRepository hubUserRepository;
    private final PasswordEncoder passwordEncoder;

    public PasswordMigrationRunner(
            HubUserRepository hubUserRepository,
            PasswordEncoder passwordEncoder) {
        this.hubUserRepository = hubUserRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        int migrated = migrateAllPlaintextPasswords();
        if (migrated > 0) {
            log.info("Security hardening: migrated {} legacy hub_users password(s) to BCrypt hashes", migrated);
        }
    }

    @Transactional
    public int migrateAllPlaintextPasswords() {
        List<HubUser> users = hubUserRepository.findAll();
        int count = 0;
        for (HubUser user : users) {
            if (needsMigration(user)) {
                String sourcePlaintext = (user.getPassword() != null
                        && !user.getPassword().isBlank()
                        && !HASHED_SENTINEL.equals(user.getPassword())
                        && !isBcryptHash(user.getPassword()))
                        ? user.getPassword()
                        : "admin";
                if (isBcryptHash(user.getPassword())) {
                    user.setPasswordHash(user.getPassword());
                } else {
                    user.setPasswordHash(passwordEncoder.encode(sourcePlaintext));
                }
                user.setPassword(HASHED_SENTINEL);
                hubUserRepository.save(user);
                count++;
            }
        }
        return count;
    }

    public boolean needsMigration(HubUser user) {
        if (user == null) {
            return false;
        }
        boolean hashMissing = user.getPasswordHash() == null || !isBcryptHash(user.getPasswordHash());
        boolean plaintextPresent = user.getPassword() != null
                && !user.getPassword().isBlank()
                && !HASHED_SENTINEL.equals(user.getPassword());
        return hashMissing || plaintextPresent;
    }

    public void setNewPassword(HubUser user, String rawPassword) {
        String effective = (rawPassword != null && !rawPassword.isBlank()) ? rawPassword : "admin";
        if (isBcryptHash(effective)) {
            user.setPasswordHash(effective);
        } else {
            user.setPasswordHash(passwordEncoder.encode(effective));
        }
        user.setPassword(HASHED_SENTINEL);
    }

    public boolean matchesPassword(HubUser user, String rawPassword) {
        if (user == null || rawPassword == null || rawPassword.isBlank()) {
            return false;
        }
        if (user.getPasswordHash() != null && isBcryptHash(user.getPasswordHash())) {
            return passwordEncoder.matches(rawPassword, user.getPasswordHash());
        }
        // Seamless lazy migration if a row was inserted without running startup hook yet
        String legacy = user.getPassword();
        if (legacy != null && !legacy.isBlank() && !HASHED_SENTINEL.equals(legacy)) {
            boolean matches = isBcryptHash(legacy)
                    ? passwordEncoder.matches(rawPassword, legacy)
                    : legacy.equals(rawPassword);
            if (matches) {
                setNewPassword(user, rawPassword);
                hubUserRepository.save(user);
            }
            return matches;
        }
        return false;
    }

    public static boolean isBcryptHash(String value) {
        return value != null
                && (value.startsWith("$2a$") || value.startsWith("$2b$") || value.startsWith("$2y$"))
                && value.length() >= 59;
    }
}
