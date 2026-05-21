package com.alarina.util;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;

/**
 * JPA AttributeConverter that transparently encrypts String columns
 * with AES-256-GCM on write and decrypts on read.
 *
 * <p>Ciphertext format on disk:
 * <pre>
 *   "AES:" + base64( IV(12 bytes) || ciphertext+tag )
 * </pre>
 *
 * <p>Graceful migration: any stored value WITHOUT the "AES:" prefix
 * is treated as legacy plaintext and returned as-is on read. On the
 * next write of that column, it gets encrypted. This lets us add
 * @Convert to columns with existing plaintext data without breaking
 * anything.
 */
@Converter
public class AesConverter implements AttributeConverter<String, String> {

    private static final String SENTINEL = "AES:";
    private static final int IV_BYTES = 12;          // GCM standard
    private static final int TAG_BITS = 128;         // GCM auth tag
    private static final String TRANSFORM = "AES/GCM/NoPadding";

    private static final SecureRandom RNG = new SecureRandom();

    @Override
    public String convertToDatabaseColumn(String plaintext) {
        if (plaintext == null) return null;
        try {
            byte[] iv = new byte[IV_BYTES];
            RNG.nextBytes(iv);
            Cipher c = Cipher.getInstance(TRANSFORM);
            c.init(Cipher.ENCRYPT_MODE, AesKeyHolder.getKey(),
                    new GCMParameterSpec(TAG_BITS, iv));
            byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ct, 0, combined, iv.length, ct.length);
            return SENTINEL + Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("AES encryption failed", e);
        }
    }

    @Override
    public String convertToEntityAttribute(String stored) {
        if (stored == null) return null;
        if (!stored.startsWith(SENTINEL)) {
            // Legacy plaintext — return as-is. Will be re-encrypted on next write.
            return stored;
        }
        try {
            byte[] combined = Base64.getDecoder()
                    .decode(stored.substring(SENTINEL.length()));
            if (combined.length < IV_BYTES) {
                throw new IllegalStateException(
                        "Ciphertext too short — corrupted or truncated");
            }
            byte[] iv = new byte[IV_BYTES];
            System.arraycopy(combined, 0, iv, 0, IV_BYTES);
            byte[] ct = new byte[combined.length - IV_BYTES];
            System.arraycopy(combined, IV_BYTES, ct, 0, ct.length);
            Cipher c = Cipher.getInstance(TRANSFORM);
            c.init(Cipher.DECRYPT_MODE, AesKeyHolder.getKey(),
                    new GCMParameterSpec(TAG_BITS, iv));
            byte[] pt = c.doFinal(ct);
            return new String(pt, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("AES decryption failed", e);
        }
    }
}