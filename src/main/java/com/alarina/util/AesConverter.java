package com.alarina.util;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.SecretKey;

/**
 * JPA AttributeConverter that transparently encrypts String columns
 * with AES-256-GCM on write and decrypts on read.
 *
 * <p>Ciphertext format on disk:
 * <pre>
 *   "{v2}" + base64( IV(12 bytes) || ciphertext+tag )
 * </pre>
 *
 * <p>The leading version token names which key encrypted the row.
 * Decryption looks the key up by the row's own version; encryption
 * always uses the current key. Rotating a key therefore becomes:
 * add the new key to the keyring, point current at it, then read
 * and re-save affected rows. No migration tool, no dual-key mode.
 *
 * <p>Base64 output never contains '{' or '}', so a version token can
 * never be mistaken for payload.
 *
 * <p>There is deliberately no legacy plaintext pass-through. All
 * previously encrypted data was cleared during key rotation, so any
 * value that fails to parse is a genuine fault and must fail loudly
 * rather than be returned as if it were plaintext.
 */
@Converter
public class AesConverter implements AttributeConverter<String, String> {

    private static final int IV_BYTES = 12;          // GCM standard
    private static final int TAG_BITS = 128;         // GCM auth tag
    private static final String TRANSFORM = "AES/GCM/NoPadding";

    private static final SecureRandom RNG = new SecureRandom();

    @Override
    public String convertToDatabaseColumn(String plaintext) {
        if (plaintext == null) return null;
        String version = AesKeyHolder.getCurrentVersion();
        try {
            byte[] iv = new byte[IV_BYTES];
            RNG.nextBytes(iv);
            Cipher c = Cipher.getInstance(TRANSFORM);
            c.init(Cipher.ENCRYPT_MODE, AesKeyHolder.getKey(version),
                    new GCMParameterSpec(TAG_BITS, iv));
            byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ct, 0, combined, iv.length, ct.length);
            return "{" + version + "}" + Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("AES encryption failed", e);
        }
    }

    @Override
    public String convertToEntityAttribute(String stored) {
        if (stored == null) return null;
        try {
            if (stored.isEmpty() || stored.charAt(0) != '{') {
                throw new IllegalStateException(
                        "Stored value has no key-version prefix");
            }
            int close = stored.indexOf('}');
            if (close < 2) {
                throw new IllegalStateException(
                        "Malformed key-version prefix");
            }
            String version = stored.substring(1, close);
            SecretKey key = AesKeyHolder.getKey(version);

            byte[] combined = Base64.getDecoder()
                    .decode(stored.substring(close + 1));
            if (combined.length < IV_BYTES) {
                throw new IllegalStateException(
                        "Ciphertext too short - corrupted or truncated");
            }
            byte[] iv = new byte[IV_BYTES];
            System.arraycopy(combined, 0, iv, 0, IV_BYTES);
            byte[] ct = new byte[combined.length - IV_BYTES];
            System.arraycopy(combined, IV_BYTES, ct, 0, ct.length);
            Cipher c = Cipher.getInstance(TRANSFORM);
            c.init(Cipher.DECRYPT_MODE, key,
                    new GCMParameterSpec(TAG_BITS, iv));
            byte[] pt = c.doFinal(ct);
            return new String(pt, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("AES decryption failed", e);
        }
    }
}