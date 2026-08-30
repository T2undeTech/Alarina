package com.alarina.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.UserRepository;
import com.alarina.security.UserPrincipal;
import com.alarina.service.JwtService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Web-layer security tests — real HTTP requests through the full security chain.
 *
 * <p>Where the service-layer tests proved each service refuses an unauthorized
 * call (throwing AccessDenied), these prove the security chain refuses the
 * request FIRST, at the HTTP boundary, before any controller or service is
 * reached. This is the defence-in-depth layer: the front door, not the vault.
 *
 * <p>Authentication is exercised for real (not simulated with a mock principal):
 * a genuine JWT is minted with the application's own JwtService and attached as
 * the alarina_jwt cookie, exactly as a browser would carry it after login. The
 * real JwtAuthenticationFilter then reads the cookie, validates the token, and
 * populates the security context — so these tests cover the actual cookie-to-
 * principal path end to end.
 *
 * <p>The access matrix under test (from WebSecurityConfig): /admin/** needs role
 * ADMIN, /seller/** needs role SELLER, /buyer/** needs role BUYER; /auth/** is
 * public; everything else needs authentication. Unauthenticated requests to a
 * protected page are redirected to the login page (a 3xx); an authenticated
 * request for the wrong role is forbidden (403); the right role is allowed (200).
 *
 * <p>NOTE: unlike the service-layer tests, this is NOT @Transactional. The
 * request runs on the servlet thread and the JWT filter re-loads the user from
 * the database via CustomUserDetailsService, so the test users must be committed
 * to be visible to that lookup. Users are cleaned up in @AfterEach. The requests
 * are read-only GETs, so they create no other data to undo.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WebSecurityAccessTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private UserRepository userRepository;

    private User admin;
    private User buyer;
    private User seller;

    @BeforeEach
    void setUp() {
        admin = persistUser("websec-admin@example.com", "Web Admin", UserRole.ADMIN);
        buyer = persistUser("websec-buyer@example.com", "Web Buyer", UserRole.BUYER);
        seller = persistUser("websec-seller@example.com", "Web Seller", UserRole.SELLER);
    }

    @AfterEach
    void tearDown() {
        userRepository.delete(admin);
        userRepository.delete(buyer);
        userRepository.delete(seller);
    }

    private User persistUser(String email, String fullName, UserRole role) {
        User u = new User();
        u.setEmail(email);
        u.setFullName(fullName);
        u.setPasswordHash("$2a$12$abcdefghijklmnopqrstuvABCDEFGHIJKLMNOPQRSTUVWXYZ0123");
        u.setRole(role);
        u.setKycStatus(KycStatus.VERIFIED);
        u.setEnabled(true);
        u.setPhoneNumber("+234800" + Math.abs(email.hashCode() % 10000000));
        return userRepository.save(u);
    }

    /** A real alarina_jwt cookie for the given user, minted by the app's own
     *  JwtService — exactly what a browser carries after logging in. */
    private Cookie cookieFor(User user) {
        String token = jwtService.generateToken(new UserPrincipal(user));
        return new Cookie("alarina_jwt", token);
    }

    // ── Unauthenticated requests are blocked ────────────────────────────

    @Test
    @DisplayName("An unauthenticated request to an admin page is redirected to login")
    void noCookie_adminPage_redirectsToLogin() throws Exception {
        mockMvc.perform(get("/admin/dashboard"))
                .andExpect(status().is3xxRedirection());
    }

    @Test
    @DisplayName("An unauthenticated request to a seller page is redirected to login")
    void noCookie_sellerPage_redirectsToLogin() throws Exception {
        mockMvc.perform(get("/seller/dashboard"))
                .andExpect(status().is3xxRedirection());
    }

    // ── The right role is allowed ───────────────────────────────────────

    @Test
    @DisplayName("An admin can reach an admin page")
    void adminCookie_adminPage_isAllowed() throws Exception {
        mockMvc.perform(get("/admin/dashboard").cookie(cookieFor(admin)))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("A seller can reach a seller page")
    void sellerCookie_sellerPage_isAllowed() throws Exception {
        mockMvc.perform(get("/seller/dashboard").cookie(cookieFor(seller)))
                .andExpect(status().isOk());
    }

    // ── KYC gate on the Payout Account page ─────────────────────────────
    @Test
    @DisplayName("A seller who has not completed KYC is redirected from the Payout Account page to verification")
    void sellerWithoutKyc_payoutAccountPage_redirectsToKycVerification() throws Exception {
        // A SELLER whose identity is not yet verified (NOT_SUBMITTED — the state a
        // user begins in). The role check passes (@PreAuthorize hasRole SELLER),
        // but the KYC gate must still turn them away to the verification page.
        User unverifiedSeller = persistUser(
                "websec-unverified-seller@example.com", "Unverified Seller", UserRole.SELLER);
        unverifiedSeller.setKycStatus(KycStatus.NOT_SUBMITTED);
        userRepository.save(unverifiedSeller);

        // Clean up in finally: this file is not @Transactional and @AfterEach only
        // removes the three shared fixtures, so an assertion failure here must not
        // strand the committed row (its unique email would then red every later run
        // at persistUser).
        try {
            mockMvc.perform(get("/seller/bank-account").cookie(cookieFor(unverifiedSeller)))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl("/kyc/submit"));
        } finally {
            userRepository.delete(unverifiedSeller);
        }
    }

    // ── The wrong role is forbidden (the key authorization checks) ──────

    @Test
    @DisplayName("A seller cannot reach an admin page")
    void sellerCookie_adminPage_isForbidden() throws Exception {
        mockMvc.perform(get("/admin/dashboard").cookie(cookieFor(seller)))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("A buyer cannot reach a seller page")
    void buyerCookie_sellerPage_isForbidden() throws Exception {
        mockMvc.perform(get("/seller/dashboard").cookie(cookieFor(buyer)))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("An admin cannot reach a seller page (the role gates are exclusive)")
    void adminCookie_sellerPage_isForbidden() throws Exception {
        mockMvc.perform(get("/seller/dashboard").cookie(cookieFor(admin)))
                .andExpect(status().isForbidden());
    }

    // ── Public routes and bad tokens ────────────────────────────────────

    @Test
    @DisplayName("The login page is public")
    void noCookie_loginPage_isOk() throws Exception {
        mockMvc.perform(get("/auth/login"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("A garbage JWT cookie does not authenticate — the request is still blocked")
    void garbageCookie_adminPage_redirectsToLogin() throws Exception {
        mockMvc.perform(get("/admin/dashboard").cookie(new Cookie("alarina_jwt", "not-a-real-token")))
                .andExpect(status().is3xxRedirection());
    }
}