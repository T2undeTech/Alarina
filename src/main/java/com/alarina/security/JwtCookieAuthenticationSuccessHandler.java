package com.alarina.security;

import com.alarina.config.JwtProperties;
import com.alarina.service.AuditService;
import com.alarina.service.JwtService;
import org.springframework.beans.factory.annotation.Value;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * Called by Spring Security's formLogin after a successful authentication
 * via POST /auth/login. Generates a JWT for the authenticated user, writes
 * it to the 'alarina_jwt' HttpOnly cookie, and redirects the browser to a
 * role-appropriate dashboard.
 *
 * Phase 6 verification depends on this exact cookie name and properties.
 */
@Component
public class JwtCookieAuthenticationSuccessHandler implements AuthenticationSuccessHandler {

    public static final String JWT_COOKIE_NAME = "alarina_jwt";

    private final JwtService jwtService;
    private final AuditService auditService;
    private final long expirationMs;
    private final boolean cookieSecure;

    public JwtCookieAuthenticationSuccessHandler(
            JwtService jwtService,
            AuditService auditService,
            JwtProperties jwtProperties,
            @Value("${alarina.security.cookie-secure}") boolean cookieSecure) {
        this.jwtService   = jwtService;
        this.auditService = auditService;
        this.expirationMs = jwtProperties.getAccessTokenExpirationMs();
        this.cookieSecure = cookieSecure;
    }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request,
                                        HttpServletResponse response,
                                        Authentication authentication) throws IOException {

        UserPrincipal principal = (UserPrincipal) authentication.getPrincipal();
        Integer version = principal.getUser().getTokenVersion();
        java.util.Map<String, Object> claims = new java.util.HashMap<>();
        claims.put(JwtService.CLAIM_TOKEN_VERSION, version == null ? 0 : version);
        String jwt = jwtService.generateToken(claims, principal);

        Cookie cookie = new Cookie(JWT_COOKIE_NAME, jwt);
        cookie.setHttpOnly(true);                       // JavaScript cannot read this cookie
        cookie.setSecure(cookieSecure);                 // HTTPS-only in production; false in dev
        cookie.setPath("/");
        cookie.setMaxAge((int) (expirationMs / 1000));
        cookie.setAttribute("SameSite", "Lax");         // browser won't send this on cross-site
        // navigations - defense-in-depth for CSRF
        response.addCookie(cookie);

        auditService.recordLoginSuccess(
                principal.getUser(),
                request.getRemoteAddr(),
                request.getHeader("User-Agent"));

        // Redirect by role. authorities are populated by CustomUserDetailsService
        // as ROLE_ADMIN / ROLE_BUYER / ROLE_SELLER.
        String role = authentication.getAuthorities().stream()
                .findFirst()
                .map(a -> a.getAuthority().replace("ROLE_", ""))
                .orElse("BUYER");

        switch (role) {
            case "ADMIN"  -> response.sendRedirect("/admin/dashboard");
            case "SELLER" -> response.sendRedirect("/seller/dashboard");
            default        -> response.sendRedirect("/buyer/dashboard");
        }
    }
}