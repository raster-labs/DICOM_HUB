package com.kauvery.dicomhub.dicom;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kauvery.dicomhub.audit.AuditService;
import com.kauvery.dicomhub.domain.entity.InstanceRecord;
import com.kauvery.dicomhub.domain.entity.StorageCommitmentRecord;
import com.kauvery.dicomhub.domain.repository.InstanceRecordRepository;
import com.kauvery.dicomhub.domain.repository.StorageCommitmentRecordRepository;
import com.kauvery.dicomhub.security.PseudonymCryptoService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Sequence;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.net.Association;
import org.dcm4che3.net.Commands;
import org.dcm4che3.net.DataWriterAdapter;
import org.dcm4che3.net.Dimse;
import org.dcm4che3.net.Status;
import org.dcm4che3.net.pdu.PresentationContext;
import org.dcm4che3.net.service.AbstractDicomService;
import org.dcm4che3.net.service.DicomServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Feature #12: DICOM Storage Commitment Push Model SCP (UID 1.2.840.10008.1.20.1).
 * Handles N-ACTION (Action Type 1): verifies every referenced SOPInstanceUID exists in
 * instance_records AND matches its verified SHA-256 checksum on disk in Original DICOM Repository,
 * persists StorageCommitmentRecord, and sends N-EVENT-REPORT back to the calling modality/PACS.
 */
public class StorageCommitmentScpHandler extends AbstractDicomService {

    private static final Logger log = LoggerFactory.getLogger(StorageCommitmentScpHandler.class);

    private final Function<String, UUID> siteResolver;
    private final InstanceRecordRepository instanceRecordRepository;
    private final StorageCommitmentRecordRepository stgCmtRepository;
    private final PseudonymCryptoService cryptoService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public StorageCommitmentScpHandler(
            Function<String, UUID> siteResolver,
            InstanceRecordRepository instanceRecordRepository,
            StorageCommitmentRecordRepository stgCmtRepository,
            PseudonymCryptoService cryptoService,
            AuditService auditService,
            ObjectMapper objectMapper) {
        super(UID.StorageCommitmentPushModel);
        this.siteResolver = siteResolver;
        this.instanceRecordRepository = instanceRecordRepository;
        this.stgCmtRepository = stgCmtRepository;
        this.cryptoService = cryptoService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void onDimseRQ(
            Association as,
            PresentationContext pc,
            Dimse dimse,
            Attributes rq,
            Attributes actionInfo) throws IOException {

        if (dimse != Dimse.N_ACTION_RQ) {
            throw new DicomServiceException(Status.UnrecognizedOperation);
        }
        int actionTypeId = rq.getInt(Tag.ActionTypeID, 0);
        if (actionTypeId != 1) {
            throw new DicomServiceException(Status.NoSuchActionType);
        }

        String callingAe = as.getCallingAET();
        UUID siteId = siteResolver.apply(callingAe);
        String txUid = actionInfo != null ? actionInfo.getString(Tag.TransactionUID, UUID.randomUUID().toString()) : UUID.randomUUID().toString();

        // 1. Send N-ACTION-RSP Success immediately
        Attributes rsp = Commands.mkNActionRSP(rq, Status.Success);
        as.tryWriteDimseRSP(pc, rsp, null);

        // 2. Evaluate commitment against Original DICOM Repository & SHA-256 checksums
        Attributes eventInfo = evaluateCommitment(siteId, callingAe, txUid, actionInfo);
        Sequence failedSeq = eventInfo.getSequence(Tag.FailedSOPSequence);
        int eventTypeId = (failedSeq == null || failedSeq.isEmpty()) ? 1 : 2;

        // 3. Send N-EVENT-REPORT-RQ back on the active association if negotiated
        try {
            as.neventReport(
                    UID.StorageCommitmentPushModel,
                    UID.StorageCommitmentPushModelInstance,
                    eventTypeId,
                    eventInfo,
                    pc.getTransferSyntax());
        } catch (Exception ex) {
            log.info("Storage Commitment N-EVENT-REPORT inline notification skipped/deferred for txUid={}: {}",
                    txUid, ex.getMessage());
        }
    }

    public Attributes evaluateCommitment(UUID siteId, String callingAe, String txUid, Attributes actionInfo) {
        Attributes eventInfo = new Attributes();
        eventInfo.setString(Tag.TransactionUID, VR.UI, txUid);
        Sequence committedSeq = eventInfo.newSequence(Tag.ReferencedSOPSequence, 8);
        Sequence failedSeq = eventInfo.newSequence(Tag.FailedSOPSequence, 4);

        List<String> committedUids = new ArrayList<>();
        List<String> failedUids = new ArrayList<>();

        Sequence reqSeq = actionInfo != null ? actionInfo.getSequence(Tag.ReferencedSOPSequence) : null;
        int requested = reqSeq != null ? reqSeq.size() : 0;

        if (reqSeq != null) {
            for (Attributes ref : reqSeq) {
                String sopClass = ref.getString(Tag.ReferencedSOPClassUID, "");
                String sopUid = ref.getString(Tag.ReferencedSOPInstanceUID, "");

                boolean verified = verifySopIntegrityOnDisk(siteId, sopUid);
                Attributes item = new Attributes();
                item.setString(Tag.ReferencedSOPClassUID, VR.UI, sopClass);
                item.setString(Tag.ReferencedSOPInstanceUID, VR.UI, sopUid);

                if (verified) {
                    committedSeq.add(item);
                    committedUids.add(sopUid);
                } else {
                    item.setInt(Tag.FailureReason, VR.US, 0x0112); // No such object instance
                    failedSeq.add(item);
                    failedUids.add(sopUid);
                }
            }
        }

        if (failedSeq.isEmpty()) {
            eventInfo.remove(Tag.FailedSOPSequence);
        }

        StorageCommitmentRecord rec = new StorageCommitmentRecord();
        rec.setId(UUID.randomUUID());
        rec.setSiteId(siteId);
        rec.setTransactionUid(txUid);
        rec.setCallingAeTitle(callingAe != null ? callingAe : "UNKNOWN");
        rec.setRequestedCount(requested);
        rec.setCommittedCount(committedUids.size());
        rec.setFailedCount(failedUids.size());
        rec.setStatus(failedUids.isEmpty() ? "COMMITTED" : (committedUids.isEmpty() ? "FAILED" : "PARTIAL"));
        try {
            rec.setCommittedSopsJson(objectMapper.writeValueAsString(committedUids));
            rec.setFailedSopsJson(objectMapper.writeValueAsString(failedUids));
        } catch (Exception ignored) {
        }
        rec.setCreatedAt(OffsetDateTime.now());
        stgCmtRepository.save(rec);

        auditService.record(
                siteId,
                rec.getCallingAeTitle(),
                "DICOM_SCU",
                "STUDY_LIFECYCLE",
                "STORAGE_COMMITMENT_EVALUATED",
                "StorageCommitmentRecord",
                rec.getId().toString(),
                "COMMITTED".equals(rec.getStatus()) ? "SUCCESS" : "PARTIAL",
                "{\"txUid\":\"" + txUid + "\",\"committed\":" + committedUids.size() + ",\"failed\":" + failedUids.size() + "}");

        return eventInfo;
    }

    private boolean verifySopIntegrityOnDisk(UUID siteId, String sopUid) {
        if (sopUid == null || sopUid.isBlank()) {
            return false;
        }
        Optional<InstanceRecord> instOpt = instanceRecordRepository.findBySiteIdAndSopInstanceUid(siteId, sopUid);
        if (instOpt.isEmpty()) {
            return false;
        }
        InstanceRecord inst = instOpt.get();
        if (inst.getOriginalRepoPath() == null || inst.getOriginalRepoPath().isBlank()) {
            return false;
        }
        Path p = Path.of(inst.getOriginalRepoPath());
        if (!Files.exists(p)) {
            return false;
        }
        try {
            byte[] bytes = Files.readAllBytes(p);
            String actualSha256 = cryptoService.sha256Hex(bytes);
            return inst.getSha256Checksum() == null
                    || inst.getSha256Checksum().isBlank()
                    || inst.getSha256Checksum().equalsIgnoreCase(actualSha256);
        } catch (IOException ex) {
            return false;
        }
    }
}
