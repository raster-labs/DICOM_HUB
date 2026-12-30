package com.kauvery.dicomhub.governance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.audit.AuditService;
import com.kauvery.dicomhub.domain.entity.AuditEvent;
import com.kauvery.dicomhub.domain.repository.AuditEventRepository;
import com.kauvery.dicomhub.security.PseudonymCryptoService;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Feature #15: Cryptographic SHA-256 Audit Chain Verifier & Signed Tamper-Evident Bundle Exporter.
 */
@Service
public class AuditIntegrityAndExportService {

    private final AuditEventRepository auditEventRepository;
    private final PseudonymCryptoService cryptoService;
    private final ObjectMapper objectMapper;

    public AuditIntegrityAndExportService(
            AuditEventRepository auditEventRepository,
            PseudonymCryptoService cryptoService,
            ObjectMapper objectMapper) {
        this.auditEventRepository = auditEventRepository;
        this.cryptoService = cryptoService;
        this.objectMapper = objectMapper;
    }

    public record HashChainVerificationDto(
            UUID siteId,
            boolean valid,
            int checkedCount,
            int legacyUnhashedCount,
            UUID brokenEventId,
            String lastVerifiedHash,
            String message
    ) {}

    public record SignedAuditBundleDto(
            byte[] content,
            String contentType,
            String fileName,
            String bundleSha256,
            boolean chainValid
    ) {}

    public HashChainVerificationDto verifyChain(UUID siteId) {
        List<AuditEvent> events = auditEventRepository.findBySiteIdOrderByCreatedAtAsc(siteId);
        int checked = 0;
        int unhashed = 0;
        String expectedPrev = AuditService.GENESIS_HASH;

        for (AuditEvent ev : events) {
            if (ev.getEventHash() == null || ev.getEventHash().isBlank()) {
                unhashed++;
                continue;
            }
            if (!expectedPrev.equals(ev.getPrevEventHash())) {
                return new HashChainVerificationDto(
                        siteId,
                        false,
                        checked,
                        unhashed,
                        ev.getId(),
                        expectedPrev,
                        "TAMPER DETECTED: Audit chain discontinuity at event " + ev.getId()
                                + " (expected prevHash=" + expectedPrev + ", found=" + ev.getPrevEventHash() + ")");
            }
            String recomputed = AuditService.computeEventHash(expectedPrev, ev);
            if (!recomputed.equalsIgnoreCase(ev.getEventHash())) {
                return new HashChainVerificationDto(
                        siteId,
                        false,
                        checked,
                        unhashed,
                        ev.getId(),
                        expectedPrev,
                        "TAMPER DETECTED: SHA-256 digest mismatch on audit event " + ev.getId()
                                + " (row contents modified after write)");
            }
            expectedPrev = ev.getEventHash();
            checked++;
        }

        return new HashChainVerificationDto(
                siteId,
                true,
                checked,
                unhashed,
                null,
                expectedPrev,
                "Audit SHA-256 hash chain verified intact across " + checked + " chained event(s)"
                        + (unhashed > 0 ? " (" + unhashed + " pre-V21 legacy event(s))." : "."));
    }

    public SignedAuditBundleDto exportSignedBundle(UUID siteId, String format) throws Exception {
        HashChainVerificationDto verification = verifyChain(siteId);
        List<AuditEvent> events = auditEventRepository.findBySiteIdOrderByCreatedAtAsc(siteId);

        byte[] payload;
        String contentType;
        String ext;

        if ("json".equalsIgnoreCase(format)) {
            Map<String, Object> bundle = new LinkedHashMap<>();
            bundle.put("siteId", siteId);
            bundle.put("exportedAt", OffsetDateTime.now().toString());
            bundle.put("chainVerification", verification);
            bundle.put("eventCount", events.size());
            bundle.put("events", events);
            payload = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(bundle);
            contentType = "application/json";
            ext = "json";
        } else {
            StringBuilder csv = new StringBuilder();
            csv.append("created_at,id,actor_username,actor_role,category,action,entity_type,entity_id,outcome,prev_event_hash,event_hash,details_json\n");
            for (AuditEvent e : events) {
                csv.append(e.getCreatedAt()).append(',')
                        .append(e.getId()).append(',')
                        .append(csvEscape(e.getActorUsername())).append(',')
                        .append(csvEscape(e.getActorRole())).append(',')
                        .append(csvEscape(e.getEventCategory())).append(',')
                        .append(csvEscape(e.getAction())).append(',')
                        .append(csvEscape(e.getEntityType())).append(',')
                        .append(csvEscape(e.getEntityId())).append(',')
                        .append(csvEscape(e.getOutcome())).append(',')
                        .append(csvEscape(e.getPrevEventHash())).append(',')
                        .append(csvEscape(e.getEventHash())).append(',')
                        .append(csvEscape(e.getDetailsJson())).append('\n');
            }
            payload = csv.toString().getBytes(StandardCharsets.UTF_8);
            contentType = "text/csv";
            ext = "csv";
        }

        String sha256 = cryptoService.sha256Hex(payload);
        return new SignedAuditBundleDto(
                payload,
                contentType,
                "dicomhub-audit-chain-" + siteId.toString().substring(0, 8) + "." + ext,
                sha256,
                verification.valid());
    }

    private static String csvEscape(String s) {
        if (s == null) return "";
        String clean = s.replace("\"", "\"\"").replace("\r", " ").replace("\n", " ");
        return clean.contains(",") ? "\"" + clean + "\"" : clean;
    }
}
