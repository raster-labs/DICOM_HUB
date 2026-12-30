package com.kauvery.dicomhub.llm;

import com.kauvery.dicomhub.api.CommandCentreController;
import com.kauvery.dicomhub.audit.AuditService;
import com.kauvery.dicomhub.config.HubProperties;
import com.kauvery.dicomhub.domain.entity.HubUser;
import com.kauvery.dicomhub.domain.entity.LlmApprovedModel;
import com.kauvery.dicomhub.domain.repository.LlmApprovedModelRepository;
import com.kauvery.dicomhub.llm.spi.LlmConnectorSpi.LlmInferenceResponse;
import com.kauvery.dicomhub.vendor.VendorHttpAuthFactory;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Feature #9: Multi-Provider Multimodal Vision LLM management & sandbox invocation endpoints
 * (Strangler controller alongside CommandCentreController without path overlap).
 */
@RestController
@RequestMapping("/api/v1/llm/models")
@CrossOrigin(originPatterns = "*", allowCredentials = "true")
public class LlmVisionController {

    private final HubProperties hubProperties;
    private final LlmApprovedModelRepository modelRepository;
    private final LlmPromptGatewayService llmGatewayService;
    private final VendorHttpAuthFactory authFactory;
    private final CommandCentreController commandCentreController;
    private final AuditService auditService;

    public LlmVisionController(
            HubProperties hubProperties,
            LlmApprovedModelRepository modelRepository,
            LlmPromptGatewayService llmGatewayService,
            VendorHttpAuthFactory authFactory,
            CommandCentreController commandCentreController,
            AuditService auditService) {
        this.hubProperties = hubProperties;
        this.modelRepository = modelRepository;
        this.llmGatewayService = llmGatewayService;
        this.authFactory = authFactory;
        this.commandCentreController = commandCentreController;
        this.auditService = auditService;
    }

    public record UpdateLlmModelRequestDto(
            String providerName,
            String providerType,
            String modelIdentifier,
            String pinnedVersion,
            String apiEndpointUrl,
            String apiKey,
            Integer maxSlicesPerRequest,
            Double temperature,
            Boolean indiaRegionHosted,
            Boolean approvedByRadiology,
            Boolean approvedByLegal,
            Boolean active
    ) {}

    public record InvokeDraftRequestDto(String promptText) {}

    @PutMapping("/{modelId}")
    public LlmApprovedModel updateLlmModel(
            @PathVariable UUID modelId,
            @RequestParam(required = false) UUID siteId,
            @RequestBody UpdateLlmModelRequestDto req) {

        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser actor = commandCentreController.resolveActingUser(sid);
        LlmApprovedModel model = modelRepository.findById(modelId)
                .filter(m -> m.getSiteId().equals(sid))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "LLM model not found for site"));

        if (req.providerName() != null && !req.providerName().isBlank()) model.setProviderName(req.providerName().trim());
        if (req.providerType() != null && !req.providerType().isBlank()) model.setProviderType(req.providerType().trim().toUpperCase());
        if (req.modelIdentifier() != null && !req.modelIdentifier().isBlank()) model.setModelIdentifier(req.modelIdentifier().trim());
        if (req.pinnedVersion() != null && !req.pinnedVersion().isBlank()) model.setPinnedVersion(req.pinnedVersion().trim());
        if (req.apiEndpointUrl() != null) model.setApiEndpointUrl(req.apiEndpointUrl().trim());
        if (req.apiKey() != null && !req.apiKey().isBlank()) {
            model.setApiKeyEnc(authFactory.encryptSecretIfPlaintext(req.apiKey().trim()));
        }
        if (req.maxSlicesPerRequest() != null && req.maxSlicesPerRequest() > 0) {
            model.setMaxSlicesPerRequest(req.maxSlicesPerRequest());
        }
        if (req.temperature() != null) {
            model.setTemperature(req.temperature());
        }
        if (req.indiaRegionHosted() != null) model.setIndiaRegionHosted(req.indiaRegionHosted());
        if (req.approvedByRadiology() != null) model.setApprovedByRadiology(req.approvedByRadiology());
        if (req.approvedByLegal() != null) model.setApprovedByLegal(req.approvedByLegal());
        if (req.active() != null) model.setActive(req.active());

        LlmApprovedModel saved = modelRepository.save(model);
        auditService.record(
                sid, actor.getUsername(), actor.getUserRole(), "CONFIG_CHANGE",
                "LLM_MODEL_UPDATED", "LlmApprovedModel", saved.getId().toString(),
                "SUCCESS", "{\"providerType\":\"" + saved.getProviderType() + "\",\"model\":\"" + saved.getModelIdentifier() + "\"}");
        return saved;
    }

    @PostMapping("/{modelId}/invoke-draft")
    public Map<String, Object> testInvokeMultimodalDraft(
            @PathVariable UUID modelId,
            @RequestParam(required = false) UUID siteId,
            @RequestBody InvokeDraftRequestDto req) {

        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        LlmApprovedModel model = modelRepository.findById(modelId)
                .filter(m -> m.getSiteId().equals(sid))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "LLM model not found for site"));

        String prompt = (req != null && req.promptText() != null && !req.promptText().isBlank())
                ? req.promptText()
                : "Analyze de-identified radiology image for acute clinical findings. Return structured JSON.";
        LlmInferenceResponse resp = llmGatewayService.invokeMultimodalDraftAssist(model, null, prompt, List.of(), List.of());

        return Map.of(
                "accepted", resp.valid(),
                "modelIdentifier", resp.modelIdentifier(),
                "modelVersion", resp.pinnedVersion(),
                "draftSeriesLabel", LlmPromptGatewayService.formatLlmDraftSeriesLabel(resp.modelIdentifier(), resp.pinnedVersion()),
                "findingsJson", resp.rawJsonReply() != null ? resp.rawJsonReply() : "",
                "rejectionReason", resp.validationError() != null ? resp.validationError() : "");
    }
}
