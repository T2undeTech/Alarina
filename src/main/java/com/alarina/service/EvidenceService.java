package com.alarina.service;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.EvidenceFile;
import com.alarina.model.entity.ReturnRequest;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DisputeStatus;
import com.alarina.model.enums.EvidencePurpose;
import com.alarina.model.enums.ReturnStatus;
import com.alarina.repository.EvidenceFileRepository;
import com.alarina.repository.ReturnRequestRepository;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Evidence upload for the mandated-return report cluster (proof-upload stage).
 * The PURPOSE of each file is derived SERVER-SIDE from who is uploading and
 * what state the return is in — never trusted from the form. Rows are
 * write-once audit records: no party-facing delete or replace.
 *
 * <p>Channels (all mandated-return only):
 * <ul>
 *   <li>Buyer, IN_TRANSIT, not-arrived report live  -> DELIVERY_PROOF</li>
 *   <li>Buyer, IN_TRANSIT, wrong-item report live   -> RETURN_CONTENTS_PROOF</li>
 *   <li>Seller, IN_TRANSIT, wrong-item report live  -> WRONG_ITEM_PROOF</li>
 *   <li>Either party, ACCEPTED, CONTESTED fee state -> FEE_TRANSFER_PROOF</li>
 * </ul>
 *
 * <p>The FEE_TRANSFER_PROOF gate is CONTESTED-ONLY: the fee was marked sent
 * (feeSentAt != null), not yet confirmed, and at least one of the two
 * contested-fee reports exists (seller's won't-confirm or buyer's
 * amount-dispute). A never-sent fee stall is deliberately EXCLUDED — there is
 * no transfer to prove, and feeSentAt == null is already dispositive
 * non-performance (contested vs non-performance distinction).
 */
@Service
public class EvidenceService {

    private static final Logger log = LoggerFactory.getLogger(EvidenceService.class);

    /** Max files one party may attach to one return. */
    private static final int MAX_FILES_PER_PARTY = 5;

    private final EvidenceFileRepository evidenceFileRepository;
    private final ReturnRequestRepository returnRequestRepository;
    private final CloudinaryStorageService storageService;
    private final ReturnService returnService;
    private final DisputeService disputeService;

    public EvidenceService(EvidenceFileRepository evidenceFileRepository,
                           ReturnRequestRepository returnRequestRepository,
                           CloudinaryStorageService storageService,
                           ReturnService returnService,
                           DisputeService disputeService) {
        this.evidenceFileRepository = evidenceFileRepository;
        this.returnRequestRepository = returnRequestRepository;
        this.storageService = storageService;
        this.returnService = returnService;
        this.disputeService = disputeService;
    }

    @Transactional(rollbackFor = Exception.class)
    public EvidenceFile uploadEvidence(Long returnId, User actor,
                                       MultipartFile file, String caption) {
        ReturnRequest rr = returnRequestRepository.findById(returnId)
                .orElseThrow(() -> new EntityValidationException(
                        "Return not found: " + returnId));
        Transaction tx = rr.getTransaction();

        boolean isBuyer = tx.getBuyer().getId().equals(actor.getId());
        boolean isSeller = tx.getSeller().getId().equals(actor.getId());
        if (!isBuyer && !isSeller) {
            throw new AccessDeniedException(
                    "Only the buyer or seller can upload evidence on this return.");
        }
        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Evidence can only be uploaded on a dispute-mandated return.");
        }

        EvidencePurpose purpose = derivePurpose(rr, isBuyer);
        if (purpose == null) {
            throw new InvalidStateException(
                    "There is no open evidence request for you on this return right now. "
                            + "Evidence can be added while a report that concerns you is "
                            + "under review.");
        }

        long already = evidenceFileRepository
                .countByReturnRequestIdAndUploadedById(returnId, actor.getId());
        if (already >= MAX_FILES_PER_PARTY) {
            throw new InvalidStateException(
                    "You have reached the limit of " + MAX_FILES_PER_PARTY
                            + " evidence files on this return.");
        }

        CloudinaryStorageService.StoredFile stored =
                storageService.upload(file, "evidence/return-" + returnId);

        EvidenceFile ev = new EvidenceFile();
        ev.setReturnRequest(rr);
        ev.setUploadedBy(actor);
        ev.setPurpose(purpose);
        ev.setPublicId(stored.publicId());
        ev.setResourceType(stored.resourceType());
        ev.setFormat(stored.format());
        ev.setDetectedMime(stored.detectedMime());
        if (caption != null && !caption.isBlank()) {
            ev.setCaption(caption.trim());
        }
        EvidenceFile saved = evidenceFileRepository.save(ev);

        log.info("Evidence uploaded: evidenceId={}, returnId={}, txId={}, userId={}, purpose={}",
                saved.getId(), returnId, tx.getId(), actor.getId(), purpose);

        return saved;
    }

    /**
     * The single source of "which evidence channel is open for this party
     * right now." Returns null when none is — the caller turns that into a
     * refusal. Wrong-item and not-arrived cannot both be set at one instant
     * (supersession one way, hard refusal the other), so the buyer branch
     * cannot be ambiguous.
     */
    private EvidencePurpose derivePurpose(ReturnRequest rr, boolean isBuyer) {
        if (rr.getStatus() == ReturnStatus.IN_TRANSIT) {
            if (isBuyer && rr.getNotArrivedReportedAt() != null) {
                return EvidencePurpose.DELIVERY_PROOF;
            }
            if (isBuyer && rr.getWrongItemReportedAt() != null) {
                return EvidencePurpose.RETURN_CONTENTS_PROOF;
            }
            if (!isBuyer && rr.getWrongItemReportedAt() != null) {
                return EvidencePurpose.WRONG_ITEM_PROOF;
            }
        }
        if (rr.getStatus() == ReturnStatus.ACCEPTED
                && returnService.sellerOwesReturnFee(rr)
                && rr.getFeeSentAt() != null
                && rr.getFeeConfirmedAt() == null
                && (rr.getFeeNotConfirmedReportedAt() != null
                || rr.getFeeAmountDisputedReportedAt() != null)) {
            return EvidencePurpose.FEE_TRANSFER_PROOF;
        }
        return null;
    }

    /** All evidence on a return, oldest first (party pages + admin display). */
    @Transactional(readOnly = true)
    public List<EvidenceFile> listForReturn(Long returnId) {
        return evidenceFileRepository.findWithUploaderByReturnRequestId(returnId);
    }

    /**
     * A fresh TIME-LIMITED view link for one evidence file, for an authorized
     * viewer. Authorization: the transaction's buyer, seller, or an admin —
     * the same party-or-admin shape as fetchForViewer. The evidence must
     * belong to the transaction named in the URL (txId), so a link can't be
     * replayed across transactions. The link itself expires ~10 minutes after
     * generation; nothing is persisted.
     */
    @Transactional(readOnly = true)
    public String timedViewUrlFor(Long evidenceId, Long txId, User viewer) {
        EvidenceFile ev = evidenceFileRepository.findById(evidenceId)
                .orElseThrow(() -> new EntityValidationException(
                        "Evidence not found: " + evidenceId));
        // Dual-parent: a row belongs to exactly one of return / dispute; the
        // owning transaction comes from whichever parent is set.
        Transaction tx = ev.getReturnRequest() != null
                ? ev.getReturnRequest().getTransaction()
                : ev.getDispute().getTransaction();
        if (!tx.getId().equals(txId)) {
            throw new EntityValidationException(
                    "That evidence does not belong to this transaction.");
        }
        boolean isParty = tx.getBuyer().getId().equals(viewer.getId())
                || tx.getSeller().getId().equals(viewer.getId());
        boolean isAdmin = viewer.getRole() != null
                && viewer.getRole().name().equals("ADMIN");
        if (!isParty && !isAdmin) {
            throw new AccessDeniedException(
                    "You don't have access to this evidence.");
        }
        return storageService.timedViewUrl(
                ev.getPublicId(), ev.getFormat(), ev.getResourceType());
    }

    /**
     * Forward-leg dispute evidence (spec Feature 8): while a dispute is OPEN or
     * UNDER_REVIEW, the buyer may upload ITEM_CONDITION_PROOF (the problem with
     * what arrived) and the seller DISPATCH_CONDITION_PROOF (what was actually
     * sent). Purpose is derived from the party, never from the form. Rows are
     * write-once, same as return evidence.
     */
    @Transactional(rollbackFor = Exception.class)
    public EvidenceFile uploadDisputeEvidence(Long disputeId, User actor,
                                              MultipartFile file, String caption) {
        Dispute dispute = disputeService.fetchForViewer(disputeId, actor);
        Transaction tx = dispute.getTransaction();

        boolean isBuyer = tx.getBuyer().getId().equals(actor.getId());
        boolean isSeller = tx.getSeller().getId().equals(actor.getId());
        if (!isBuyer && !isSeller) {
            throw new AccessDeniedException(
                    "Only the buyer or seller can upload evidence on this dispute.");
        }
        if (dispute.getStatus() != DisputeStatus.OPEN
                && dispute.getStatus() != DisputeStatus.UNDER_REVIEW) {
            throw new InvalidStateException(
                    "Evidence can be added while the dispute is open or under review.");
        }

        long already = evidenceFileRepository
                .countByDisputeIdAndUploadedById(disputeId, actor.getId());
        if (already >= MAX_FILES_PER_PARTY) {
            throw new InvalidStateException(
                    "You have reached the limit of " + MAX_FILES_PER_PARTY
                            + " evidence files on this dispute.");
        }

        CloudinaryStorageService.StoredFile stored =
                storageService.upload(file, "evidence/dispute-" + disputeId);

        EvidenceFile ev = new EvidenceFile();
        ev.setDispute(dispute);
        ev.setUploadedBy(actor);
        ev.setPurpose(isBuyer ? EvidencePurpose.ITEM_CONDITION_PROOF
                : EvidencePurpose.DISPATCH_CONDITION_PROOF);
        ev.setPublicId(stored.publicId());
        ev.setResourceType(stored.resourceType());
        ev.setFormat(stored.format());
        ev.setDetectedMime(stored.detectedMime());
        if (caption != null && !caption.isBlank()) {
            ev.setCaption(caption.trim());
        }
        EvidenceFile saved = evidenceFileRepository.save(ev);
        log.info("Dispute evidence uploaded: evidenceId={}, disputeId={}, txId={}, userId={}, purpose={}",
                saved.getId(), disputeId, tx.getId(), actor.getId(), saved.getPurpose());
        return saved;
    }

    /** All evidence on a dispute, oldest first (party pages + admin display). */
    @Transactional(readOnly = true)
    public List<EvidenceFile> listForDispute(Long disputeId) {
        return evidenceFileRepository.findWithUploaderByDisputeId(disputeId);
    }
}