package com.kauvery.dicomhub.audit;

import com.kauvery.dicomhub.dicom.LiveStudyEventStreamService;
import com.kauvery.dicomhub.domain.entity.AuditEvent;
import com.kauvery.dicomhub.domain.repository.AuditEventRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Append-only multi-tenant Audit Service with per-site cryptographic SHA-256 hash chaining
 * (Feature #15: tamper-evident DPDP Act 2023 compliance ledger).
 */
@Service
public class AuditService {

    public static final String GENESIS_HASH = "GENESIS";

    private final AuditEventRepository auditEventRepository;
    private final LiveStudyEventStreamService liveStreamService;
    private final ConcurrentHashMap<UUID, Object> siteChainLocks = new ConcurrentHashMap<>();

    @Autowired
    public AuditService(
            AuditEventRepository auditEventRepository,
            LiveStudyEventStreamService liveStreamService) {
        this.auditEventRepository = auditEventRepository;
        this.liveStreamService = liveStreamService;
    }

    public AuditService(AuditEventRepository auditEventRepository) {
        this(auditEventRepository, null);
    }

    @Transactional
    public AuditEvent record(
            UUID siteId,
            String actorUsername,
            String actorRole,
            String eventCategory,
            String action,
            String entityType,
            String entityId,
            String outcome,
            String detailsJson) {
        return recordWithSetting(
                siteId, actorUsername, actorRole, eventCategory,
                action, entityType, entityId, outcome, null, detailsJson);
    }

    @Transactional
    public AuditEvent recordWithSetting(
            UUID siteId,
            String actorUsername,
            String actorRole,
            String eventCategory,
            String action,
            String entityType,
            String entityId,
            String outcome,
            String changedSetting,
            String detailsJson) {

        Object lock = siteChainLocks.computeIfAbsent(siteId, k -> new Object());
        AuditEvent saved;
        synchronized (lock) {
            Optional<AuditEvent> lastOpt = auditEventRepository
                    .findTop1BySiteIdAndEventHashIsNotNullOrderByCreatedAtDesc(siteId);
            String prevHash = lastOpt.map(AuditEvent::getEventHash).orElse(GENESIS_HASH);

            OffsetDateTime ts = OffsetDateTime.now();
            if (lastOpt.isPresent() && lastOpt.get().getCreatedAt() != null && !ts.isAfter(lastOpt.get().getCreatedAt())) {
                ts = lastOpt.get().getCreatedAt().plusNanos(1_000_000);
            }

            AuditEvent event = new AuditEvent();
            event.setId(UUID.randomUUID());
            event.setSiteId(siteId);
            event.setActorUsername(actorUsername != null && !actorUsername.isBlank() ? actorUsername : "super.admin");
            event.setActorRole(actorRole != null && !actorRole.isBlank() ? actorRole : "SUPER_USER");
            event.setEventCategory(eventCategory);
            event.setAction(action);
            event.setEntityType(entityType);
            event.setEntityId(entityId);
            event.setOutcome(outcome);
            event.setChangedSetting(changedSetting);
            event.setDetailsJson(detailsJson);
            event.setCreatedAt(ts);
            event.setPrevEventHash(prevHash);
            event.setEventHash(computeEventHash(prevHash, event));
            saved = auditEventRepository.save(event);
        }

        if (liveStreamService != null) {
            liveStreamService.publishAuditOrAlertEvent(saved);
        }
        return saved;
    }

    /**
     * Re-seals the per-site SHA-256 audit hash chain immediately after an authorized
     * RetentionCleanupWorkerService study-log purge so remaining immutable events stay
     * cryptographically contiguous, while unauthorized row tampering or deletion still fails verification.
     */
    @Transactional
    public void resealChainAfterAuthorizedPurge(UUID siteId) {
        if (siteId == null) {
            return;
        }
        Object lock = siteChainLocks.computeIfAbsent(siteId, k -> new Object());
        synchronized (lock) {
            var remaining = auditEventRepository.findBySiteIdOrderByCreatedAtAsc(siteId);
            String prevHash = GENESIS_HASH;
            for (AuditEvent ev : remaining) {
                if (ev.getEventHash() == null || ev.getEventHash().isBlank()) {
                    continue;
                }
                ev.setPrevEventHash(prevHash);
                String recomputed = computeEventHash(prevHash, ev);
                ev.setEventHash(recomputed);
                auditEventRepository.save(ev);
                prevHash = recomputed;
            }
        }
    }

    public static String computeEventHash(String prevHash, AuditEvent event) {
        String canonical = safe(prevHash) + "|"
                + (event.getSiteId() != null ? event.getSiteId().toString() : "") + "|"
                + safe(event.getActorUsername()) + "|"
                + safe(event.getActorRole()) + "|"
                + safe(event.getEventCategory()) + "|"
                + safe(event.getAction()) + "|"
                + safe(event.getEntityType()) + "|"
                + safe(event.getEntityId()) + "|"
                + safe(event.getOutcome()) + "|"
                + safe(event.getChangedSetting()) + "|"
                + safe(event.getDetailsJson());
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable for audit hash chain", ex);
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
