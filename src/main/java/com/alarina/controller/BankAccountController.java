package com.alarina.controller;

import com.alarina.model.entity.Payout;
import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.PayoutStatus;
import com.alarina.repository.PayoutRepository;
import com.alarina.repository.UserRepository;
import com.alarina.security.UserPrincipal;
import com.alarina.service.paystack.PaystackBank;
import com.alarina.service.paystack.PaystackRecipient;
import com.alarina.service.paystack.PaystackResolvedAccount;
import com.alarina.service.paystack.PaystackService;
import com.alarina.exception.PaymentGatewayException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * Seller payout setup: enter a bank account, verify it with Paystack, and
 * register it as a transfer recipient so payouts can reach it. Two-step:
 * <ol>
 *   <li>GET /seller/bank-account - the form (bank dropdown + account number),
 *       plus the current saved account (masked) if one exists.</li>
 *   <li>POST /seller/bank-account/resolve - resolves the account with Paystack
 *       and shows the resolved name for confirmation (nothing saved yet).</li>
 *   <li>POST /seller/bank-account/confirm - RE-RESOLVES the submitted
 *       account+bank server-side (the account/bank fields crossed through the
 *       browser and can't be trusted), refuses if the fresh resolve's name
 *       doesn't match what was confirmed, then creates the recipient and stores
 *       it on the User. The confirmation screen is UX; this re-resolve is the
 *       guard.</li>
 * </ol>
 */
@Controller
@RequestMapping("/seller/bank-account")
@PreAuthorize("hasRole('SELLER')")
public class BankAccountController {

    private static final Logger log = LoggerFactory.getLogger(BankAccountController.class);

    private final PaystackService paystackService;
    private final UserRepository userRepository;
    private final PayoutRepository payoutRepository;

    public BankAccountController(PaystackService paystackService,
                                 UserRepository userRepository,
                                 PayoutRepository payoutRepository) {
        this.paystackService = paystackService;
        this.userRepository = userRepository;
        this.payoutRepository = payoutRepository;
    }

    /**
     * KYC gate: a seller must have completed identity (BVN/NIN) verification
     * before they can view or manage a payout account. Returns a redirect to the
     * verification page (with a clear message) when KYC is not VERIFIED, or null
     * when the seller may proceed. Each handler calls this at the top. The class
     * is already role-gated (@PreAuthorize hasRole SELLER); this adds the identity
     * gate, mirroring the InviteController KYC-redirect pattern.
     */
    private String redirectIfKycNotVerified(User seller, RedirectAttributes flash) {
        if (seller.getKycStatus() != KycStatus.VERIFIED) {
            flash.addFlashAttribute("errorMessage",
                    "Please complete your identity verification before setting up a payout account.");
            return "redirect:/kyc/submit";
        }
        return null;
    }

    /** Step 1: the setup form + the current saved account (masked), if any. */
    @GetMapping
    public String bankAccountForm(@AuthenticationPrincipal UserPrincipal principal, Model model,
                                  RedirectAttributes flash) {
        User seller = principal.getUser();
        String kycRedirect = redirectIfKycNotVerified(seller, flash);
        if (kycRedirect != null) {
            return kycRedirect;
        }
        model.addAttribute("banks", paystackService.listBanks());
        model.addAttribute("currentBankName", seller.getBankAccountName());
        model.addAttribute("currentBankCode", seller.getBankCode());
        model.addAttribute("currentMaskedAccount", maskAccount(seller.getBankAccountNumber()));
        model.addAttribute("hasRecipient", seller.getPaystackRecipientCode() != null);
        return "seller/bank-account";
    }

    /** Step 2: resolve the account with Paystack and show the name for confirmation. */
    @PostMapping("/resolve")
    public String resolveAccount(@AuthenticationPrincipal UserPrincipal principal,
                                 @RequestParam("accountNumber") String accountNumber,
                                 @RequestParam("bankCode") String bankCode,
                                 RedirectAttributes flash,
                                 Model model) {
        String kycRedirect = redirectIfKycNotVerified(principal.getUser(), flash);
        if (kycRedirect != null) {
            return kycRedirect;
        }
        if (accountNumber == null || accountNumber.isBlank()
                || bankCode == null || bankCode.isBlank()) {
            flash.addFlashAttribute("errorMessage",
                    "Please choose your bank and enter your account number.");
            return "redirect:/seller/bank-account";
        }
        try {
            PaystackResolvedAccount resolved =
                    paystackService.resolveAccountNumber(accountNumber.trim(), bankCode.trim());
            // Show the confirmation screen. The account/bank/name ride back on the
            // confirm form; the confirm handler re-resolves them, so tampering here
            // is caught server-side (this screen is UX, not the guard).
            model.addAttribute("banks", paystackService.listBanks());
            model.addAttribute("resolvedName", resolved.accountName());
            model.addAttribute("accountNumber", accountNumber.trim());
            model.addAttribute("bankCode", bankCode.trim());
            return "seller/bank-account";
        } catch (PaymentGatewayException e) {
            flash.addFlashAttribute("errorMessage",
                    "We couldn't verify that account. Check the account number and bank, "
                            + "then try again.");
            return "redirect:/seller/bank-account";
        }
    }

    /**
     * Step 3: RE-RESOLVE server-side (the guard), then create the recipient and
     * store it. The account number + bank code came back through a browser form
     * and can't be trusted, so we resolve them fresh with Paystack and refuse if
     * the resolved name doesn't match the one the seller confirmed. Only then do
     * we create the recipient and persist.
     */
    @PostMapping("/confirm")
    @Transactional(rollbackFor = Exception.class)
    public String confirmAccount(@AuthenticationPrincipal UserPrincipal principal,
                                 @RequestParam("accountNumber") String accountNumber,
                                 @RequestParam("bankCode") String bankCode,
                                 @RequestParam("confirmedName") String confirmedName,
                                 RedirectAttributes flash) {
        String kycRedirect = redirectIfKycNotVerified(principal.getUser(), flash);
        if (kycRedirect != null) {
            return kycRedirect;
        }
        String acct = accountNumber == null ? "" : accountNumber.trim();
        String code = bankCode == null ? "" : bankCode.trim();
        if (acct.isBlank() || code.isBlank() || confirmedName == null || confirmedName.isBlank()) {
            flash.addFlashAttribute("errorMessage", "Something was missing - please start again.");
            return "redirect:/seller/bank-account";
        }
        try {
            // RE-RESOLVE (the guard): fresh server-side resolve of the submitted
            // account+bank. If the name doesn't match what was confirmed, the
            // account/bank were tampered between steps - refuse.
            PaystackResolvedAccount fresh = paystackService.resolveAccountNumber(acct, code);
            if (!fresh.accountName().equalsIgnoreCase(confirmedName.trim())) {
                log.warn("Bank confirm re-resolve mismatch for sellerId={}: confirmed='{}' "
                                + "fresh='{}' - refusing", principal.getUser().getId(),
                        confirmedName.trim(), fresh.accountName());
                flash.addFlashAttribute("errorMessage",
                        "Those account details changed - please verify and confirm again.");
                return "redirect:/seller/bank-account";
            }

            // Create the recipient from the FRESH resolve's name (source of truth).
            PaystackRecipient recipient =
                    paystackService.createTransferRecipient(fresh.accountName(), acct, code);

            // Re-fetch the seller in this transaction and persist.
            User seller = userRepository.findById(principal.getUser().getId())
                    .orElseThrow(() -> new IllegalStateException("Seller not found"));
            seller.setBankAccountNumber(acct);       // encrypted at rest by the converter
            seller.setBankCode(code);
            seller.setBankAccountName(fresh.accountName());
            seller.setPaystackRecipientCode(recipient.recipientCode());
            userRepository.save(seller);

            // HOLD-AND-RELEASE: any payouts parked PENDING_SELLER_SETUP for this
            // seller (transactions that completed before they had a recipient) are
            // now released - flip to QUEUED, snapshotting the FRESH recipient code,
            // so the payout sweep initiates them. This is the release half of the
            // no-recipient hold. Same transaction as the recipient save, so a
            // seller always leaves this handler either fully set up (recipient +
            // released payouts) or not at all.
            int released = 0;
            for (Payout held : payoutRepository.findByStatus(PayoutStatus.PENDING_SELLER_SETUP)) {
                if (held.getTransaction().getSeller().getId().equals(seller.getId())) {
                    held.setRecipientCode(recipient.recipientCode());
                    held.setStatus(PayoutStatus.QUEUED);
                    payoutRepository.save(held);
                    released++;
                }
            }
            if (released > 0) {
                log.info("Released {} held payout(s) to QUEUED for sellerId={} on bank setup",
                        released, seller.getId());
            }

            log.info("Payout recipient set for sellerId={}: recipientCode={}, bank={}, "
                            + "acct=****{}", seller.getId(), recipient.recipientCode(), code,
                    lastFour(acct));
            flash.addFlashAttribute("successMessage",
                    "Payout account saved: " + fresh.accountName() + " ("
                            + maskAccount(acct) + "). Your completed sales will pay out here.");
            return "redirect:/seller/bank-account";
        } catch (PaymentGatewayException e) {
            flash.addFlashAttribute("errorMessage",
                    "We couldn't save that payout account. Please try again in a moment.");
            return "redirect:/seller/bank-account";
        }
    }

    /** Masks an account number to its last 4 ("······6789"). Null-safe. */
    private static String maskAccount(String accountNumber) {
        if (accountNumber == null || accountNumber.length() < 4) {
            return null;
        }
        return "······" + lastFour(accountNumber);
    }

    private static String lastFour(String s) {
        return s.substring(s.length() - 4);
    }
}