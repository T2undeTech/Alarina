package com.alarina.util;

import com.alarina.exception.EntityValidationException;

/**
 * Canonicalises Nigerian phone numbers to a single E.164 form: +234 followed by
 * exactly 10 subscriber digits (14 characters total). This is the ONE
 * authoritative gate for phone validity and format — every write site and every
 * phone lookup/comparison goes through it, so a real number has exactly one
 * stored and one compared form regardless of how the user typed it.
 *
 * <p>Accepted inputs (after whitespace and separator characters are stripped):
 * <ul>
 *   <li>{@code 0XXXXXXXXXX}   (11-digit local)      -> {@code +234XXXXXXXXXX}</li>
 *   <li>{@code 234XXXXXXXXXX}  (13-digit, no plus)   -> {@code +234XXXXXXXXXX}</li>
 *   <li>{@code +234XXXXXXXXXX} (already E.164)        -> unchanged</li>
 * </ul>
 *
 * <p>Deliberately REJECTED (not a convenience we offer):
 * <ul>
 *   <li>Bare 10-digit input ({@code XXXXXXXXXX}, a dropped leading zero) — too
 *       ambiguous to safely assume a country; the user must include the 0 or the
 *       +234. Rejecting it keeps the gate unambiguous.</li>
 *   <li>Any wrong length, non-ASCII digits, a foreign number, an email, empty —
 *       Alarina is Nigeria-only, so these are not valid phone numbers here.</li>
 * </ul>
 *
 * <p>NOTE - erasure tombstones are EXEMPT and must never pass through here.
 * {@code UserPrivacyService.eraseUserData} deliberately writes an invalid-by-
 * design placeholder ({@code +0000000000003}-style, an impossible +0 country
 * code) to anonymise an erased user. That value is not a real number: the
 * erasure path simply never calls this util. (It would fail validation here
 * anyway — +0 has no accepted prefix — but the exemption is structural, not a
 * reliance on that.)
 */
public final class PhoneNumberCanonicalizer {

    private PhoneNumberCanonicalizer() {}

    /**
     * Canonicalise a value that MUST be a Nigerian phone number. Used at write
     * sites (registration, profile edit, admin seeding) where the input is known
     * to be a phone and bad input is a user error to surface.
     *
     * @return the number in +234XXXXXXXXXX form
     * @throws EntityValidationException (field "phoneNumber") if the input is not
     *         a valid Nigerian phone number
     */
    public static String canonicalizeOrThrow(String raw) {
        String canonical = tryCanonicalize(raw);
        if (canonical == null) {
            throw EntityValidationException.forField("phoneNumber",
                    "Please enter a valid Nigerian phone number, e.g. 08012345678");
        }
        return canonical;
    }

    /**
     * Try to canonicalise a value that MAY be a phone number (or may be an email,
     * or anything else). Used at mixed email-or-phone lookup/comparison sites,
     * where a non-phone input simply isn't a phone match.
     *
     * @return the number in +234XXXXXXXXXX form, or null if the input is not a
     *         valid Nigerian phone number (never throws)
     */
    public static String tryCanonicalize(String raw) {
        if (raw == null) {
            return null;
        }
        // Rule 1: strip whitespace AND common formatting separators (dashes,
        // parentheses) — people type "0801 234 5678", "0801-234-5678",
        // "(0801) 234 5678". The exact-10-digit check below prevents any false
        // match this could otherwise allow.
        String s = raw.replaceAll("[\\s()\\-]", "");
        if (s.isEmpty()) {
            return null;
        }

        String subscriber; // the 10 digits after the country code / leading 0
        if (s.startsWith("+234")) {
            subscriber = s.substring(4);
        } else if (s.startsWith("234")) {
            subscriber = s.substring(3);
        } else if (s.startsWith("0")) {
            subscriber = s.substring(1);
        } else {
            return null; // no recognisable Nigerian prefix (bare 10-digit included)
        }

        // Rule 2: the subscriber part must be EXACTLY 10 ASCII digits. matches()
        // (not Character.isDigit) so Unicode digits (Arabic-Indic etc.) are
        // rejected — we store ASCII 0-9 only.
        if (!subscriber.matches("[0-9]{10}")) {
            return null;
        }
        return "+234" + subscriber;
    }
}