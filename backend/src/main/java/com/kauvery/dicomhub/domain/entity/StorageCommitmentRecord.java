package com.kauvery.dicomhub.domain.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "storage_commitment_records")
public class StorageCommitmentRecord {
    @Id
    private UUID id;

    @Column(name = "site_id", nullable = false)
    private UUID siteId;

    @Column(name = "transaction_uid", nullable = false, length = 128)
    private String transactionUid;

    @Column(name = "calling_ae_title", nullable = false, length = 64)
    private String callingAeTitle;

    @Column(name = "requested_count", nullable = false)
    private int requestedCount;

    @Column(name = "committed_count", nullable = false)
    private int committedCount;

    @Column(name = "failed_count", nullable = false)
    private int failedCount;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "committed_sops_json", columnDefinition = "TEXT")
    private String committedSopsJson;

    @Column(name = "failed_sops_json", columnDefinition = "TEXT")
    private String failedSopsJson;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getSiteId() { return siteId; }
    public void setSiteId(UUID siteId) { this.siteId = siteId; }
    public String getTransactionUid() { return transactionUid; }
    public void setTransactionUid(String transactionUid) { this.transactionUid = transactionUid; }
    public String getCallingAeTitle() { return callingAeTitle; }
    public void setCallingAeTitle(String callingAeTitle) { this.callingAeTitle = callingAeTitle; }
    public int getRequestedCount() { return requestedCount; }
    public void setRequestedCount(int requestedCount) { this.requestedCount = requestedCount; }
    public int getCommittedCount() { return committedCount; }
    public void setCommittedCount(int committedCount) { this.committedCount = committedCount; }
    public int getFailedCount() { return failedCount; }
    public void setFailedCount(int failedCount) { this.failedCount = failedCount; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getCommittedSopsJson() { return committedSopsJson; }
    public void setCommittedSopsJson(String committedSopsJson) { this.committedSopsJson = committedSopsJson; }
    public String getFailedSopsJson() { return failedSopsJson; }
    public void setFailedSopsJson(String failedSopsJson) { this.failedSopsJson = failedSopsJson; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(OffsetDateTime createdAt) { this.createdAt = createdAt; }
}
