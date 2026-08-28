package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.alarina.controller.dto.CreateTransactionRequest;
import com.alarina.exception.EntityValidationException;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.UserRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

/**
 * Database-backed tests for the create-transaction wrapper overload
 * (createTransaction(buyer, request)), which resolves the typed seller
 * identifier authoritatively before building the transaction. The invite path
 * uses the CORE overload (seller passed directly), so ONLY these tests exercise
 * the wrapper's identifier resolution — the buyer's primary create-by-identifier
 * journey.
 *
 * <p>persistUser is copied verbatim from UserServiceTest (proven across prior
 * green suites). @Transactional rolls each test back.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class TransactionServiceTest {

    @Autowired
    private TransactionService transactionService;

    @Autowired
    private UserRepository userRepository;

    private User persistUser(String email, String phone, UserRole role) {
        User u = new User();
        u.setEmail(email);
        u.setFullName("Test User");
        u.setPasswordHash("$2a$12$abcdefghijklmnopqrstuvABCDEFGHIJKLMNOPQRSTUVWXYZ0123");
        u.setRole(role);
        u.setKycStatus(KycStatus.VERIFIED);
        u.setEnabled(true);
        u.setPhoneNumber(phone);
        return userRepository.save(u);
    }

    private CreateTransactionRequest courierCreateRequest(String sellerIdentifier) {
        return new CreateTransactionRequest(
                sellerIdentifier,
                "Item title",
                "An item used only for wrapper-resolution testing.",
                new BigDecimal("50000.00"),
                DeliveryMode.STANDARD_COURIER,
                LocalDate.now().plusDays(3),   // @FutureOrPresent
                "12 Test Street, Lagos",       // deliveryAddress (non-PICKUP)
                null,                          // pickupType
                null);                         // pickupLocation
    }

    @Test
    @DisplayName("wrapper: a local-format identifier resolves the canonical-stored seller into a real transaction")
    void wrapper_crossFormatIdentifier_bindsSeller() {
        User buyer  = persistUser("txn-buyer@example.com",  "+2348010000011", UserRole.BUYER);
        User seller = persistUser("txn-seller@example.com", "+2348055555555", UserRole.SELLER);

        // Submit the seller's phone in LOCAL (0...) form; storage is canonical
        // (+234...). The wrapper canonicalises before resolving, so it binds the
        // seller — reverting canonicalisation would miss and fail resolution.
        Transaction tx = transactionService.createTransaction(
                buyer, courierCreateRequest("08055555555"));

        assertEquals(seller.getId(), tx.getSeller().getId(),
                "The 0-format identifier must resolve the +234-stored seller and bind them");
    }

    @Test
    @DisplayName("wrapper: a non-seller (buyer) identifier is rejected with a sellerIdentifier field error")
    void wrapper_buyerIdentifier_rejected() {
        User buyer     = persistUser("txn-buyer2@example.com",    "+2348010000012", UserRole.BUYER);
        persistUser("txn-notseller@example.com", "+2348066666666", UserRole.BUYER);

        EntityValidationException ex = assertThrows(EntityValidationException.class,
                () -> transactionService.createTransaction(
                        buyer, courierCreateRequest("txn-notseller@example.com")));
        assertEquals("sellerIdentifier", ex.getField(),
                "A non-seller identifier must fail on the sellerIdentifier field");
    }

    @Test
    @DisplayName("wrapper: an unknown identifier is rejected with a sellerIdentifier field error")
    void wrapper_unknownIdentifier_rejected() {
        User buyer = persistUser("txn-buyer3@example.com", "+2348010000013", UserRole.BUYER);

        EntityValidationException ex = assertThrows(EntityValidationException.class,
                () -> transactionService.createTransaction(
                        buyer, courierCreateRequest("nobody@example.com")));
        assertEquals("sellerIdentifier", ex.getField());
    }
}