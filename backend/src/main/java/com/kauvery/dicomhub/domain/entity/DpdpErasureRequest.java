package com.kauvery.dicomhub.domain.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "dpdp_erasure_requests")
public class DpdpErasureRequest {
    @Id
    private UUID id;

    @Column(name = "site_id", nullable = false)
    private UUID siteId;

    @Column(name = "patient_id_hash", nullable = false, length = 128)
    private String patientIdHash;

    @Column(name = "request_reference", nullable = false, length = 128)
    private String requestReference;

    @Column(name = "reason", columnDefinition = "TEXT")
    private String reason;

    @Column(name = "legal_hold_checked", nullable = false)
    private boolean legalHoldChecked = true;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "studies_erased", nullable = false)
    private int studiesErased;

    @Column(name = "files_erased", nullable = false)
    private int filesErased;

    @Column(name = "pseudonyms_erased", nullable = false)
    private int pseudonymsErased;

    @Column(name = "requested_by", nullable = false, length = 128)
    private String requestedBy;

    @Column(name = "executed_by", length = 128)
    private String executedBy;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    @Column(name = "completed_at")
    private OffsetDateTime completedAt;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getSiteId() { return siteId; }
    public void setSiteId(UUID siteId) { this.siteId = siteId; }
    public String getPatientIdHash() { return patientIdHash; }
    public void setPatientIdHash(String patientIdHash) { this.patientIdHash = patientIdHash; }
    public String getRequestReference() { return requestReference; }
    public void setRequestReference(String requestReference) { this.requestReference = requestReference; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public boolean isLegalHoldChecked() { return legalHoldChecked; }
    public void setLegalHoldChecked(boolean legalHoldChecked) { this.legalHoldChecked = legalHoldChecked; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public int getStudiesErased() { return studiesErased; }
    public void setStudiesErased(int studiesErased) { this.studiesErased = studiesErased; }
    public int getFilesErased() { return filesErased; }
    public void setFilesErased(int filesErased) { this.filesErased = filesErased; }
    public int getPseudonymsErased() { return pseudonymsErased; }
    public void setPseudonymsErased(int pseudonymsErased) { this.pseudonymsErased = pseudonymsErased; }
    public String getRequestedBy() { return requestedBy; }
    public void setRequestedBy(String requestedBy) { this.requestedBy = requestedBy; }
    public String getExecutedBy() { return executedBy; }
    public void setExecutedBy(String executedBy) { this.executedBy = executedBy; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(OffsetDateTime createdAt) { this.createdAt = createdAt; }
    public OffsetDateTime getCompletedAt() { return completedAt; }
    public void setCompletedAt(OffsetDateTime completedAt) { this.completedAt = completedAt; }
}
