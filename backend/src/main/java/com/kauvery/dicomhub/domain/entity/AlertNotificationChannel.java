package com.kauvery.dicomhub.domain.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "alert_notification_channels")
public class AlertNotificationChannel {

    @Id
    private UUID id;

    @Column(name = "site_id", nullable = false)
    private UUID siteId;

    @Column(name = "channel_name", nullable = false, length = 128)
    private String channelName;

    @Column(name = "channel_type", nullable = false, length = 32)
    private String channelType = "WEBHOOK"; // WEBHOOK, SLACK, TEAMS, EMAIL_SMTP

    @Column(name = "target_endpoint", length = 512)
    private String targetEndpoint;

    @JsonIgnore
    @Column(name = "auth_secret_enc", length = 512)
    private String authSecretEnc;

    @Column(name = "smtp_host", length = 255)
    private String smtpHost;

    @Column(name = "smtp_port")
    private Integer smtpPort = 587;

    @Column(name = "smtp_username", length = 128)
    private String smtpUsername;

    @Column(name = "smtp_from", length = 128)
    private String smtpFrom;

    @Column(name = "recipients", columnDefinition = "TEXT")
    private String recipients;

    @Column(name = "trigger_events", nullable = false, columnDefinition = "TEXT")
    private String triggerEvents = "STAT_FINDING_DETECTED,SLA_BREACHED,DEIDENTIFICATION_FAILED,JOB_FAILED";

    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getSiteId() { return siteId; }
    public void setSiteId(UUID siteId) { this.siteId = siteId; }
    public String getChannelName() { return channelName; }
    public void setChannelName(String channelName) { this.channelName = channelName; }
    public String getChannelType() { return channelType; }
    public void setChannelType(String channelType) { this.channelType = channelType; }
    public String getTargetEndpoint() { return targetEndpoint; }
    public void setTargetEndpoint(String targetEndpoint) { this.targetEndpoint = targetEndpoint; }
    public String getAuthSecretEnc() { return authSecretEnc; }
    public void setAuthSecretEnc(String authSecretEnc) { this.authSecretEnc = authSecretEnc; }
    public String getSmtpHost() { return smtpHost; }
    public void setSmtpHost(String smtpHost) { this.smtpHost = smtpHost; }
    public Integer getSmtpPort() { return smtpPort; }
    public void setSmtpPort(Integer smtpPort) { this.smtpPort = smtpPort; }
    public String getSmtpUsername() { return smtpUsername; }
    public void setSmtpUsername(String smtpUsername) { this.smtpUsername = smtpUsername; }
    public String getSmtpFrom() { return smtpFrom; }
    public void setSmtpFrom(String smtpFrom) { this.smtpFrom = smtpFrom; }
    public String getRecipients() { return recipients; }
    public void setRecipients(String recipients) { this.recipients = recipients; }
    public String getTriggerEvents() { return triggerEvents; }
    public void setTriggerEvents(String triggerEvents) { this.triggerEvents = triggerEvents; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(OffsetDateTime createdAt) { this.createdAt = createdAt; }
}
