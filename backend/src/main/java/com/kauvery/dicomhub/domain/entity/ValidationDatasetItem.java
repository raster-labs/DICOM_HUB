package com.kauvery.dicomhub.domain.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "validation_dataset_items")
public class ValidationDatasetItem {
    @Id
    private UUID id;

    @Column(name = "site_id", nullable = false)
    private UUID siteId;

    @Column(name = "dataset_id", nullable = false)
    private UUID datasetId;

    @Column(name = "study_id", nullable = false)
    private UUID studyId;

    @Column(name = "ground_truth_label", nullable = false)
    private int groundTruthLabel; // 1 = positive, 0 = negative

    @Column(name = "ground_truth_source", nullable = false)
    private String groundTruthSource = "MANUAL"; // MANUAL, RADIOLOGIST_DISPOSITION

    @Column(name = "notes", columnDefinition = "TEXT")
    private String notes;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getSiteId() { return siteId; }
    public void setSiteId(UUID siteId) { this.siteId = siteId; }
    public UUID getDatasetId() { return datasetId; }
    public void setDatasetId(UUID datasetId) { this.datasetId = datasetId; }
    public UUID getStudyId() { return studyId; }
    public void setStudyId(UUID studyId) { this.studyId = studyId; }
    public int getGroundTruthLabel() { return groundTruthLabel; }
    public void setGroundTruthLabel(int groundTruthLabel) { this.groundTruthLabel = groundTruthLabel; }
    public String getGroundTruthSource() { return groundTruthSource; }
    public void setGroundTruthSource(String groundTruthSource) { this.groundTruthSource = groundTruthSource; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(OffsetDateTime createdAt) { this.createdAt = createdAt; }
}
