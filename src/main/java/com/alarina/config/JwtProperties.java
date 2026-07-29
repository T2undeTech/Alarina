package com.alarina.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "alarina.jwt")
public class JwtProperties {

    @NotBlank(message = "alarina.jwt.secret must be set")
    private String secret;

    @Min(value = 60_000L, message = "alarina.jwt.access-token-expiration-ms must be at least 60000 (1 minute)")
    private long accessTokenExpirationMs;

    public String getSecret() { return secret; }
    public void setSecret(String secret) { this.secret = secret; }

    public long getAccessTokenExpirationMs() { return accessTokenExpirationMs; }
    public void setAccessTokenExpirationMs(long accessTokenExpirationMs) {
        this.accessTokenExpirationMs = accessTokenExpirationMs;
    }

}