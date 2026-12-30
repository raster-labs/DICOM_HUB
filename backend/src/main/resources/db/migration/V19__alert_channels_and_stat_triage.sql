-- =============================================================================
-- V19: External Alerting Channels (Webhook / Slack / Teams / SMTP) & STAT Triage
-- Dual H2 + PostgreSQL 16 compatible, strictly site_id isolated.
-- =============================================================================

CREATE TABLE IF NOT EXISTS alert_notification_channels (
    id UUID PRIMARY KEY,
    site_id UUID NOT NULL REFERENCES sites(id),
    channel_name VARCHAR(128) NOT NULL,
    channel_type VARCHAR(32) NOT NULL,
    target_endpoint VARCHAR(512),
    auth_secret_enc VARCHAR(512),
    smtp_host VARCHAR(255),
    smtp_port INTEGER DEFAULT 587,
    smtp_username VARCHAR(128),
    smtp_from VARCHAR(128),
    recipients TEXT,
    trigger_events TEXT NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_alert_channels_site_active
    ON alert_notification_channels(site_id, active);

CREATE TABLE IF NOT EXISTS alert_delivery_logs (
    id UUID PRIMARY KEY,
    site_id UUID NOT NULL REFERENCES sites(id),
    channel_id UUID NOT NULL REFERENCES alert_notification_channels(id) ON DELETE CASCADE,
    event_type VARCHAR(64) NOT NULL,
    severity VARCHAR(16) NOT NULL,
    payload_summary TEXT,
    http_status INTEGER,
    outcome VARCHAR(32) NOT NULL,
    error_message TEXT,
    sent_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_alert_delivery_logs_site_sent
    ON alert_delivery_logs(site_id, sent_at DESC);

-- Feature #14: STAT Critical Findings Triage & SLA Escalation on ai_result_records
ALTER TABLE ai_result_records ADD COLUMN IF NOT EXISTS urgency_level VARCHAR(16) NOT NULL DEFAULT 'ROUTINE';
ALTER TABLE ai_result_records ADD COLUMN IF NOT EXISTS critical_finding_summary VARCHAR(512);
ALTER TABLE ai_result_records ADD COLUMN IF NOT EXISTS stat_acknowledged_by VARCHAR(128);
ALTER TABLE ai_result_records ADD COLUMN IF NOT EXISTS stat_acknowledged_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE ai_result_records ADD COLUMN IF NOT EXISTS sla_deadline_at TIMESTAMP WITH TIME ZONE;

CREATE INDEX IF NOT EXISTS idx_ai_results_site_urgency
    ON ai_result_records(site_id, urgency_level, stat_acknowledged_at);
