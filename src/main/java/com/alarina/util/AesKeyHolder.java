package com.alarina.util;

import jakarta.annotation.PostConstruct;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Holds the AES keyring - every key version the application can
 * decrypt, plus which version it currently encrypts with.
 *
 * <p>Configured as:
 * <pre>
 *   alarina.crypto.current=v2
 *   alarina.crypto.keys.v2=${ALARINA_CRYPTO_KEY_V2}
 * </pre>
 *
 * <p>To rotate: add a new key under a new version, point current at
 * it, restart, then read and re-save the affected rows. Old rows stay
 * readable throughout because their own version stays in the ring.
 * A version is only safe to remove once no row references it.
 *
 * <p>JPA AttributeConverter instances are created by Hibernate, not
 * Spring, so they cannot use injection. The static bridge here is the
 * standard workaround - initialize once at startup, read forever after.
 */
@Component
@ConfigurationProperties(prefix = "alarina.crypto")
public class AesKeyHolder {

    private static volatile Map<String, SecretKey> RING;
    private static volatile String CURRENT;

    /** version -> base64 32-byte key. Bound from alarina.crypto.keys.* */
    private Map<String, String> keys = new HashMap<>();

    /** Which version new writes are encrypted with. */
    private String current;

    public Map<String, String> getKeys() { return keys; }
    public void setKeys(Map<String, String> keys) { this.keys = keys; }

    public String getCurrent() { return current; }
    public void setCurrent(String current) { this.current = current; }

    @PostConstruct
    public void init() {
        if (keys == null || keys.isEmpty()) {
            throw new IllegalStateException(
                    "No AES keys configured. Expected at least alarina.crypto.keys.<version>");
        }
        if (current == null || current.isBlank()) {
            throw new IllegalStateException(
                    "alarina.crypto.current must name the version used for new writes");
        }
        Map<String, SecretKey> ring = new HashMap<>();
        for (Map.Entry<String, String> e : keys.entrySet()) {
            String version = e.getKey();
            byte[] raw;
            try {
                raw = Base64.getDecoder().decode(e.getValue());
            } catch (IllegalArgumentException ex) {
                throw new IllegalStateException(
                        "alarina.crypto.keys." + version + " is not valid base64", ex);
            }
            if (raw.length != 32) {
                throw new IllegalStateException(
                        "alarina.crypto.keys." + version
                                + " must decode to exactly 32 bytes for AES-256. Got "
                                + raw.length + " bytes. Generate fresh: openssl rand -base64 32");
            }
            ring.put(version, new SecretKeySpec(raw, "AES"));
        }
        if (!ring.containsKey(current)) {
            throw new IllegalStateException(
                    "alarina.crypto.current=" + current
                            + " but no alarina.crypto.keys." + current + " is configured");
        }
        RING = Map.copyOf(ring);
        CURRENT = current;
    }

    /** Accessed by AesConverter at JPA conversion time. */
    static SecretKey getKey(String version) {
        Map<String, SecretKey> ring = RING;
        if (ring == null) {
            throw new IllegalStateException(
                    "AES keyring not initialized - AesKeyHolder bean not loaded yet");
        }
        SecretKey k = ring.get(version);
        if (k == null) {
            throw new IllegalStateException(
                    "No AES key configured for version '" + version
                            + "'. A row was encrypted with a key this application does not have.");
        }
        return k;
    }

    /** Accessed by AesConverter when encrypting a new value. */
    static String getCurrentVersion() {
        String c = CURRENT;
        if (c == null) {
            throw new IllegalStateException(
                    "AES keyring not initialized - AesKeyHolder bean not loaded yet");
        }
        return c;
    }
}