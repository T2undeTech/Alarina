package com.alarina.security;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.stereotype.Component;

/**
 * Tells a deactivated user the truth at login.
 *
 * <p>The old config sent every failure to /auth/login?error=true, so a
 * deactivated account was told "invalid email or password" - misleading, and it
 * hides a real account state from its owner. Spring already distinguishes the
 * case by throwing DisabledException (enabled=false); this handler routes that
 * to a distinct URL so the login page can say what actually happened. Every
 * other failure keeps the original generic message, which is correct - we do NOT
 * want to reveal whether an email exists.
 */
@Component
public class ModerationAwareAuthenticationFailureHandler
        extends SimpleUrlAuthenticationFailureHandler {

    @Override
    public void onAuthenticationFailure(HttpServletRequest request,
                                        HttpServletResponse response,
                                        AuthenticationException exception)
            throws IOException, ServletException {
        if (exception instanceof DisabledException) {
            setDefaultFailureUrl("/auth/login?error=deactivated");
        } else {
            setDefaultFailureUrl("/auth/login?error=true");
        }
        super.onAuthenticationFailure(request, response, exception);
    }
}