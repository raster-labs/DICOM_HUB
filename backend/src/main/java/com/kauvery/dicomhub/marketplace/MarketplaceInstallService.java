package com.kauvery.dicomhub.marketplace;

import com.kauvery.dicomhub.audit.AuditService;
import com.kauvery.dicomhub.domain.entity.CleanupPolicy;
import com.kauvery.dicomhub.domain.entity.DeidProfile;
import com.kauvery.dicomhub.domain.entity.PacsDestination;
import com.kauvery.dicomhub.domain.entity.RoutingRule;
import com.kauvery.dicomhub.domain.entity.VendorCatalogTemplate;
import com.kauvery.dicomhub.domain.entity.VendorConfig;
import com.kauvery.dicomhub.domain.repository.CleanupPolicyRepository;
import com.kauvery.dicomhub.domain.repository.DeidProfileRepository;
import com.kauvery.dicomhub.domain.repository.PacsDestinationRepository;
import com.kauvery.dicomhub.domain.repository.RoutingRuleRepository;
import com.kauvery.dicomhub.domain.repository.VendorCatalogTemplateRepository;
import com.kauvery.dicomhub.domain.repository.VendorConfigRepository;
import com.kauvery.dicomhub.vendor.VendorHttpAuthFactory;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Feature #5: Self-Service AI Vendor Marketplace Atomic Installer.
 * Provisions VendorConfig (strictly starting in Shadow Mode!), RoutingRule, DeidProfile link,
 * and independent VENDOR_WORKING_COPY CleanupPolicy in one atomic site-scoped transaction.
 */
@Service
public class MarketplaceInstallService {

    private final VendorCatalogTemplateRepository templateRepository;
    private final VendorConfigRepository vendorConfigRepository;
    private final DeidProfileRepository deidProfileRepository;
    private final PacsDestinationRepository pacsDestinationRepository;
    private final RoutingRuleRepository routingRuleRepository;
    private final CleanupPolicyRepository cleanupPolicyRepository;
    private final VendorHttpAuthFactory authFactory;
    private final AuditService auditService;

    public MarketplaceInstallService(
            VendorCatalogTemplateRepository templateRepository,
            VendorConfigRepository vendorConfigRepository,
            DeidProfileRepository deidProfileRepository,
            PacsDestinationRepository pacsDestinationRepository,
            RoutingRuleRepository routingRuleRepository,
            CleanupPolicyRepository cleanupPolicyRepository,
            VendorHttpAuthFactory authFactory,
            AuditService auditService) {
        this.templateRepository = templateRepository;
        this.vendorConfigRepository = vendorConfigRepository;
        this.deidProfileRepository = deidProfileRepository;
        this.pacsDestinationRepository = pacsDestinationRepository;
        this.routingRuleRepository = routingRuleRepository;
        this.cleanupPolicyRepository = cleanupPolicyRepository;
        this.authFactory = authFactory;
        this.auditService = auditService;
    }

    public record MarketplaceTemplateViewDto(
            UUID id,
            String templateCode,
            String vendorName,
            String useCaseName,
            String modality,
            String bodyPart,
            String studyDescriptionPattern,
            String connectorType,
            String outboundImageFormat,
            String returnDeliveryMode,
            String defaultApiUrl,
            String defaultAuthType,
            String defaultModelName,
            String regulatoryBadge,
            int slaMinutes,
            String description,
            boolean installedInSite
    ) {}

    public record MarketplaceInstallOutcomeDto(
            boolean installed,
            String templateCode,
            UUID vendorId,
            String vendorCode,
            UUID routingRuleId,
            UUID cleanupPolicyId,
            boolean shadowMode,
            String message
    ) {}

    public List<MarketplaceTemplateViewDto> listTemplatesForSite(UUID siteId) {
        Set<String> existingCodes = vendorConfigRepository.findBySiteIdOrderByVendorCodeAsc(siteId).stream()
                .map(v -> v.getVendorCode() != null ? v.getVendorCode().toUpperCase(Locale.ROOT) : "")
                .collect(Collectors.toSet());

        List<MarketplaceTemplateViewDto> out = new ArrayList<>();
        for (VendorCatalogTemplate t : templateRepository.findByActiveTrueOrderByTemplateCodeAsc()) {
            boolean installed = existingCodes.stream()
                    .anyMatch(c -> c.equals(t.getTemplateCode().toUpperCase(Locale.ROOT))
                            || c.startsWith("MKT-" + t.getTemplateCode().toUpperCase(Locale.ROOT)));
            out.add(new MarketplaceTemplateViewDto(
                    t.getId(),
                    t.getTemplateCode(),
                    t.getVendorName(),
                    t.getUseCaseName(),
                    t.getModality(),
                    t.getBodyPart(),
                    t.getStudyDescriptionPattern(),
                    t.getConnectorType(),
                    t.getOutboundImageFormat(),
                    t.getReturnDeliveryMode(),
                    t.getDefaultApiUrl(),
                    t.getDefaultAuthType(),
                    t.getDefaultModelName(),
                    t.getRegulatoryBadge(),
                    t.getSlaMinutes(),
                    t.getDescription(),
                    installed));
        }
        return out;
    }

    @Transactional
    public MarketplaceInstallOutcomeDto installTemplateToSite(
            UUID siteId,
            String templateCode,
            String customApiUrl,
            String customApiKey,
            Boolean createRoutingRule,
            String actorUsername,
            String actorRole) {

        VendorCatalogTemplate tmpl = templateRepository.findByTemplateCode(templateCode)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Unknown Marketplace templateCode: " + templateCode));

        DeidProfile defaultProfile = deidProfileRepository.findBySiteIdOrderByProfileCodeAsc(siteId).stream()
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                        "Site has no active DeidProfile configured"));

        UUID defaultPacsId = pacsDestinationRepository.findBySiteIdOrderByDestinationNameAsc(siteId).stream()
                .filter(PacsDestination::isDefaultForSite)
                .map(PacsDestination::getId)
                .findFirst()
                .orElse(null);

        String vendorCode = "MKT-" + tmpl.getTemplateCode() + "-" + UUID.randomUUID().toString().substring(0, 4).toUpperCase(Locale.ROOT);
        String aeBase = tmpl.getTemplateCode().replaceAll("[^A-Za-z0-9_]", "_");
        String aeTitle = aeBase.length() > 16 ? aeBase.substring(0, 16) : aeBase;

        VendorConfig vendor = new VendorConfig();
        vendor.setId(UUID.randomUUID());
        vendor.setSiteId(siteId);
        vendor.setVendorCode(vendorCode);
        vendor.setVendorName(tmpl.getVendorName());
        vendor.setAgentName(tmpl.getVendorName());
        vendor.setUseCaseName(tmpl.getUseCaseName());
        vendor.setConnectorType(tmpl.getConnectorType());
        vendor.setDestinationType("DICOM_UPLOADER");
        vendor.setDestinationAeTitle(aeTitle);
        vendor.setDestinationHost("10.10.40.20");
        vendor.setDestinationPort(11115);
        vendor.setApiBaseUrl((customApiUrl != null && !customApiUrl.isBlank()) ? customApiUrl.trim() : tmpl.getDefaultApiUrl());
        vendor.setAuthType(tmpl.getDefaultAuthType());
        if (customApiKey != null && !customApiKey.isBlank()) {
            vendor.setApiKeySecret(authFactory.encryptSecretIfPlaintext(customApiKey.trim()));
        }
        vendor.setAiModelName(tmpl.getDefaultModelName());
        vendor.setExecutionMode("MOCK_OR_LIVE_FALLBACK");
        vendor.setOutboundImageFormat(tmpl.getOutboundImageFormat());
        vendor.setReturnDeliveryMode(tmpl.getReturnDeliveryMode());
        vendor.setModality(tmpl.getModality());
        vendor.setStudyDescriptions(tmpl.getStudyDescriptionPattern());
        vendor.setDeidProfileId(defaultProfile.getId());
        vendor.setPacsDestinationId(defaultPacsId);
        vendor.setSlaTurnaroundMinutes(tmpl.getSlaMinutes());
        vendor.setMaxRetryAttempts(5);
        // Clinical Safety Invariant: Marketplace installations ALWAYS start in Shadow Mode!
        vendor.setShadowMode(true);
        vendor.setActive(true);
        vendor.setCreatedAt(OffsetDateTime.now());
        vendor = vendorConfigRepository.save(vendor);

        UUID routingRuleId = null;
        if (createRoutingRule == null || createRoutingRule) {
            RoutingRule rule = new RoutingRule();
            rule.setId(UUID.randomUUID());
            rule.setSiteId(siteId);
            rule.setRuleName("Marketplace Shadow Rule: " + tmpl.getVendorName());
            rule.setPriorityOrder(50);
            rule.setModality(tmpl.getModality());
            rule.setBodyPartPattern(tmpl.getBodyPart());
            rule.setStudyDescriptionPattern(tmpl.getStudyDescriptionPattern());
            rule.setMatchOperator("CONTAINS");
            rule.setVendorId(vendor.getId());
            rule.setMaxSliceThicknessMm(5.0);
            rule.setAllowMultiVendor(true);
            rule.setActive(true);
            rule = routingRuleRepository.save(rule);
            routingRuleId = rule.getId();
        }

        CleanupPolicy policy = new CleanupPolicy();
        policy.setId(UUID.randomUUID());
        policy.setSiteId(siteId);
        policy.setVendorId(vendor.getId());
        policy.setTargetCategory("VENDOR_WORKING_COPY");
        policy.setRetentionHoursAfterUpload(24);
        policy.setRetentionHoursAfterReturn(12);
        policy.setScheduleCron("0 0 * * * *");
        policy.setDryRunOnly(false);
        policy.setLegalHoldActive(false);
        policy.setActive(true);
        policy = cleanupPolicyRepository.save(policy);

        auditService.recordWithSetting(
                siteId,
                actorUsername,
                actorRole,
                "CONFIG_CHANGE",
                "MARKETPLACE_VENDOR_INSTALLED",
                "VendorConfig",
                vendor.getId().toString(),
                "SUCCESS",
                "Installed Marketplace template " + tmpl.getTemplateCode() + " in SHADOW MODE",
                "{\"templateCode\":\"" + tmpl.getTemplateCode()
                        + "\",\"vendorCode\":\"" + vendor.getVendorCode()
                        + "\",\"shadowMode\":true,\"regulatoryBadge\":\"" + tmpl.getRegulatoryBadge() + "\"}");

        return new MarketplaceInstallOutcomeDto(
                true,
                tmpl.getTemplateCode(),
                vendor.getId(),
                vendor.getVendorCode(),
                routingRuleId,
                policy.getId(),
                true,
                "Installed '" + tmpl.getVendorName() + "' (" + tmpl.getRegulatoryBadge()
                        + ") safely in SHADOW MODE with linked PS3.15 De-ID Profile, Routing Rule & Working-Copy Cleanup Policy.");
    }
}
