-- =============================================================================
-- V21: Tamper-Evident SHA-256 Audit Hash Chain, Disk Quota Guardrails & DPDP Erasure
-- Dual H2 + PostgreSQL 16 compatible, strictly site_id isolated.
-- =============================================================================

-- Feature #15: Tamper-evident per-site SHA-256 hash chain on audit_events
ALTER TABLE audit_events ADD COLUMN IF NOT EXISTS prev_event_hash VARCHAR(64);
ALTER TABLE audit_events ADD COLUMN IF NOT EXISTS event_hash VARCHAR(64);

-- Disk quota guardrail thresholds on record_retention_settings
ALTER TABLE record_retention_settings ADD COLUMN IF NOT EXISTS disk_warn_percent INTEGER NOT NULL DEFAULT 80;
ALTER TABLE record_retention_settings ADD COLUMN IF NOT EXISTS disk_critical_percent INTEGER NOT NULL DEFAULT 90;
ALTER TABLE record_retention_settings ADD COLUMN IF NOT EXISTS auto_emergency_working_copy_purge BOOLEAN NOT NULL DEFAULT TRUE;

-- India DPDP Act 2023 Right-to-Erasure governance table
CREATE TABLE IF NOT EXISTS dpdp_erasure_requests (
    id UUID PRIMARY KEY,
    site_id UUID NOT NULL REFERENCES sites(id),
    patient_id_hash VARCHAR(128) NOT NULL,
    request_reference VARCHAR(128) NOT NULL,
    reason TEXT,
    legal_hold_checked BOOLEAN NOT NULL DEFAULT TRUE,
    status VARCHAR(32) NOT NULL,
    studies_erased INTEGER NOT NULL DEFAULT 0,
    files_erased INTEGER NOT NULL DEFAULT 0,
    pseudonyms_erased INTEGER NOT NULL DEFAULT 0,
    requested_by VARCHAR(128) NOT NULL,
    executed_by VARCHAR(128),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMP WITH TIME ZONE
);

CREATE INDEX IF NOT EXISTS idx_dpdp_erasure_site_created
    ON dpdp_erasure_requests(site_id, created_at DESC);
