package com.alarina.security;

import io.github.bucket4j.Bucket;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Rate-limits the two anonymous credential-accepting POSTs - login and
 * registration - inside the security chain.
 *
 * <p>Placed here, not in an MVC interceptor, because Spring Security
 * processes the login POST before the request ever reaches the MVC
 * layer: an interceptor would see the GET that renders the form but
 * never the POST that submits credentials.
 *
 * <p>Two independent limits per login attempt:
 * <ul>
 *   <li>Per client IP - roomy: shared offices and mobile carriers put
 *       many honest users behind one address.</li>
 *   <li>Per targeted account (the submitted email) - tight: guesses at
 *       one account drain its own bucket no matter how many addresses
 *       the guesser spreads across.</li>
 * </ul>
 * Registration is limited per IP only (no target account exists yet).
 *
 * <p>On a block the browser is redirected back to the login page with a
 * neutral "too many attempts" message; a WARN line is the detection
 * signal (Phase 10 log monitoring watches it). No audit row is written:
 * a block happens before any credential is checked, so nothing was
 * attempted, and per-blocked-request rows would let an attacker flood
 * the audit log. Buckets refill every minute - a speed limit, never a
 * lockout.
 *
 * <p>Constructed with plain new in WebSecurityConfig (NOT a @Component),
 * so Spring Boot never auto-registers a second copy as a servlet filter.
 */
public class LoginRateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(LoginRateLimitFilter.class);

    private static final String LOGIN_PATH = "/auth/login";
    private static final String REGISTER_PATH = "/auth/register";
    private static final String BLOCK_REDIRECT = "/auth/login?error=throttled";

    /** Cap the account key length so a giant fake email cannot bloat the cache. */
    private static final int ACCOUNT_KEY_MAX = 254;

    private final BucketProvider bucketProvider;

    public LoginRateLimitFilter(BucketProvider bucketProvider) {
        this.bucketProvider = bucketProvider;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain)
            throws ServletException, IOException {

        String path = request.getServletPath();
        boolean isPost = "POST".equalsIgnoreCase(request.getMethod());
        boolean isLogin = isPost && LOGIN_PATH.equals(path);
        boolean isRegister = isPost && REGISTER_PATH.equals(path);

        if (!isLogin && !isRegister) {
            chain.doFilter(request, response);
            return;
        }

        String clientIp = request.getRemoteAddr();

        // Per-IP flood limit applies to both login and registration.
        Bucket ipBucket = bucketProvider.resolveAuthIpBucket(clientIp);
        if (!ipBucket.tryConsume(1)) {
            log.warn("Auth rate limit (per-IP) exceeded: ip={}, path={}", clientIp, path);
            response.sendRedirect(BLOCK_REDIRECT);
            return;
        }

        // Per-account guessing brake applies to login only.
        if (isLogin) {
            String email = request.getParameter("email");
            if (email != null && !email.isBlank()) {
                String accountKey = normaliseEmail(email);
                Bucket acctBucket = bucketProvider.resolveAuthAccountBucket(accountKey);
                if (!acctBucket.tryConsume(1)) {
                    log.warn("Auth rate limit (per-account) exceeded: account={}, ip={}",
                            accountKey, clientIp);
                    response.sendRedirect(BLOCK_REDIRECT);
                    return;
                }
            }
        }

        chain.doFilter(request, response);
    }

    /** Match how UserService stores and looks up emails: trimmed, lower-cased. */
    private String normaliseEmail(String email) {
        String normalised = email.trim().toLowerCase();
        return normalised.length() <= ACCOUNT_KEY_MAX
                ? normalised
                : normalised.substring(0, ACCOUNT_KEY_MAX);
    }
}