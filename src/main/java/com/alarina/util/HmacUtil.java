package com.alarina.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * HMAC-SHA512 utility for token generation and signature verification.
 *
 * <p>Used by:
 * <ul>
 *   <li>Addendum 2 — secure invite token generation</li>
 *   <li>Phase 7 — Paystack webhook signature validation</li>
 * </ul>
 */
public final class HmacUtil {

    private HmacUtil() {}  // no instances

    /** Computes hex-encoded HMAC-SHA512 of data using secret. */
    public static String computeHmac(String data, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA512");
            mac.init(new SecretKeySpec(
                    secret.getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
            byte[] hash = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("HMAC computation failed", e);
        }
    }

    /**
     * Constant-time comparison of an expected HMAC against a computed one.
     * Use this to verify webhook signatures — never plain {@code .equals()}
     * (which short-circuits and leaks timing info to attackers).
     */
    public static boolean verifyHmac(String data, String secret, String expectedHex) {
        String actualHex = computeHmac(data, secret);
        return MessageDigest.isEqual(
                actualHex.getBytes(StandardCharsets.UTF_8),
                expectedHex.getBytes(StandardCharsets.UTF_8));
    }
}