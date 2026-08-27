package com.alarina.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alarina.exception.EntityValidationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link PhoneNumberCanonicalizer} — the single authoritative
 * gate for Nigerian phone validity and E.164 canonicalisation. No Spring
 * context, no database: pure input -> output, so these run in well under a
 * second and pin every rule and every rejection.
 *
 * <p>Canonical form is +234 followed by exactly 10 subscriber digits. The three
 * accepted input shapes (local 0..., 234..., and +234...) all reduce to it;
 * everything else is rejected.
 */
class PhoneNumberCanonicalizerTest {

    private static final String CANONICAL = "+2348012345678";

    // ── Accepted formats reduce to canonical E.164 ───────────────────────

    @Test
    @DisplayName("Local 0-prefixed form canonicalises to +234")
    void localForm_canonicalises() {
        assertEquals(CANONICAL, PhoneNumberCanonicalizer.tryCanonicalize("08012345678"));
    }

    @Test
    @DisplayName("234-prefixed form (no plus) canonicalises to +234")
    void countryCodeNoPlus_canonicalises() {
        assertEquals(CANONICAL, PhoneNumberCanonicalizer.tryCanonicalize("2348012345678"));
    }

    @Test
    @DisplayName("Already-canonical +234 form is returned unchanged (idempotent)")
    void alreadyCanonical_isIdempotent() {
        assertEquals(CANONICAL, PhoneNumberCanonicalizer.tryCanonicalize(CANONICAL));
    }

    @Test
    @DisplayName("Spaces are stripped before canonicalising")
    void whitespace_isStripped() {
        assertEquals(CANONICAL, PhoneNumberCanonicalizer.tryCanonicalize("0801 234 5678"));
        assertEquals(CANONICAL, PhoneNumberCanonicalizer.tryCanonicalize("  08012345678  "));
    }

    @Test
    @DisplayName("Dashes and parentheses are stripped before canonicalising")
    void separators_areStripped() {
        assertEquals(CANONICAL, PhoneNumberCanonicalizer.tryCanonicalize("0801-234-5678"));
        assertEquals(CANONICAL, PhoneNumberCanonicalizer.tryCanonicalize("(0801) 234-5678"));
    }

    // ── Rejected: tryCanonicalize returns null ───────────────────────────

    @Test
    @DisplayName("Bare 10-digit input (dropped leading zero) is rejected")
    void bareTenDigits_isRejected() {
        assertNull(PhoneNumberCanonicalizer.tryCanonicalize("8012345678"));
    }

    @Test
    @DisplayName("Too-short input is rejected")
    void tooShort_isRejected() {
        assertNull(PhoneNumberCanonicalizer.tryCanonicalize("0801234567"));   // 9 subscriber digits
    }

    @Test
    @DisplayName("Too-long input is rejected")
    void tooLong_isRejected() {
        assertNull(PhoneNumberCanonicalizer.tryCanonicalize("080123456789")); // 11 subscriber digits
    }

    @Test
    @DisplayName("Foreign (non-Nigerian) number is rejected")
    void foreignNumber_isRejected() {
        assertNull(PhoneNumberCanonicalizer.tryCanonicalize("+15551234567"));
    }

    @Test
    @DisplayName("An email address is rejected (not a phone)")
    void email_isRejected() {
        assertNull(PhoneNumberCanonicalizer.tryCanonicalize("seller@example.com"));
    }

    @Test
    @DisplayName("Null is rejected")
    void nullInput_isRejected() {
        assertNull(PhoneNumberCanonicalizer.tryCanonicalize(null));
    }

    @Test
    @DisplayName("Blank/empty input is rejected")
    void blankInput_isRejected() {
        assertNull(PhoneNumberCanonicalizer.tryCanonicalize(""));
        assertNull(PhoneNumberCanonicalizer.tryCanonicalize("   "));
    }

    @Test
    @DisplayName("Non-ASCII (Unicode) digits are rejected — ASCII 0-9 only")
    void unicodeDigits_areRejected() {
        // ASCII '0' prefix + ten Arabic-Indic subscriber digits: reaches the
        // digit gate (the prefix matches), where matches("[0-9]{10}") rejects.
        // Character.isDigit would ACCEPT these and store +234 + non-ASCII.
        assertNull(PhoneNumberCanonicalizer.tryCanonicalize("0\u0668\u0660\u0661\u0662\u0663\u0664\u0665\u0666\u0667\u0668"));
    }

    // ── canonicalizeOrThrow: same rules, but throws on rejection ─────────

    @Test
    @DisplayName("canonicalizeOrThrow returns canonical for valid input")
    void orThrow_validInput_returnsCanonical() {
        assertEquals(CANONICAL, PhoneNumberCanonicalizer.canonicalizeOrThrow("08012345678"));
    }

    @Test
    @DisplayName("canonicalizeOrThrow throws for invalid input, with field 'phoneNumber' and a helpful message")
    void orThrow_invalidInput_throwsWithField() {
        EntityValidationException ex = assertThrows(
                EntityValidationException.class,
                () -> PhoneNumberCanonicalizer.canonicalizeOrThrow("8012345678"));
        assertEquals("phoneNumber", ex.getField(),
                "The error must be attached to the phoneNumber field so it renders under the input");
        assertTrue(ex.getMessage().contains("Nigerian phone number"),
                "The message should guide the user: " + ex.getMessage());
    }
}