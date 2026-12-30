package com.kauvery.dicomhub.llm;

import com.kauvery.dicomhub.audit.AuditService;
import com.kauvery.dicomhub.domain.entity.LlmApprovedModel;
import com.kauvery.dicomhub.domain.entity.LlmPromptTemplate;
import com.kauvery.dicomhub.domain.entity.VendorConfig;
import com.kauvery.dicomhub.domain.entity.VendorDeliveryJob;
import com.kauvery.dicomhub.domain.repository.LlmApprovedModelRepository;
import com.kauvery.dicomhub.domain.repository.LlmPromptTemplateRepository;
import com.kauvery.dicomhub.llm.spi.LlmConnectorSpi;
import com.kauvery.dicomhub.llm.spi.SliceWindowConverter;
import com.kauvery.dicomhub.vendor.VendorHttpAuthFactory;
import com.kauvery.dicomhub.vendor.spi.VendorConnector;
import com.kauvery.dicomhub.vendor.spi.VendorUploadReceipt;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Feature #9: Phase 2 Multi-Provider Multimodal LLM Gateway, Zero-PII Sanitizer, and Reply Validator
 * enforcing BRD Section 6.8 (FR-38 to FR-45) and Acceptance Criterion AC-9 across
 * OpenAI-compatible (xAI Grok, Azure OpenAI, Ollama/vLLM) and Google Gemini Vision adapters.
 */
@Service
public class LlmPromptGatewayService implements LlmConnectorSpi, VendorConnector {

    private static final Pattern FORBIDDEN_PHI_PATTERN = Pattern.compile(
            "(?i)(patient[_\\s-]*name|patient[_\\s-]*id\\s*[:=]|accession[_\\s-]*number\\s*[:=]|"
                    + "birth[_\\s-]*date|aadhaar|mobile|\\+91\\d{10}|KH-PAT-|KAUVERY-REAL-PAT)");

    private final LlmApprovedModelRepository modelRepository;
    private final LlmPromptTemplateRepository templateRepository;
    private final SliceWindowConverter sliceWindowConverter;
    private final OpenAiCompatibleVisionAdapter openAiAdapter;
    private final GeminiVisionAdapter geminiAdapter;
    private final VendorHttpAuthFactory authFactory;
    private final AuditService auditService;

    public LlmPromptGatewayService(
            LlmApprovedModelRepository modelRepository,
            LlmPromptTemplateRepository templateRepository,
            SliceWindowConverter sliceWindowConverter,
            OpenAiCompatibleVisionAdapter openAiAdapter,
            GeminiVisionAdapter geminiAdapter,
            VendorHttpAuthFactory authFactory,
            AuditService auditService) {
        this.modelRepository = modelRepository;
        this.templateRepository = templateRepository;
        this.sliceWindowConverter = sliceWindowConverter;
        this.openAiAdapter = openAiAdapter;
        this.geminiAdapter = geminiAdapter;
        this.authFactory = authFactory;
        this.auditService = auditService;
    }

    public record PromptBuildAndValidateResult(
            boolean approved,
            String sanitizedPrompt,
            String draftSeriesLabel,
            String rejectionReason
    ) {}

    @Override
    public String connectorType() {
        return "LLM_MULTIMODAL";
    }

    public PromptBuildAndValidateResult buildAndValidatePrompt(
            UUID siteId,
            LlmApprovedModel model,
            LlmPromptTemplate template,
            Map<String, String> clinicalVariables,
            List<String> forbiddenRealIdentifiers) {

        if (!model.isActive() || !model.isApprovedByRadiology() || !model.isApprovedByLegal()) {
            return new PromptBuildAndValidateResult(
                    false, null, null,
                    "FR-38 Blocked: LLM model " + model.getModelIdentifier() + " is not approved by Radiology & Legal");
        }

        String rendered = template.getPromptBody();
        for (Map.Entry<String, String> entry : clinicalVariables.entrySet()) {
            rendered = rendered.replace("{{" + entry.getKey() + "}}", entry.getValue() == null ? "" : entry.getValue());
        }

        if (forbiddenRealIdentifiers != null) {
            for (String realId : forbiddenRealIdentifiers) {
                if (realId != null && !realId.isBlank() && rendered.toLowerCase().contains(realId.toLowerCase())) {
                    auditService.record(
                            siteId, "LLM_PROMPT_GATE", "SYSTEM", "DEIDENTIFICATION",
                            "LLM_PROMPT_PII_REJECTED", "LlmPromptTemplate", template.getId().toString(),
                            "BLOCKED", "{\"reason\":\"Real identifier detected in LLM prompt\"}");
                    return new PromptBuildAndValidateResult(
                            false, null, null,
                            "AC-9 Blocked: Real patient/accession identifier leaked into LLM prompt");
                }
            }
        }

        if (FORBIDDEN_PHI_PATTERN.matcher(rendered).find()) {
            return new PromptBuildAndValidateResult(
                    false, null, null,
                    "AC-9 Blocked: Forbidden PHI pattern detected in rendered LLM prompt");
        }

        String label = formatLlmDraftSeriesLabel(model.getModelIdentifier(), model.getPinnedVersion());
        return new PromptBuildAndValidateResult(true, rendered, label, null);
    }

    public LlmInferenceResponse validateLlmReply(
            UUID siteId,
            LlmApprovedModel model,
            String rawJsonReply,
            List<String> forbiddenRealIdentifiers) {

        if (rawJsonReply == null || rawJsonReply.isBlank()) {
            return new LlmInferenceResponse(
                    false, model.getModelIdentifier(), model.getPinnedVersion(),
                    rawJsonReply, "AC-9 Rejected: Empty LLM reply");
        }
        String trimmed = rawJsonReply.trim();
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}") || !trimmed.contains("\"findings\"")) {
            return new LlmInferenceResponse(
                    false, model.getModelIdentifier(), model.getPinnedVersion(),
                    rawJsonReply, "AC-9 / FR-41 Rejected: Malformed JSON reply missing required 'findings' schema key");
        }

        if (forbiddenRealIdentifiers != null) {
            for (String realId : forbiddenRealIdentifiers) {
                if (realId != null && !realId.isBlank() && trimmed.toLowerCase().contains(realId.toLowerCase())) {
                    return new LlmInferenceResponse(
                            false, model.getModelIdentifier(), model.getPinnedVersion(),
                            rawJsonReply, "AC-9 Rejected: Identifier-bearing LLM reply blocked");
                }
            }
        }
        if (FORBIDDEN_PHI_PATTERN.matcher(trimmed).find()) {
            return new LlmInferenceResponse(
                    false, model.getModelIdentifier(), model.getPinnedVersion(),
                    rawJsonReply, "AC-9 Rejected: PHI pattern detected in LLM reply");
        }

        return new LlmInferenceResponse(
                true, model.getModelIdentifier(), model.getPinnedVersion(),
                trimmed, null);
    }

    public static String formatLlmDraftSeriesLabel(String modelIdentifier, String pinnedVersion) {
        return "AI draft (LLM, " + modelIdentifier + " " + pinnedVersion + "), not verified";
    }

    @Override
    public LlmInferenceResponse invokeMultimodalDraftAssist(
            LlmApprovedModel approvedModel,
            LlmPromptTemplate template,
            String sanitizedPromptText,
            List<Path> windowedSliceImages) {
        return invokeMultimodalDraftAssist(approvedModel, template, sanitizedPromptText, windowedSliceImages, List.of());
    }

    public LlmInferenceResponse invokeMultimodalDraftAssist(
            LlmApprovedModel approvedModel,
            LlmPromptTemplate template,
            String sanitizedPromptText,
            List<Path> windowedSliceImages,
            List<String> forbiddenRealIdentifiers) {

        if (approvedModel == null || !approvedModel.isActive()
                || !approvedModel.isApprovedByRadiology() || !approvedModel.isApprovedByLegal()) {
            return new LlmInferenceResponse(
                    false,
                    approvedModel != null ? approvedModel.getModelIdentifier() : "UNKNOWN",
                    approvedModel != null ? approvedModel.getPinnedVersion() : "",
                    null,
                    "FR-38 Blocked: LLM model requires Radiology & Legal approval and active status before inference");
        }

        if (sanitizedPromptText == null || sanitizedPromptText.isBlank()) {
            return new LlmInferenceResponse(
                    false, approvedModel.getModelIdentifier(), approvedModel.getPinnedVersion(),
                    null, "AC-9 Blocked: Prompt text cannot be empty");
        }
        if (FORBIDDEN_PHI_PATTERN.matcher(sanitizedPromptText).find()) {
            return new LlmInferenceResponse(
                    false, approvedModel.getModelIdentifier(), approvedModel.getPinnedVersion(),
                    null, "AC-9 Blocked: Forbidden PHI pattern detected in outbound LLM prompt");
        }
        if (forbiddenRealIdentifiers != null) {
            for (String id : forbiddenRealIdentifiers) {
                if (id != null && !id.isBlank() && sanitizedPromptText.toLowerCase(Locale.ROOT).contains(id.toLowerCase(Locale.ROOT))) {
                    return new LlmInferenceResponse(
                            false, approvedModel.getModelIdentifier(), approvedModel.getPinnedVersion(),
                            null, "AC-9 Blocked: Real patient identifier leaked into outbound LLM prompt");
                }
            }
        }

        String endpoint = approvedModel.getApiEndpointUrl();
        if (endpoint != null && !authFactory.isSimulatedPlaceholderUrl(endpoint)) {
            try {
                String providerType = approvedModel.getProviderType() != null
                        ? approvedModel.getProviderType().trim().toUpperCase(Locale.ROOT)
                        : "OPENAI_COMPATIBLE";
                String rawReply;
                if ("GEMINI_VISION".equals(providerType)
                        || (approvedModel.getProviderName() != null
                                && approvedModel.getProviderName().toLowerCase(Locale.ROOT).contains("gemini"))) {
                    rawReply = geminiAdapter.invokeGeminiVision(approvedModel, sanitizedPromptText, windowedSliceImages);
                } else {
                    rawReply = openAiAdapter.invokeVisionChat(approvedModel, sanitizedPromptText, windowedSliceImages);
                }
                return validateLlmReply(approvedModel.getSiteId(), approvedModel, rawReply, forbiddenRealIdentifiers);
            } catch (Exception ex) {
                return new LlmInferenceResponse(
                        false,
                        approvedModel.getModelIdentifier(),
                        approvedModel.getPinnedVersion(),
                        null,
                        "LLM Provider Invocation Error (" + approvedModel.getProviderType() + "): " + ex.getMessage());
            }
        }

        String syntheticReply = "{\"findings\":[{\"type\":\"calculus_candidate\",\"size_mm\":4.8,\"confidence\":0.89}],"
                + "\"impression_draft\":\"Editable LLM draft assist (" + approvedModel.getModelIdentifier()
                + " " + approvedModel.getPinnedVersion() + "): 4.8 mm calculus candidate. Not verified.\"}";
        return validateLlmReply(approvedModel.getSiteId(), approvedModel, syntheticReply, forbiddenRealIdentifiers);
    }

    @Override
    public VendorUploadReceipt uploadWorkingCopy(
            VendorConfig vendor,
            VendorDeliveryJob job,
            List<Path> deidentifiedDicomFiles,
            String idempotencyKey) {
        List<LlmApprovedModel> approvedModels = modelRepository.findBySiteIdAndActiveTrue(vendor.getSiteId()).stream()
                .filter(m -> m.isApprovedByRadiology() && m.isApprovedByLegal())
                .toList();
        if (approvedModels.isEmpty()) {
            return new VendorUploadReceipt(false, null, 0,
                    "FR-38 Blocked: No active Radiology & Legal approved LLM model registered for site");
        }
        LlmApprovedModel model = approvedModels.getFirst();
        List<LlmPromptTemplate> templates = templateRepository
                .findBySiteIdOrderByTemplateCodeAscTemplateVersionDesc(vendor.getSiteId());
        LlmPromptTemplate template = templates.isEmpty() ? null : templates.getFirst();

        int maxSlices = Math.min(
                model.getMaxSlicesPerRequest() > 0 ? model.getMaxSlicesPerRequest() : 8,
                template != null && template.getMaxSlices() > 0 ? template.getMaxSlices() : 16);

        SliceWindowConverter.WindowedSliceSet sliceSet = sliceWindowConverter.convertKeySlices(
                deidentifiedDicomFiles,
                template != null ? template.getWindowPreset() : "SOFT_TISSUE",
                maxSlices);

        String jobId = "LLM-JOB-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        return new VendorUploadReceipt(
                true,
                jobId,
                sliceSet.selectedSliceCount(),
                "Phase 2 LLM Gateway (" + model.getProviderType() + ") accepted " + sliceSet.selectedSliceCount()
                        + " windowed PNG slice(s) under pinned model "
                        + model.getModelIdentifier() + "@" + model.getPinnedVersion());
    }

    @Override
    public boolean testConnection(VendorConfig vendor) {
        return modelRepository.findBySiteIdAndActiveTrue(vendor.getSiteId()).stream()
                .anyMatch(m -> m.isApprovedByRadiology() && m.isApprovedByLegal());
    }
}
