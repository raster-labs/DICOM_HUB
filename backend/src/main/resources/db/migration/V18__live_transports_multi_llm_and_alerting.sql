-- =============================================================================
-- V18: Live Vendor Protocol Transports (OAuth2 / mTLS / Polling) & Multi-Provider LLM
-- Dual H2 + PostgreSQL 16 compatible, strictly site_id isolated.
-- =============================================================================

-- Feature #6: OAuth2, mTLS, Webhook HMAC, and Async Result Polling on vendor_configs
ALTER TABLE vendor_configs ADD COLUMN IF NOT EXISTS oauth2_token_url VARCHAR(512);
ALTER TABLE vendor_configs ADD COLUMN IF NOT EXISTS oauth2_client_id VARCHAR(255);
ALTER TABLE vendor_configs ADD COLUMN IF NOT EXISTS oauth2_client_secret_enc VARCHAR(512);
ALTER TABLE vendor_configs ADD COLUMN IF NOT EXISTS oauth2_scope VARCHAR(255);
ALTER TABLE vendor_configs ADD COLUMN IF NOT EXISTS mtls_keystore_path VARCHAR(512);
ALTER TABLE vendor_configs ADD COLUMN IF NOT EXISTS mtls_keystore_password_enc VARCHAR(512);
ALTER TABLE vendor_configs ADD COLUMN IF NOT EXISTS mtls_truststore_path VARCHAR(512);
ALTER TABLE vendor_configs ADD COLUMN IF NOT EXISTS result_polling_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE vendor_configs ADD COLUMN IF NOT EXISTS result_poll_url VARCHAR(512);
ALTER TABLE vendor_configs ADD COLUMN IF NOT EXISTS result_poll_interval_seconds INTEGER NOT NULL DEFAULT 30;
ALTER TABLE vendor_configs ADD COLUMN IF NOT EXISTS webhook_hmac_secret_enc VARCHAR(512);

-- Feature #9: Multi-Provider Multimodal Vision LLM fields on llm_approved_models
ALTER TABLE llm_approved_models ADD COLUMN IF NOT EXISTS provider_type VARCHAR(32) NOT NULL DEFAULT 'OPENAI_COMPATIBLE';
ALTER TABLE llm_approved_models ADD COLUMN IF NOT EXISTS api_endpoint_url VARCHAR(512);
ALTER TABLE llm_approved_models ADD COLUMN IF NOT EXISTS api_key_enc VARCHAR(512);
ALTER TABLE llm_approved_models ADD COLUMN IF NOT EXISTS max_slices_per_request INTEGER NOT NULL DEFAULT 8;
ALTER TABLE llm_approved_models ADD COLUMN IF NOT EXISTS temperature DOUBLE PRECISION NOT NULL DEFAULT 0.1;
