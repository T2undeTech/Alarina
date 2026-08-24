package com.alarina.controller;

import com.alarina.exception.PermanentPaymentException;
import com.alarina.model.entity.Payment;
import com.alarina.model.enums.PaymentStatus;
import com.alarina.repository.PaymentRepository;
import com.alarina.service.EscrowEngineService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The browser's return destination after Paystack checkout. Paystack redirects
 * the buyer here (the callback_url built in EscrowEngineService.initiatePayment)
 * once they finish - or cancel, or fail - paying.
 *
 * <p>COSMETIC BY DESIGN (Pin 4): this callback is NOT the source of truth. The
 * webhook (WebhookController) is what authoritatively funds the transaction. The
 * callback exists so the buyer lands somewhere sensible instead of a 404, and as
 * a BACKUP trigger: it calls the same idempotent confirmPayment the webhook calls,
 * so if the webhook is delayed or missed, the buyer's own return still confirms
 * the payment immediately rather than leaving them looking at an unpaid
 * transaction. Because confirmPayment is idempotent (PENDING gate + row lock),
 * calling it from both the webhook and here is safe - whichever runs first funds,
 * the other no-ops.
 *
 * <p>OUTCOME-AWARE MESSAGE: Paystack redirects here on cancelled/failed checkouts
 * too (not just success), and confirmPayment correctly marks those FAILED/
 * ABANDONED. So after the confirm, we read the Payment's status back (a plain,
 * non-locking display read) and branch the flash - green only when the payment
 * actually settled SUCCESSFUL, an honest "not completed" when it didn't, and a
 * neutral "being confirmed" while it's still PENDING (e.g. the webhook hasn't
 * landed yet and this backup couldn't reach Paystack).
 *
 * <p>This route is permitAll (the redirect crosses from Paystack's domain, and
 * the handler only triggers an idempotent, Paystack-verified confirm then
 * redirects). It never funds anything Paystack doesn't confirm, and the redirect
 * target (/buyer/transactions/{id}) is itself buyer-authed, so a stranger hitting
 * this URL can't see the transaction.
 */
@Controller
public class PaymentCallbackController {

    private static final Logger log = LoggerFactory.getLogger(PaymentCallbackController.class);

    private final EscrowEngineService escrowEngineService;
    private final PaymentRepository paymentRepository;

    public PaymentCallbackController(EscrowEngineService escrowEngineService,
                                     PaymentRepository paymentRepository) {
        this.escrowEngineService = escrowEngineService;
        this.paymentRepository = paymentRepository;
    }

    /**
     * Paystack appends ?reference=... (and ?trxref=...) to the callback URL. We
     * take reference (falling back to trxref), run the idempotent confirm, then
     * read the settled status back to pick an honest flash and send the buyer to
     * their transaction page. Any confirm failure is swallowed - the webhook is
     * the real path, so the buyer never sees a raw error here.
     */
    @GetMapping("/payments/{txId}/callback")
    public String paymentCallback(@PathVariable Long txId,
                                  @RequestParam(value = "reference", required = false) String reference,
                                  @RequestParam(value = "trxref", required = false) String trxref,
                                  RedirectAttributes flash) {
        String ref = (reference != null && !reference.isBlank()) ? reference : trxref;

        if (ref != null && !ref.isBlank()) {
            try {
                // Idempotent backup confirm (Pin 4). No-op if the webhook already
                // funded (payment no longer PENDING). Verifies with Paystack, so a
                // bogus reference can't fund anything, and a cancelled/failed charge
                // is correctly marked FAILED/ABANDONED.
                escrowEngineService.confirmPayment(ref);
            } catch (PermanentPaymentException e) {
                // Reference matches no Payment - log for reconciliation, but still
                // land the buyer somewhere sensible.
                log.error("Payment callback for unknown reference={} (txId={})", ref, txId, e);
            } catch (Exception e) {
                // Any transient issue: the webhook is the source of truth and will
                // (re)deliver, so don't surface an error to the buyer here.
                log.warn("Payment callback confirm hiccup for reference={} (txId={}): {}",
                        ref, txId, e.getMessage());
            }

            // Read the settled status back for an honest message. Plain lookup -
            // this is a display read, not a mutation (no row lock needed).
            addOutcomeFlash(ref, flash);
        } else {
            log.warn("Payment callback for txId={} had no reference/trxref", txId);
            flash.addFlashAttribute("successMessage",
                    "Thanks - your payment is being confirmed. This page shows the latest status.");
        }

        return "redirect:/buyer/transactions/" + txId;
    }

    /**
     * The seller's return destination after paying the platform fee on Paystack
     * (the platform-fee callback_url built in EscrowEngineService.initiateSellerPlatformFee).
     * The platform-fee twin of paymentCallback above: same cosmetic-backup role
     * (the webhook is the source of truth), calling the SAME idempotent
     * confirmPayment — whose Part-1 routing fork sends a SELLER_PLATFORM_FEE reference to
     * confirmSellerPlatformFeePayment — then reading the fee payment's status back for an
     * honest flash and landing the seller on their transaction page (seller-authed,
     * so a stranger hitting this URL sees nothing).
     */
    @GetMapping("/payments/{txId}/platform-fee/callback")
    public String sellerPlatformFeeCallback(@PathVariable Long txId,
                                            @RequestParam(value = "reference", required = false) String reference,
                                            @RequestParam(value = "trxref", required = false) String trxref,
                                            RedirectAttributes flash) {
        String ref = (reference != null && !reference.isBlank()) ? reference : trxref;

        if (ref != null && !ref.isBlank()) {
            try {
                // Idempotent backup confirm. confirmPayment's routing fork (Part 1)
                // sends this SELLER_PLATFORM_FEE reference to confirmSellerPlatformFeePayment.
                // No-op if the webhook already recorded it (payment no longer PENDING).
                escrowEngineService.confirmPayment(ref);
            } catch (PermanentPaymentException e) {
                log.error("Platform-fee callback for unknown reference={} (txId={})", ref, txId, e);
            } catch (Exception e) {
                log.warn("Platform-fee callback confirm hiccup for reference={} (txId={}): {}",
                        ref, txId, e.getMessage());
            }
            addSellerPlatformFeeOutcomeFlash(ref, flash);
        } else {
            log.warn("Platform-fee callback for txId={} had no reference/trxref", txId);
            flash.addFlashAttribute("successMessage",
                    "Thanks - your platform fee is being confirmed. This page shows the latest status.");
        }

        return "redirect:/seller/transactions/" + txId;
    }

    /**
     * Branches the seller's flash on the platform-fee Payment's post-confirm
     * status: green + "you can now dispatch" only when it settled SUCCESSFUL; an
     * honest "not completed" for FAILED/ABANDONED; neutral "being confirmed" for
     * PENDING or an unresolvable reference.
     */
    private void addSellerPlatformFeeOutcomeFlash(String ref, RedirectAttributes flash) {
        Payment payment = paymentRepository.findByGatewayReference(ref).orElse(null);
        PaymentStatus status = (payment != null) ? payment.getStatus() : null;

        if (status == PaymentStatus.SUCCESSFUL) {
            flash.addFlashAttribute("successMessage",
                    "Platform fee received - you can now dispatch the item.");
        } else if (status == PaymentStatus.FAILED || status == PaymentStatus.ABANDONED) {
            flash.addFlashAttribute("errorMessage",
                    "Your platform-fee payment wasn't completed - no money was taken. "
                            + "You can try again from this page.");
        } else {
            flash.addFlashAttribute("successMessage",
                    "Thanks - your platform fee is being confirmed. This page shows the latest status.");
        }
    }

    /**
     * Branches the flash on the Payment's post-confirm status: green only when it
     * actually settled SUCCESSFUL; an honest "not completed" for FAILED/ABANDONED
     * (cancelled or declined checkout); neutral "being confirmed" for anything
     * still PENDING or an unresolvable reference.
     */
    private void addOutcomeFlash(String ref, RedirectAttributes flash) {
        Payment payment = paymentRepository.findByGatewayReference(ref).orElse(null);
        PaymentStatus status = (payment != null) ? payment.getStatus() : null;

        if (status == PaymentStatus.SUCCESSFUL) {
            flash.addFlashAttribute("successMessage",
                    "Payment received. Your escrow is now funded. The seller has been notified and can proceed with dispatching the item.");
        } else if (status == PaymentStatus.FAILED || status == PaymentStatus.ABANDONED) {
            flash.addFlashAttribute("errorMessage",
                    "Your payment wasn't completed - no money was taken into escrow. "
                            + "You can try again from this page.");
        } else {
            // PENDING, or the reference matched no Payment row - neither confirmed
            // nor failed yet.
            flash.addFlashAttribute("successMessage",
                    "Thanks - your payment is being confirmed. This page shows the latest status.");
        }
    }
}