package com.alarina.security;

import com.alarina.model.entity.User;
import com.alarina.repository.UserRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Enforces moderation state on EVERY request, not just at login.
 *
 * <p>Why this exists: Spring checks enabled=false only when authenticating, so
 * a user deactivated mid-session would keep browsing until they chose to log
 * out. That made deactivation depend on the offender's cooperation. This filter
 * closes that hole.
 *
 * <p>Per request, for an authenticated user, it re-reads the user FRESH from the
 * database (the session's principal is a snapshot taken at login and would be
 * stale), then:
 * <ul>
 *   <li>DEACTIVATED (enabled=false) - clear the auth context and the JWT/CSRF
 *       cookies (mirroring the logout handler) and redirect to the login page
 *       with an honest reason.</li>
 *   <li>SUSPENDED (suspendedUntil in the future) - stay logged in, but confine
 *       them to the suspension notice page. Server-side confinement, not a
 *       dismissible modal, so it can't be bypassed in the browser.</li>
 *   <li>RESTRICTED - untouched here. Restriction is deliberately narrow: browse
 *       and finish existing work; only create/accept are blocked, which the
 *       transaction gates already handle, and the banner explains why.</li>
 * </ul>
 *
 * <p>Cost: one extra DB read per request for logged-in users. That is the price
 * of immediate enforcement, and it is accepted deliberately.
 */
@Component
public class ModerationEnforcementFilter extends OncePerRequestFilter {

    /** Paths this filter must never block, or users would be locked out or loop. */
    private static final String SUSPENDED_PAGE = "/auth/suspended";

    private final UserRepository userRepository;

    public ModerationEnforcementFilter(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/auth/")          // login, logout
                || path.startsWith("/css/")
                || path.startsWith("/js/")
                || path.startsWith("/images/")
                || path.equals("/favicon.ico")
                || path.equals("/error")
                || path.startsWith("/webhooks/")
                || path.equals(SUSPENDED_PAGE);   // the notice page itself
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain)
            throws ServletException, IOException {

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal principal)) {
            chain.doFilter(request, response);
            return;
        }

        // Fresh read - the principal's User is a login-time snapshot and would
        // not reflect a moderation action taken since.
        User fresh = userRepository.findById(principal.getUser().getId()).orElse(null);
        if (fresh == null) {
            chain.doFilter(request, response);
            return;
        }

        // Deactivated - boot them out now.
        if (!fresh.isEnabled()) {
            SecurityContextHolder.clearContext();
            expireCookie(response, JwtCookieAuthenticationSuccessHandler.JWT_COOKIE_NAME, true);
            expireCookie(response, "XSRF-TOKEN", false);
            response.sendRedirect(request.getContextPath() + "/auth/login?error=deactivated");
            return;
        }

        // Suspended - confine to the notice page.
        if (fresh.getSuspendedUntil() != null
                && fresh.getSuspendedUntil().isAfter(Instant.now())) {
            response.sendRedirect(request.getContextPath() + SUSPENDED_PAGE);
            return;
        }

        chain.doFilter(request, response);
    }

    /** Expire a cookie the same way the logout handler does. */
    private void expireCookie(HttpServletResponse response, String name, boolean httpOnly) {
        Cookie c = new Cookie(name, "");
        c.setHttpOnly(httpOnly);
        c.setPath("/");
        c.setMaxAge(0);
        response.addCookie(c);
    }
}