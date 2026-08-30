package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.alarina.controller.dto.SendInviteRequest;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.TransactionInvite;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.model.entity.Transaction;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.repository.TransactionRepository;
import com.alarina.repository.TransactionInviteRepository;
import com.alarina.repository.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

/**
 * Database-backed integration tests for the phone-canonicalisation wiring in the
 * invite paths — that a user is resolved and matched by phone across formats.
 *
 * <p>Both tests turn on the same fact: a seller whose phone is stored canonical
 * (+234...) is reached when the OTHER party supplies the SAME number in LOCAL
 * form (0...). This is what makes the invite feature (and the upcoming
 * seller-by-identifier feature) work regardless of how the number is typed.
 *
 * <p>Phones are explicit and canonical in storage (matching post-migration
 * reality); the identifiers supplied to the service are deliberately LOCAL form,
 * so a revert of the canonicalisation would fail to resolve/match and the test
 * would go red.
 *
 * <p>@Transactional rolls each test back.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class InviteServiceTest {

    @Autowired
    private InviteService inviteService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TransactionInviteRepository transactionInviteRepository;

    @Autowired
    private TransactionRepository transactionRepository;

    @PersistenceContext
    private EntityManager entityManager;

    private User persistUser(String email, String phone, UserRole role) {
        User user = new User();
        user.setEmail(email);
        user.setFullName("Test User");
        user.setPasswordHash("$2a$12$abcdefghijklmnopqrstuvABCDEFGHIJKLMNOPQRSTUVWXYZ0123");
        user.setRole(role);
        user.setKycStatus(KycStatus.VERIFIED);
        user.setEnabled(true);
        user.setPhoneNumber(phone);
        // Sellers need a verified payout account (a Paystack recipient code) to
        // pass the accept-time payout gate; give fixture sellers one by default.
        if (role == UserRole.SELLER) {
            user.setPaystackRecipientCode("RCP_test_fixture");
        }
        return userRepository.save(user);
    }

    private SendInviteRequest courierInviteTo(String recipientIdentifier) {
        return new SendInviteRequest(
                recipientIdentifier,
                "Item title",
                "An item used only for invite canonicalisation testing.",
                new BigDecimal("50000.00"),
                DeliveryMode.STANDARD_COURIER,
                LocalDate.now().plusDays(3),
                "12 Test Street, Lagos",   // required for non-PICKUP
                null,                       // pickupType
                null,                       // pickupLocation
                null);                      // message
    }

    // ── EDIT 7: findUserByIdentifierOrNull resolves a +234 user from 0-form ──

    @Test
    @DisplayName("sendInPlatformInvite: a local-format (0...) identifier resolves a seller stored canonical (+234...)")
    void sendInvite_localIdentifier_resolvesCanonicalSeller() {
        User buyer = persistUser("invite-buyer@example.com", "+2348010000001", UserRole.BUYER);
        User seller = persistUser("invite-seller@example.com", "+2348022222222", UserRole.SELLER);

        // Address the seller by the LOCAL spelling of their canonical number.
        // EDIT 7 canonicalises before findByPhoneNumber, so the recipient
        // resolves; reverted, the raw "0..." misses the "+234..." row and the
        // recipient would be null.
        TransactionInvite invite = inviteService.sendInPlatformInvite(
                buyer, courierInviteTo("08022222222"));

        assertNotNull(invite.getRecipient(),
                "The 0-format identifier should resolve the canonical-stored seller");
        assertEquals(seller.getId(), invite.getRecipient().getId(),
                "The resolved recipient must be the seller stored as +234...");
    }

    // ── EDIT 8: identifierMatchesUser binds across formats (late-bind) ───────

    @Test
    @DisplayName("bindInviteToViewerIfMatch: an invite addressed to a 0-format identifier binds a viewer whose phone is stored +234")
    void lateBind_localIdentifier_matchesCanonicalViewer() {
        User buyer = persistUser("latebind-buyer@example.com", "+2348010000002", UserRole.BUYER);

        // Send addressed to a phone identifier that resolves to NOBODY yet (no
        // account has this number at send time), so the invite is created UNBOUND
        // and the late-bind path is what must match later.
        TransactionInvite invite = inviteService.sendInPlatformInvite(
                buyer, courierInviteTo("08033333333"));
        entityManager.flush();
        assertNull(invite.getRecipient(),
                "Precondition: no account has this number at send time, so the invite is unbound");

        // A viewer now exists with the SAME number stored CANONICAL.
        User viewer = persistUser("latebind-viewer@example.com", "+2348033333333", UserRole.SELLER);

        inviteService.bindInviteToViewerIfMatch(invite, viewer);
        entityManager.flush();

        TransactionInvite reloaded = transactionInviteRepository.findById(invite.getId()).orElseThrow();
        assertNotNull(reloaded.getRecipient(),
                "The invite should bind to the viewer whose canonical phone matches the 0-format identifier");
        assertEquals(viewer.getId(), reloaded.getRecipient().getId(),
                "Late-bind must match across formats (0... identifier vs +234... stored phone)");
    }

    // ── acceptInvite materialises the transaction (core-overload proof) ──────

    @Test
    @DisplayName("acceptInvite: accepting a bound invite creates an ACCEPTED transaction with buyer=sender, seller=accepter")
    void acceptInvite_materialisesTransaction() {
        User buyer  = persistUser("accept-buyer@example.com",  "+2348010000010", UserRole.BUYER);
        User seller = persistUser("accept-seller@example.com", "+2348044444444", UserRole.SELLER);

        // Send addressed to the seller's email → the invite binds them as recipient.
        TransactionInvite invite = inviteService.sendInPlatformInvite(
                buyer, courierInviteTo("accept-seller@example.com"));
        entityManager.flush();
        assertNotNull(invite.getRecipient(), "Precondition: invite bound to the seller");
        assertEquals(seller.getId(), invite.getRecipient().getId());

        // Accept as the seller. STANDARD_COURIER, so the Local-Dispatch consent
        // branch is skipped; the consent flag is passed but unused on this path.
        Transaction returned = inviteService.acceptInvite(invite.getToken(), seller, true);
        entityManager.flush();

        // Assert on the RELOADED transaction, not the returned reference: the
        // accept step (INITIATED -> ACCEPTED) runs via a separate service call on
        // tx.getId() after createTransaction returned, so the persisted row is the
        // source of truth for the final status.
        Transaction tx = transactionRepository.findById(returned.getId()).orElseThrow();
        assertEquals(buyer.getId(),  tx.getBuyer().getId(),  "buyer = invite sender");
        assertEquals(seller.getId(), tx.getSeller().getId(), "seller = accepter");
        assertEquals(TransactionStatus.ACCEPTED, tx.getStatus(),
                "acceptInvite runs INITIATED -> ACCEPTED via acceptTransaction");
    }

    // ── Payout gate carries through the invite-accept delegation ─────────────

    @Test
    @DisplayName("acceptInvite: an accepter with no verified payout account is blocked, and the invite stays unconsumed")
    void acceptInvite_accepterWithoutPayoutAccount_isBlockedAndInviteUnconsumed() {
        User invitingBuyer =
                persistUser("payout-buyer@example.com", "+2348010000020", UserRole.BUYER);
        User unfundedAccepter =
                persistUser("payout-accepter@example.com", "+2348055555555", UserRole.SELLER);
        // Strip the accepter's payout account so they hit the gate when accepting.
        // The accepter becomes the seller of the materialised transaction, so the
        // payout gate in acceptTransaction (reached via acceptInvite) must block.
        unfundedAccepter.setPaystackRecipientCode(null);
        userRepository.save(unfundedAccepter);

        TransactionInvite invite = inviteService.sendInPlatformInvite(
                invitingBuyer, courierInviteTo("payout-accepter@example.com"));
        entityManager.flush();
        assertNotNull(invite.getRecipient(), "Precondition: invite bound to the accepter");
        // Capture the invite's pre-accept status so we can prove it is unchanged
        // after the blocked accept, without depending on the exact unconsumed-state
        // enum name.
        var statusBeforeAccept = invite.getStatus();

        assertThrows(InvalidStateException.class,
                () -> inviteService.acceptInvite(invite.getToken(), unfundedAccepter, true),
                "an accepter without a verified payout account must be blocked from accepting the invite");

        // What this proves is the ORDERING: the payout gate throws before the
        // invite-consume step runs, so the invite is never touched — its status is
        // unchanged and acceptedAt is still null. (In production the whole
        // acceptInvite transaction also rolls back; here acceptInvite joins the
        // shared test transaction, so that rollback is real but not separately
        // observable — the ordering fact is what this assertion captures.)
        TransactionInvite reloadedInvite =
                transactionInviteRepository.findById(invite.getId()).orElseThrow();
        assertEquals(statusBeforeAccept, reloadedInvite.getStatus(),
                "a blocked invite-accept must leave the invite in its pre-accept status (never consumed)");
        assertNull(reloadedInvite.getAcceptedAt(),
                "a blocked invite-accept must not stamp acceptedAt (never consumed)");
    }
}