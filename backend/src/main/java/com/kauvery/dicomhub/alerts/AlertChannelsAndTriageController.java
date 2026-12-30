package com.kauvery.dicomhub.alerts;

import com.kauvery.dicomhub.alerts.SlaAndStatTriageService.StatTriageItemDto;
import com.kauvery.dicomhub.api.CommandCentreController;
import com.kauvery.dicomhub.audit.AuditService;
import com.kauvery.dicomhub.config.HubProperties;
import com.kauvery.dicomhub.domain.entity.AlertDeliveryLog;
import com.kauvery.dicomhub.domain.entity.AlertNotificationChannel;
import com.kauvery.dicomhub.domain.entity.HubUser;
import com.kauvery.dicomhub.domain.repository.AlertDeliveryLogRepository;
import com.kauvery.dicomhub.domain.repository.AlertNotificationChannelRepository;
import com.kauvery.dicomhub.vendor.VendorHttpAuthFactory;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Features #13 & #14: External Alerting Channels & Critical (STAT) Triage Escalation REST API.
 */
@RestController
@RequestMapping("/api/v1")
@CrossOrigin(originPatterns = "*", allowCredentials = "true")
public class AlertChannelsAndTriageController {

    private final HubProperties hubProperties;
    private final AlertNotificationChannelRepository channelRepository;
    private final AlertDeliveryLogRepository deliveryLogRepository;
    private final AlertNotificationDispatcher alertDispatcher;
    private final SlaAndStatTriageService statTriageService;
    private final VendorHttpAuthFactory authFactory;
    private final CommandCentreController commandCentreController;
    private final AuditService auditService;

    public AlertChannelsAndTriageController(
            HubProperties hubProperties,
            AlertNotificationChannelRepository channelRepository,
            AlertDeliveryLogRepository deliveryLogRepository,
            AlertNotificationDispatcher alertDispatcher,
            SlaAndStatTriageService statTriageService,
            VendorHttpAuthFactory authFactory,
            CommandCentreController commandCentreController,
            AuditService auditService) {
        this.hubProperties = hubProperties;
        this.channelRepository = channelRepository;
        this.deliveryLogRepository = deliveryLogRepository;
        this.alertDispatcher = alertDispatcher;
        this.statTriageService = statTriageService;
        this.authFactory = authFactory;
        this.commandCentreController = commandCentreController;
        this.auditService = auditService;
    }

    public record AlertChannelRequestDto(
            String channelName,
            String channelType,
            String targetEndpoint,
            String authSecret,
            String smtpHost,
            Integer smtpPort,
            String smtpUsername,
            String smtpFrom,
            String recipients,
            String triggerEvents,
            Boolean active
    ) {}

    public record AcknowledgeStatRequestDto(String note) {}

    @GetMapping("/alerts/channels")
    public List<AlertNotificationChannel> listChannels(@RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        return channelRepository.findBySiteIdOrderByCreatedAtDesc(sid);
    }

    @PostMapping("/alerts/channels")
    public AlertNotificationChannel createChannel(
            @RequestParam(required = false) UUID siteId,
            @RequestBody AlertChannelRequestDto req) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser actor = commandCentreController.resolveActingUser(sid);
        if (req == null || req.channelName() == null || req.channelName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "channelName is required");
        }

        AlertNotificationChannel ch = new AlertNotificationChannel();
        ch.setId(UUID.randomUUID());
        ch.setSiteId(sid);
        applyChannelFields(ch, req);
        ch.setCreatedAt(OffsetDateTime.now());
        AlertNotificationChannel saved = channelRepository.save(ch);

        auditService.record(
                sid, actor.getUsername(), actor.getUserRole(), "CONFIG_CHANGE",
                "ALERT_CHANNEL_CREATED", "AlertNotificationChannel", saved.getId().toString(),
                "SUCCESS", "{\"channelName\":\"" + saved.getChannelName() + "\",\"type\":\"" + saved.getChannelType() + "\"}");
        return saved;
    }

    @PutMapping("/alerts/channels/{channelId}")
    public AlertNotificationChannel updateChannel(
            @PathVariable UUID channelId,
            @RequestParam(required = false) UUID siteId,
            @RequestBody AlertChannelRequestDto req) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser actor = commandCentreController.resolveActingUser(sid);
        AlertNotificationChannel ch = channelRepository.findById(channelId)
                .filter(c -> c.getSiteId().equals(sid))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Alert channel not found for site"));
        applyChannelFields(ch, req);
        AlertNotificationChannel saved = channelRepository.save(ch);

        auditService.record(
                sid, actor.getUsername(), actor.getUserRole(), "CONFIG_CHANGE",
                "ALERT_CHANNEL_UPDATED", "AlertNotificationChannel", saved.getId().toString(),
                "SUCCESS", "{\"channelName\":\"" + saved.getChannelName() + "\",\"active\":" + saved.isActive() + "}");
        return saved;
    }

    @DeleteMapping("/alerts/channels/{channelId}")
    public Map<String, Object> deleteChannel(
            @PathVariable UUID channelId,
            @RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser actor = commandCentreController.resolveActingUser(sid);
        AlertNotificationChannel ch = channelRepository.findById(channelId)
                .filter(c -> c.getSiteId().equals(sid))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Alert channel not found for site"));
        channelRepository.delete(ch);

        auditService.record(
                sid, actor.getUsername(), actor.getUserRole(), "CONFIG_CHANGE",
                "ALERT_CHANNEL_DELETED", "AlertNotificationChannel", channelId.toString(),
                "SUCCESS", "{\"channelName\":\"" + ch.getChannelName() + "\"}");
        return Map.of("deleted", true, "channelId", channelId);
    }

    @PostMapping("/alerts/channels/{channelId}/test")
    public AlertDeliveryLog sendTestAlert(
            @PathVariable UUID channelId,
            @RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser actor = commandCentreController.resolveActingUser(sid);
        AlertNotificationChannel ch = channelRepository.findById(channelId)
                .filter(c -> c.getSiteId().equals(sid))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Alert channel not found for site"));
        return alertDispatcher.sendTestAlert(ch, actor.getUsername());
    }

    @GetMapping("/alerts/delivery-logs")
    public List<AlertDeliveryLog> listDeliveryLogs(@RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        return deliveryLogRepository.findTop100BySiteIdOrderBySentAtDesc(sid);
    }

    @GetMapping("/triage/stat-queue")
    public List<StatTriageItemDto> getStatTriageQueue(@RequestParam(required = false) UUID siteId) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        return statTriageService.getActiveTriageQueue(sid);
    }

    @PostMapping("/results/{resultId}/acknowledge-stat")
    public StatTriageItemDto acknowledgeStatFinding(
            @PathVariable UUID resultId,
            @RequestParam(required = false) UUID siteId,
            @RequestBody(required = false) AcknowledgeStatRequestDto req) {
        UUID sid = siteId != null ? siteId : hubProperties.defaultSiteId();
        HubUser actor = commandCentreController.resolveActingUser(sid);
        return statTriageService.acknowledgeStatResult(
                sid, resultId, actor.getUsername(), actor.getUserRole(), req != null ? req.note() : null);
    }

    private void applyChannelFields(AlertNotificationChannel ch, AlertChannelRequestDto req) {
        if (req.channelName() != null && !req.channelName().isBlank()) ch.setChannelName(req.channelName().trim());
        if (req.channelType() != null && !req.channelType().isBlank()) ch.setChannelType(req.channelType().trim().toUpperCase());
        if (req.targetEndpoint() != null) ch.setTargetEndpoint(req.targetEndpoint().trim());
        if (req.authSecret() != null && !req.authSecret().isBlank()) {
            ch.setAuthSecretEnc(authFactory.encryptSecretIfPlaintext(req.authSecret().trim()));
        }
        if (req.smtpHost() != null) ch.setSmtpHost(req.smtpHost().trim());
        if (req.smtpPort() != null && req.smtpPort() > 0) ch.setSmtpPort(req.smtpPort());
        if (req.smtpUsername() != null) ch.setSmtpUsername(req.smtpUsername().trim());
        if (req.smtpFrom() != null) ch.setSmtpFrom(req.smtpFrom().trim());
        if (req.recipients() != null) ch.setRecipients(req.recipients().trim());
        if (req.triggerEvents() != null && !req.triggerEvents().isBlank()) {
            ch.setTriggerEvents(req.triggerEvents().trim());
        } else if (ch.getTriggerEvents() == null || ch.getTriggerEvents().isBlank()) {
            ch.setTriggerEvents("STAT_FINDING_DETECTED,SLA_BREACHED,DEIDENTIFICATION_FAILED,JOB_FAILED");
        }
        if (req.active() != null) ch.setActive(req.active());
    }
}
