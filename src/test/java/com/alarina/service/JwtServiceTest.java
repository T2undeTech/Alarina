package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alarina.config.JwtProperties;
import java.util.Collection;
import java.util.Collections;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

@DisplayName("JwtService — token generation and validation")
class JwtServiceTest {

    private JwtService jwtService;

    // Throwaway test secret: base64 of 64 random-looking bytes → HS512.
    private static final String TEST_SECRET =
            "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWYwMTIzNDU2Nzg5YWJjZGVmMDEyMzQ1Njc4OWFiY2RlZg==";

    private final UserDetails testUser = new UserDetails() {
        @Override public Collection<? extends GrantedAuthority> getAuthorities() {
            return Collections.singletonList(new SimpleGrantedAuthority("ROLE_BUYER"));
        }
        @Override public String getPassword() { return "irrelevant"; }
        @Override public String getUsername() { return "test@alarina.local"; }
    };

    @BeforeEach
    void setUp() {
        JwtProperties props = new JwtProperties();
        props.setSecret(TEST_SECRET);
        props.setAccessTokenExpirationMs(900_000L);        // 15 minutes
        props.setRefreshTokenExpirationMs(604_800_000L);   // 7 days
        jwtService = new JwtService(props);
        jwtService.init();
    }

    @Test
    @DisplayName("generates a non-null token and extracts the correct username")
    void generatesAndExtractsUsername() {
        String token = jwtService.generateToken(testUser);
        assertNotNull(token, "token must not be null");
        assertEquals("test@alarina.local", jwtService.extractUsername(token));
    }

    @Test
    @DisplayName("isTokenValid returns true for a freshly generated token")
    void freshTokenIsValid() {
        String token = jwtService.generateToken(testUser);
        assertTrue(jwtService.isTokenValid(token, testUser));
    }

    @Test
    @DisplayName("isTokenExpired returns false for a freshly generated token")
    void freshTokenNotExpired() {
        String token = jwtService.generateToken(testUser);
        assertFalse(jwtService.isTokenExpired(token));
    }
}