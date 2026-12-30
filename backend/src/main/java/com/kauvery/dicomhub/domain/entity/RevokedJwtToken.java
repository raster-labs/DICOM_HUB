package com.kauvery.dicomhub.domain.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "revoked_jwt_tokens")
public class RevokedJwtToken {
    @Id
    @Column(name = "jti", nullable = false, length = 64)
    private String jti;

    @Column(name = "site_id", nullable = false)
    private UUID siteId;

    @Column(name = "username", nullable = false)
    private String username;

    @Column(name = "revoked_at", nullable = false)
    private OffsetDateTime revokedAt = OffsetDateTime.now();

    @Column(name = "expires_at", nullable = false)
    private OffsetDateTime expiresAt;

    public String getJti() { return jti; }
    public void setJti(String jti) { this.jti = jti; }
    public UUID getSiteId() { return siteId; }
    public void setSiteId(UUID siteId) { this.siteId = siteId; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public OffsetDateTime getRevokedAt() { return revokedAt; }
    public void setRevokedAt(OffsetDateTime revokedAt) { this.revokedAt = revokedAt; }
    public OffsetDateTime getExpiresAt() { return expiresAt; }
    public void setExpiresAt(OffsetDateTime expiresAt) { this.expiresAt = expiresAt; }
}
