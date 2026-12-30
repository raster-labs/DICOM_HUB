package com.kauvery.dicomhub.domain.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "vendor_catalog_templates")
public class VendorCatalogTemplate {
    @Id
    private UUID id;

    @Column(name = "template_code", nullable = false, unique = true, length = 64)
    private String templateCode;

    @Column(name = "vendor_name", nullable = false, length = 160)
    private String vendorName;

    @Column(name = "use_case_name", nullable = false, length = 160)
    private String useCaseName;

    @Column(name = "modality", nullable = false, length = 64)
    private String modality;

    @Column(name = "body_part", nullable = false, length = 64)
    private String bodyPart;

    @Column(name = "study_description_pattern", nullable = false, length = 255)
    private String studyDescriptionPattern;

    @Column(name = "connector_type", nullable = false, length = 32)
    private String connectorType;

    @Column(name = "outbound_image_format", nullable = false, length = 64)
    private String outboundImageFormat;

    @Column(name = "return_delivery_mode", nullable = false, length = 64)
    private String returnDeliveryMode;

    @Column(name = "default_api_url", nullable = false, length = 512)
    private String defaultApiUrl;

    @Column(name = "default_auth_type", nullable = false, length = 64)
    private String defaultAuthType;

    @Column(name = "default_model_name", nullable = false, length = 128)
    private String defaultModelName;

    @Column(name = "regulatory_badge", nullable = false, length = 64)
    private String regulatoryBadge;

    @Column(name = "sla_minutes", nullable = false)
    private int slaMinutes = 15;

    @Column(name = "description", nullable = false, columnDefinition = "TEXT")
    private String description;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getTemplateCode() { return templateCode; }
    public void setTemplateCode(String templateCode) { this.templateCode = templateCode; }
    public String getVendorName() { return vendorName; }
    public void setVendorName(String vendorName) { this.vendorName = vendorName; }
    public String getUseCaseName() { return useCaseName; }
    public void setUseCaseName(String useCaseName) { this.useCaseName = useCaseName; }
    public String getModality() { return modality; }
    public void setModality(String modality) { this.modality = modality; }
    public String getBodyPart() { return bodyPart; }
    public void setBodyPart(String bodyPart) { this.bodyPart = bodyPart; }
    public String getStudyDescriptionPattern() { return studyDescriptionPattern; }
    public void setStudyDescriptionPattern(String studyDescriptionPattern) { this.studyDescriptionPattern = studyDescriptionPattern; }
    public String getConnectorType() { return connectorType; }
    public void setConnectorType(String connectorType) { this.connectorType = connectorType; }
    public String getOutboundImageFormat() { return outboundImageFormat; }
    public void setOutboundImageFormat(String outboundImageFormat) { this.outboundImageFormat = outboundImageFormat; }
    public String getReturnDeliveryMode() { return returnDeliveryMode; }
    public void setReturnDeliveryMode(String returnDeliveryMode) { this.returnDeliveryMode = returnDeliveryMode; }
    public String getDefaultApiUrl() { return defaultApiUrl; }
    public void setDefaultApiUrl(String defaultApiUrl) { this.defaultApiUrl = defaultApiUrl; }
    public String getDefaultAuthType() { return defaultAuthType; }
    public void setDefaultAuthType(String defaultAuthType) { this.defaultAuthType = defaultAuthType; }
    public String getDefaultModelName() { return defaultModelName; }
    public void setDefaultModelName(String defaultModelName) { this.defaultModelName = defaultModelName; }
    public String getRegulatoryBadge() { return regulatoryBadge; }
    public void setRegulatoryBadge(String regulatoryBadge) { this.regulatoryBadge = regulatoryBadge; }
    public int getSlaMinutes() { return slaMinutes; }
    public void setSlaMinutes(int slaMinutes) { this.slaMinutes = slaMinutes; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
}
