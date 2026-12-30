package com.kauvery.dicomhub.domain.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "validation_run_items")
public class ValidationRunItem {
    @Id
    private UUID id;

    @Column(name = "site_id", nullable = false)
    private UUID siteId;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "dataset_item_id", nullable = false)
    private UUID datasetItemId;

    @Column(name = "study_id", nullable = false)
    private UUID studyId;

    @Column(name = "gt_label", nullable = false)
    private int gtLabel;

    @Column(name = "pred_score", nullable = false)
    private double predScore;

    @Column(name = "pred_label", nullable = false)
    private int predLabel;

    @Column(name = "latency_ms", nullable = false)
    private long latencyMs;

    @Column(name = "prediction_json", columnDefinition = "TEXT")
    private String predictionJson;

    @Column(name = "error_message")
    private String errorMessage;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getSiteId() { return siteId; }
    public void setSiteId(UUID siteId) { this.siteId = siteId; }
    public UUID getRunId() { return runId; }
    public void setRunId(UUID runId) { this.runId = runId; }
    public UUID getDatasetItemId() { return datasetItemId; }
    public void setDatasetItemId(UUID datasetItemId) { this.datasetItemId = datasetItemId; }
    public UUID getStudyId() { return studyId; }
    public void setStudyId(UUID studyId) { this.studyId = studyId; }
    public int getGtLabel() { return gtLabel; }
    public void setGtLabel(int gtLabel) { this.gtLabel = gtLabel; }
    public double getPredScore() { return predScore; }
    public void setPredScore(double predScore) { this.predScore = predScore; }
    public int getPredLabel() { return predLabel; }
    public void setPredLabel(int predLabel) { this.predLabel = predLabel; }
    public long getLatencyMs() { return latencyMs; }
    public void setLatencyMs(long latencyMs) { this.latencyMs = latencyMs; }
    public String getPredictionJson() { return predictionJson; }
    public void setPredictionJson(String predictionJson) { this.predictionJson = predictionJson; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
}
