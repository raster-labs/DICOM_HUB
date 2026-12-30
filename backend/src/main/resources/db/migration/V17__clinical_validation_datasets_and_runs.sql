-- =============================================================================
-- V17: Privacy-Preserving Clinical Model Validation Suite (ROC/AUC/Confusion Matrix)
-- =============================================================================

CREATE TABLE IF NOT EXISTS validation_datasets (
    id UUID PRIMARY KEY,
    site_id UUID NOT NULL REFERENCES sites(id),
    name VARCHAR(160) NOT NULL,
    description TEXT,
    modality VARCHAR(32) NOT NULL DEFAULT 'DX',
    target_finding VARCHAR(128) NOT NULL DEFAULT 'Primary Clinical Finding',
    created_by VARCHAR(128) NOT NULL DEFAULT 'admin',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_val_datasets_site ON validation_datasets(site_id, created_at DESC);

CREATE TABLE IF NOT EXISTS validation_dataset_items (
    id UUID PRIMARY KEY,
    site_id UUID NOT NULL REFERENCES sites(id),
    dataset_id UUID NOT NULL REFERENCES validation_datasets(id) ON DELETE CASCADE,
    study_id UUID NOT NULL REFERENCES study_records(id) ON DELETE CASCADE,
    ground_truth_label INTEGER NOT NULL,
    ground_truth_source VARCHAR(32) NOT NULL DEFAULT 'MANUAL',
    notes TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_val_dataset_study UNIQUE (dataset_id, study_id)
);
CREATE INDEX IF NOT EXISTS idx_val_dataset_items_site_ds ON validation_dataset_items(site_id, dataset_id);

CREATE TABLE IF NOT EXISTS validation_runs (
    id UUID PRIMARY KEY,
    site_id UUID NOT NULL REFERENCES sites(id),
    dataset_id UUID NOT NULL REFERENCES validation_datasets(id) ON DELETE CASCADE,
    vendor_id UUID NOT NULL REFERENCES vendor_configs(id),
    execution_mode VARCHAR(32) NOT NULL DEFAULT 'SHADOW_LIVE_REPLAY',
    status VARCHAR(32) NOT NULL DEFAULT 'QUEUED',
    threshold DOUBLE PRECISION NOT NULL DEFAULT 0.5,
    total_cases INTEGER NOT NULL DEFAULT 0,
    completed_cases INTEGER NOT NULL DEFAULT 0,
    metrics_json TEXT,
    error_message VARCHAR(1024),
    created_by VARCHAR(128) NOT NULL DEFAULT 'admin',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at TIMESTAMP WITH TIME ZONE
);
CREATE INDEX IF NOT EXISTS idx_val_runs_site_created ON validation_runs(site_id, created_at DESC);

CREATE TABLE IF NOT EXISTS validation_run_items (
    id UUID PRIMARY KEY,
    site_id UUID NOT NULL REFERENCES sites(id),
    run_id UUID NOT NULL REFERENCES validation_runs(id) ON DELETE CASCADE,
    dataset_item_id UUID NOT NULL REFERENCES validation_dataset_items(id) ON DELETE CASCADE,
    study_id UUID NOT NULL REFERENCES study_records(id) ON DELETE CASCADE,
    gt_label INTEGER NOT NULL DEFAULT 0,
    pred_score DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    pred_label INTEGER NOT NULL DEFAULT 0,
    latency_ms BIGINT NOT NULL DEFAULT 0,
    prediction_json TEXT,
    error_message VARCHAR(1024)
);
CREATE INDEX IF NOT EXISTS idx_val_run_items_site_run ON validation_run_items(site_id, run_id);
