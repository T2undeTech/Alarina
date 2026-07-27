package com.alarina.security;

import com.alarina.service.AuditService;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.stereotype.Component;

/**
 * Handles every failed login: records the attempt in the security audit
 * log, then tells a deactivated user the truth.
 *
 * <p>Routing: the old config sent every failure to /auth/login?error=true,
 * so a deactivated account was told "invalid email or password" -
 * misleading, and it hides a real account state from its owner. Spring
 * distinguishes the case by throwing DisabledException (enabled=false);
 * that routes to a distinct URL so the login page can say what actually
 * happened. Every other failure keeps the generic message, which is
 * correct - we do NOT want to reveal whether an email exists.
 *
 * <p>The failure URL is computed into a local variable per request and
 * passed straight to the redirect. The previous version called
 * setDefaultFailureUrl() per request, which mutates this singleton's
 * shared state: two concurrent failures could race and one user could
 * be redirected to the other request's URL. saveException() is retained
 * so behaviour is otherwise identical to the superclass.
 *
 * <p>Audit: every failure writes a LOGIN_FAILED row via AuditService
 * (attempted email, failure reason, IP, User-Agent - never the
 * password). AuditService never throws, so the redirect always runs.
 */
@Component
public class ModerationAwareAuthenticationFailureHandler
        extends SimpleUrlAuthenticationFailureHandler {

    private final AuditService auditService;

    public ModerationAwareAuthenticationFailureHandler(AuditService auditService) {
        this.auditService = auditService;
    }

    @Override
    public void onAuthenticationFailure(HttpServletRequest request,
                                        HttpServletResponse response,
                                        AuthenticationException exception)
            throws IOException, ServletException {

        auditService.recordLoginFailure(
                request.getParameter("email"),
                exception.getClass().getSimpleName(),
                request.getRemoteAddr(),
                request.getHeader("User-Agent"));

        String failureUrl = (exception instanceof DisabledException)
                ? "/auth/login?error=deactivated"
                : "/auth/login?error=true";

        saveException(request, exception);
        getRedirectStrategy().sendRedirect(request, response, failureUrl);
    }
}