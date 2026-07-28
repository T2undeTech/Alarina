package com.alarina.validation;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The single source of truth for what makes a password acceptable.
 *
 * <p>Every place that sets a password - registration, the change-password
 * gate, and the startup admin seeder - validates through this one class,
 * so the rules cannot drift apart. The @ValidPassword annotation delegates
 * here; it does NOT hold its own copy of the rules.
 *
 * <p>Rules: at least 10 characters; at most 72 BYTES (BCrypt hashes only
 * the first 72 bytes of input and the current encoder throws on longer
 * input, so we reject rather than 500 at encode time - and the limit is
 * bytes, not characters, because multi-byte characters can exceed 72 bytes
 * well under 72 characters); at least one uppercase letter, one lowercase
 * letter, one digit, and one special (any non-alphanumeric) character.
 *
 * <p>This validates passwords at the point they are SET. It is never
 * applied at login: existing users' current passwords keep working
 * regardless of whether they would pass today's rules.
 */
public final class PasswordPolicy {

    public static final int MIN_LENGTH = 10;
    public static final int MAX_BYTES = 72;

    private PasswordPolicy() {
    }

    /**
     * Returns the list of rule violations for the given password. An empty
     * list means the password is acceptable. Never returns null.
     */
    public static List<String> validate(String password) {
        List<String> violations = new ArrayList<>();

        if (password == null || password.isEmpty()) {
            violations.add("Password must not be blank.");
            return violations;
        }

        if (password.length() < MIN_LENGTH) {
            violations.add("Password must be at least " + MIN_LENGTH + " characters.");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            violations.add("Password must be at most 72 characters.");
        }

        boolean hasUpper = false;
        boolean hasLower = false;
        boolean hasDigit = false;
        boolean hasSpecial = false;
        for (int i = 0; i < password.length(); i++) {
            char c = password.charAt(i);
            if (Character.isUpperCase(c)) {
                hasUpper = true;
            } else if (Character.isLowerCase(c)) {
                hasLower = true;
            } else if (Character.isDigit(c)) {
                hasDigit = true;
            } else {
                hasSpecial = true;
            }
        }
        if (!hasUpper) {
            violations.add("Password must contain at least one uppercase letter.");
        }
        if (!hasLower) {
            violations.add("Password must contain at least one lowercase letter.");
        }
        if (!hasDigit) {
            violations.add("Password must contain at least one number.");
        }
        if (!hasSpecial) {
            violations.add("Password must contain at least one special character.");
        }

        return violations;
    }

    /** Convenience: true when the password satisfies every rule. */
    public static boolean isValid(String password) {
        return validate(password).isEmpty();
    }
}