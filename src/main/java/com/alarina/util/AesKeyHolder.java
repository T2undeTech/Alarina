package com.alarina.util;

import jakarta.annotation.PostConstruct;
import java.util.Base64;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Loads the AES-256 key from application properties at startup and
 * exposes it via a static accessor for the JPA {@link AesConverter}.
 *
 * <p>JPA AttributeConverter instances are created by Hibernate (not
 * Spring), so they can't use field/constructor injection. The static
 * bridge here is the standard workaround — initialize once at app
 * startup, read forever after.
 */
@Component
public class AesKeyHolder {

    private static volatile SecretKey KEY;

    private final String base64Key;

    public AesKeyHolder(@Value("${alarina.security.aes-key}") String base64Key) {
        this.base64Key = base64Key;
    }

    @PostConstruct
    public void init() {
        byte[] raw = Base64.getDecoder().decode(base64Key);
        if (raw.length != 32) {
            throw new IllegalStateException(
                    "alarina.security.aes-key must decode to exactly 32 bytes for AES-256. "
                            + "Got " + raw.length + " bytes. Generate fresh: openssl rand -base64 32");
        }
        KEY = new SecretKeySpec(raw, "AES");
    }

    /** Accessed by AesConverter at JPA conversion time. */
    static SecretKey getKey() {
        SecretKey k = KEY;
        if (k == null) {
            throw new IllegalStateException(
                    "AES key not initialized — AesKeyHolder bean not loaded yet");
        }
        return k;
    }
}