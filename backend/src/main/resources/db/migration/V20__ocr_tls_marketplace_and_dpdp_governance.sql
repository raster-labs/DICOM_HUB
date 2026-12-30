-- =============================================================================
-- V20: Pixel OCR Burned-In PHI, DICOM TLS 1.2/1.3, Storage Commitment & Vendor Marketplace
-- Dual H2 + PostgreSQL 16 compatible, strictly site_id isolated.
-- =============================================================================

-- Feature #11: Pixel-level OCR Burned-In PHI Detection settings on deid_profiles
ALTER TABLE deid_profiles ADD COLUMN IF NOT EXISTS ocr_pixel_scan_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE deid_profiles ADD COLUMN IF NOT EXISTS ocr_confidence_threshold DOUBLE PRECISION NOT NULL DEFAULT 55.0;
ALTER TABLE deid_profiles ADD COLUMN IF NOT EXISTS ocr_safe_markers_whitelist VARCHAR(512) NOT NULL DEFAULT 'L,R,PA,AP,LAT,SUPINE,ERECT,PORTABLE,UPRIGHT,DECUBITUS';

-- Feature #12: DICOM TLS 1.2/1.3 Keystore/Truststore & Outbound TLS flags
ALTER TABLE dicom_node_settings ADD COLUMN IF NOT EXISTS tls_keystore_path VARCHAR(512);
ALTER TABLE dicom_node_settings ADD COLUMN IF NOT EXISTS tls_keystore_password_enc VARCHAR(512);
ALTER TABLE dicom_node_settings ADD COLUMN IF NOT EXISTS tls_truststore_path VARCHAR(512);
ALTER TABLE dicom_node_settings ADD COLUMN IF NOT EXISTS tls_truststore_password_enc VARCHAR(512);
ALTER TABLE dicom_node_settings ADD COLUMN IF NOT EXISTS tls_cipher_suites VARCHAR(512) NOT NULL DEFAULT 'TLS_AES_256_GCM_SHA384,TLS_AES_128_GCM_SHA256,TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384';
ALTER TABLE dicom_node_settings ADD COLUMN IF NOT EXISTS tls_require_client_auth BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE vendor_configs ADD COLUMN IF NOT EXISTS tls_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE pacs_destinations ADD COLUMN IF NOT EXISTS tls_enabled BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE IF NOT EXISTS storage_commitment_records (
    id UUID PRIMARY KEY,
    site_id UUID NOT NULL REFERENCES sites(id),
    transaction_uid VARCHAR(128) NOT NULL,
    calling_ae_title VARCHAR(64) NOT NULL,
    requested_count INTEGER NOT NULL DEFAULT 0,
    committed_count INTEGER NOT NULL DEFAULT 0,
    failed_count INTEGER NOT NULL DEFAULT 0,
    status VARCHAR(32) NOT NULL,
    committed_sops_json TEXT,
    failed_sops_json TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_stgcmt_site_created
    ON storage_commitment_records(site_id, created_at DESC);

-- Feature #5: Self-Service AI Vendor Marketplace Catalog & Blueprints
CREATE TABLE IF NOT EXISTS vendor_catalog_templates (
    id UUID PRIMARY KEY,
    template_code VARCHAR(64) NOT NULL UNIQUE,
    vendor_name VARCHAR(160) NOT NULL,
    use_case_name VARCHAR(160) NOT NULL,
    modality VARCHAR(64) NOT NULL,
    body_part VARCHAR(64) NOT NULL,
    study_description_pattern VARCHAR(255) NOT NULL,
    connector_type VARCHAR(32) NOT NULL,
    outbound_image_format VARCHAR(64) NOT NULL,
    return_delivery_mode VARCHAR(64) NOT NULL,
    default_api_url VARCHAR(512) NOT NULL,
    default_auth_type VARCHAR(64) NOT NULL,
    default_model_name VARCHAR(128) NOT NULL,
    regulatory_badge VARCHAR(64) NOT NULL,
    sla_minutes INTEGER NOT NULL DEFAULT 15,
    description TEXT NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE
);

INSERT INTO vendor_catalog_templates (
    id, template_code, vendor_name, use_case_name, modality, body_part, study_description_pattern,
    connector_type, outbound_image_format, return_delivery_mode, default_api_url, default_auth_type,
    default_model_name, regulatory_badge, sla_minutes, description, active
) VALUES
(
    'a1000001-0000-0000-0000-000000000001', 'CXR-TRIAGE-PRO', 'Qure / ChestAI CXR Triage',
    'Chest X-Ray Pneumothorax, Effusion & TB Triage', 'CR,DX', 'CHEST', 'CHEST,THORAX,CXR',
    'DICOMWEB_STOW', 'DICOM_NATIVE', 'DICOM_VIA_DICOM_AE', 'https://cxr-ai.vendor.example.com/dicomweb',
    'OAUTH2_CLIENT_CREDENTIALS', 'cxr-triage-v4.2', 'CDSCO + CE Class IIa', 10,
    'Automated STAT pneumothorax, pleural effusion, consolidation, and cardiomegaly triage returning DICOM SR TID 1500 & GSPS overlays.', TRUE
),
(
    'a1000001-0000-0000-0000-000000000002', 'CT-BRAIN-ICH-LVO', 'NeuroRapid CT Brain ICH & Stroke',
    'NCCT Brain Intracranial Hemorrhage & LVO Triage', 'CT', 'HEAD', 'BRAIN,HEAD,STROKE,NCCT',
    'DICOMWEB_STOW', 'DICOM_NATIVE', 'DICOM_VIA_DICOM_AE', 'https://neuro-ai.vendor.example.com/dicomweb',
    'OAUTH2_CLIENT_CREDENTIALS', 'ncct-ich-lvo-v3.1', 'FDA 510(k) + CDSCO', 8,
    'Rapid non-contrast CT head hemorrhage volume quantification and acute stroke triage with STAT SLA escalation.', TRUE
),
(
    'a1000001-0000-0000-0000-000000000003', 'CT-LUNG-NODULE', 'PulmoDetect CT Thorax Nodule Suite',
    'CT Chest Pulmonary Nodule Detection & Volumetry', 'CT', 'CHEST', 'CT CHEST,THORAX,HRCT,LDCT',
    'REST_MULTIPART', 'DICOM_NATIVE', 'DICOM_VIA_DICOM_AE', 'https://pulmo-ai.vendor.example.com/v1/jobs',
    'API_KEY', 'lung-nodule-3d-v2.8', 'CE Class IIa', 20,
    '3D pulmonary nodule detection, Lung-RADS scoring, and longitudinal doubling-time volumetry with DICOM SEG return.', TRUE
),
(
    'a1000001-0000-0000-0000-000000000004', 'MRI-BRAIN-QUANT', 'NeuroQuant MRI Brain Volumetry',
    'MRI Brain Lesion & Hippocampal Volumetry', 'MR', 'HEAD', 'MRI BRAIN,HEAD,FLAIR',
    'DICOM_CSTORE', 'DICOM_NATIVE', 'DICOM_VIA_DICOM_AE', 'dicom://10.10.40.10:11115',
    'MTLS', 'mri-volumetry-v5.0', 'FDA 510(k)', 25,
    'Automated T1/FLAIR white-matter lesion segmentation and regional brain volumetry normative percentiles.', TRUE
),
(
    'a1000001-0000-0000-0000-000000000005', 'MAMMO-BIRADS-AI', 'ScreenBreast Mammography CAD',
    'Digital Mammography BI-RADS & Breast Density', 'MG', 'BREAST', 'MAMMO,BREAST,DBT',
    'DICOMWEB_STOW', 'DICOM_NATIVE', 'DICOM_VIA_DICOM_AE', 'https://mammo-ai.vendor.example.com/dicomweb',
    'OAUTH2_CLIENT_CREDENTIALS', 'mammo-cad-v2.3', 'FDA 510(k) + CE Class IIa', 15,
    'Lesion suspicion scoring, microcalcification localization, and standardized BI-RADS breast density classification.', TRUE
),
(
    'a1000001-0000-0000-0000-000000000006', 'XAI-GROK-VISION', 'xAI Grok Multimodal Vision Draft',
    'Zero-PHI X-Ray Structured Draft Report Assist', 'CR,DX,RF', 'CHEST', 'X-RAY,CHEST,KUB',
    'GROK_AI_XRAY', 'BASE64_PNG_LOSSLESS', 'PDF_VIA_RIS_API', 'https://api.x.ai/v1/chat/completions',
    'API_KEY', 'grok-2-vision-1212', 'Research / Draft Assist', 10,
    'Zero-PHI PNG rendering with structured clinical draft JSON, on-premise re-identified PDF generation, and RIS UploadReportServlet delivery.', TRUE
),
(
    'a1000001-0000-0000-0000-000000000007', 'GEMINI-VISION-DRAFT', 'Google Gemini Vision Draft Assist',
    'Multi-Slice CT/X-Ray Structured Draft Assist', 'CT,DX,MR', 'CHEST', 'CHEST,BRAIN,KUB',
    'LLM_MULTIMODAL', 'BASE64_PNG_LOSSLESS', 'DICOM_VIA_DICOM_AE', 'https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent',
    'API_KEY', 'gemini-2.5-flash', 'Research / Draft Assist', 12,
    'Phase 2 multimodal Gemini Vision adapter with FR-38 dual Radiology+Legal governance and AC-9 zero-PHI prompt/reply guard.', TRUE
),
(
    'a1000001-0000-0000-0000-000000000008', 'OLLAMA-LOCAL-VISION', 'On-Premise Ollama / vLLM Med-Vision',
    'Air-Gapped Hospital Local Multimodal LLM', 'CR,DX,CT', 'CHEST', 'CHEST,X-RAY,CT',
    'LLM_MULTIMODAL', 'BASE64_PNG_LOSSLESS', 'DICOM_VIA_DICOM_AE', 'http://10.10.50.10:11434/v1/chat/completions',
    'NONE', 'medgemma-vision-local', 'On-Prem Air-Gapped Draft', 15,
    '100% air-gapped on-premise hospital GPU inference via OpenAI-compatible Ollama or vLLM with zero internet egress.', TRUE
);
