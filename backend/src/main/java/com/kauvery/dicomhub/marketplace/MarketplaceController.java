package com.kauvery.dicomhub.marketplace;

import com.kauvery.dicomhub.api.CommandCentreController;
import com.kauvery.dicomhub.config.HubProperties;
import com.kauvery.dicomhub.domain.entity.HubUser;
import com.kauvery.dicomhub.marketplace.MarketplaceInstallService.MarketplaceInstallOutcomeDto;
import com.kauvery.dicomhub.marketplace.MarketplaceInstallService.MarketplaceTemplateViewDto;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Feature #5: Self-Service AI Vendor Marketplace REST API (/api/v1/marketplace/**).
 */
@RestController
@RequestMapping("/api/v1/marketplace")
@CrossOrigin(originPatterns = "*", allowCredentials = "true")
public class MarketplaceController {

    private final HubProperties hubProperties;
    private final MarketplaceInstallService installService;
    private final CommandCentreController commandCentreController;

    public MarketplaceController(
            HubProperties hubProperties,
            MarketplaceInstallService installService,
            CommandCentreController commandCentreController) {
        this.hubProperties = hubProperties;
        this.installService = installService;
        this.commandCentreController = commandCentreController;
    }

    public record InstallTemplateRequestDto(String apiBaseUrl, String apiKey, Boolean createRoutingRule) {}

    @GetMapping("/templates")
    public List<MarketplaceTemplateViewDto> listTemplates(@RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        return installService.listTemplatesForSite(sid);
    }

    @PostMapping("/templates/{templateCode}/install")
    public MarketplaceInstallOutcomeDto installTemplate(
            @PathVariable String templateCode,
            @RequestParam(required = false) UUID siteId,
            @RequestBody(required = false) InstallTemplateRequestDto req) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser actor = commandCentreController.enforceDicomConfigAccess(
                sid, "CREATE", "Marketplace Install: " + templateCode, "VendorConfig", templateCode);
        return installService.installTemplateToSite(
                sid,
                templateCode,
                req != null ? req.apiBaseUrl() : null,
                req != null ? req.apiKey() : null,
                req != null ? req.createRoutingRule() : Boolean.TRUE,
                actor.getUsername(),
                actor.getUserRole());
    }
}
