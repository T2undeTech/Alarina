package com.alarina.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.AuditLogRepository;
import com.alarina.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Web-security detail tests — the security response headers, CSRF protection on
 * forms, and the login cookie's flags. The last automated batch.
 *
 * <p>Headers: every response should carry the hardening headers the security
 * chain sets (Referrer-Policy, Permissions-Policy, and a report-only Content-
 * Security-Policy). CSRF: a state-changing POST without a valid anti-forgery
 * token must be refused (403), the same POST with a token must pass the CSRF
 * check, and the webhook endpoint (which an outside payment provider calls, and
 * cannot present a token) must be exempt. Cookie: a real login must issue the
 * alarina_jwt cookie with the protective flags set.
 *
 * <p>The login test (test 7) also covers the one authentication leg the earlier
 * web tests did not: the earlier tests minted a token directly and attached it as
 * a cookie, bypassing the login form; this drives a genuine login through the
 * form, the success handler, and the cookie issuance.
 *
 * <p>NOT @Transactional (the login re-reads the user from the database and the
 * success handler runs on the servlet thread); the one login user is cleaned up
 * in @AfterEach. @SpringBootTest with the full chain via @AutoConfigureMockMvc.
 * The test profile inherits cookie-secure=false (no test-profile override), so
 * the Secure flag is expected false here (it is true in production).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WebSecurityHeadersCsrfTest {

    private static final String LOGIN_EMAIL = "headers-csrf-login@example.com";
    private static final String LOGIN_PASSWORD = "test-password-123";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private AuditLogRepository auditLogRepository;

    private User loginUser;

    @AfterEach
    void tearDown() {
        if (loginUser != null) {
            // The login writes an audit_logs row keyed by the actor, so that child
            // row must be deleted before the user (FK order) — the same non-
            // transactional-cleanup lesson as the rollback batch.
            auditLogRepository.deleteAll(auditLogRepository.findByActor(loginUser));
            userRepository.findById(loginUser.getId()).ifPresent(userRepository::delete);
        }
    }

    // ── Security response headers ───────────────────────────────────────

    @Test
    @DisplayName("Responses carry the Referrer-Policy header")
    void response_carriesReferrerPolicyHeader() throws Exception {
        mockMvc.perform(get("/auth/login"))
                .andExpect(header().string("Referrer-Policy", "strict-origin-when-cross-origin"));
    }

    @Test
    @DisplayName("Responses carry the Permissions-Policy header")
    void response_carriesPermissionsPolicyHeader() throws Exception {
        mockMvc.perform(get("/auth/login"))
                .andExpect(header().string("Permissions-Policy",
                        "camera=(), microphone=(), geolocation=()"));
    }

    @Test
    @DisplayName("Responses carry a report-only Content-Security-Policy header")
    void response_carriesContentSecurityPolicyReportOnlyHeader() throws Exception {
        MvcResult result = mockMvc.perform(get("/auth/login")).andReturn();
        String csp = result.getResponse().getHeader("Content-Security-Policy-Report-Only");
        assertNotNull(csp, "the report-only CSP header must be present");
        assertTrue(csp.contains("default-src 'self'"),
                "the CSP must restrict the default source to self");
    }

    // ── CSRF protection ─────────────────────────────────────────────────

    @Test
    @DisplayName("A state-changing POST with no CSRF token is refused")
    void post_withoutCsrfToken_isForbidden() throws Exception {
        mockMvc.perform(post("/auth/register"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("A state-changing POST with a valid CSRF token passes the CSRF check")
    void post_withCsrfToken_passesCsrf() throws Exception {
        // With a valid token the request is not CSRF-rejected; it proceeds into the
        // register handler. Whatever the handler then returns, it must not be a 403.
        MvcResult result = mockMvc.perform(post("/auth/register").with(csrf())).andReturn();
        assertFalse(result.getResponse().getStatus() == 403,
                "a POST with a valid CSRF token must not be refused as a CSRF failure");
    }

    @Test
    @DisplayName("The webhook endpoint is exempt from CSRF (an outside provider cannot present a token)")
    void webhookPost_withoutCsrfToken_isNotCsrfBlocked() throws Exception {
        // /webhooks/** is CSRF-exempt, so a token-less POST is NOT refused for CSRF.
        // It will likely fail the Paystack signature check instead (a 400/401), which
        // still proves the point: the request got past CSRF to the handler.
        MvcResult result = mockMvc.perform(post("/webhooks/paystack")).andReturn();
        assertFalse(result.getResponse().getStatus() == 403,
                "the webhook endpoint must not be refused for CSRF (it is exempt)");
    }

    // ── The login cookie's flags (and the login leg itself) ─────────────

    @Test
    @DisplayName("A real login issues the alarina_jwt cookie with HttpOnly and SameSite=Lax set")
    void login_issuesJwtCookieWithProtectiveFlags() throws Exception {
        loginUser = persistLoginUser();

        MvcResult result = mockMvc.perform(post("/auth/login")
                        .with(csrf())
                        .param("email", LOGIN_EMAIL)
                        .param("password", LOGIN_PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        Cookie jwt = result.getResponse().getCookie("alarina_jwt");
        assertNotNull(jwt, "a successful login must issue the alarina_jwt cookie");
        assertTrue(jwt.isHttpOnly(),
                "the auth cookie must be HttpOnly so JavaScript cannot read it");
        assertEquals("Lax", jwt.getAttribute("SameSite"),
                "the auth cookie must be SameSite=Lax");
        // The test profile inherits cookie-secure=false, so Secure is false here
        // (it is true in production over HTTPS).
        assertFalse(jwt.getSecure(),
                "in the test profile the Secure flag is false (it is true in production)");
    }

    private User persistLoginUser() {
        User u = new User();
        u.setEmail(LOGIN_EMAIL);
        u.setFullName("Headers Csrf Login");
        // A REAL hash the encoder can verify — the shaped dummy hash used elsewhere
        // verifies nothing, so a login against it would fail and issue no cookie.
        u.setPasswordHash(passwordEncoder.encode(LOGIN_PASSWORD));
        u.setRole(UserRole.BUYER);
        u.setKycStatus(KycStatus.VERIFIED);
        u.setEnabled(true);
        u.setPhoneNumber("+234800" + Math.abs(LOGIN_EMAIL.hashCode() % 10000000));
        return userRepository.save(u);
    }
}