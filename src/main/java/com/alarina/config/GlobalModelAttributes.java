package com.alarina.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.ModelAttribute;
import java.util.function.Supplier;

/**
 * Exposes the current request URI to every Thymeleaf view as ${currentPath}.
 *
 * Thymeleaf 3.1 removed the #request expression utility object, so templates
 * can no longer call ${#request.requestURI}. This advice fills that gap by
 * injecting the request path as a model attribute before every controller
 * method runs.
 *
 * Used by layout.html navbar for active-link highlighting:
 *   th:classappend="${currentPath.startsWith('/buyer/dashboard')} ? 'active'"
 *
 * Scoped to com.alarina.controller so it only fires for our @Controller and
 * @RestController beans (not Spring's framework controllers). The negligible
 * extra work on REST API requests is harmless — the model attribute is unused
 * when the response body is serialized as JSON.
 */
@ControllerAdvice(basePackages = "com.alarina.controller")
public class GlobalModelAttributes {

    @ModelAttribute("currentPath")
    public String currentPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri != null ? uri : "";
    }

    /**
     * Resolves the current CsrfToken into a model attribute named "csrf"
     * for use in Thymeleaf forms.
     *
     * <p>Spring Security 6 stores the CSRF token in the request attribute as
     * a Supplier<CsrfToken> (deferred loading). Thymeleaf's auto-injection
     * via CsrfRequestDataValueProcessor handles this for forms rendered by
     * Spring's built-in form-login, but for custom POST forms on authenticated
     * pages (logout, KYC submit, etc.) the deferred Supplier sometimes is not
     * unwrapped in time, causing the hidden _csrf input to be missing — which
     * the CsrfFilter then rejects with HTTP 403.
     *
     * <p>This method unwraps the Supplier eagerly and exposes the CsrfToken
     * directly, letting templates render the hidden input explicitly.
     */
    @ModelAttribute("csrf")
    public CsrfToken resolveCsrfToken(HttpServletRequest request) {
        Object attr = request.getAttribute(CsrfToken.class.getName());
        if (attr instanceof CsrfToken token) {
            return token;
        }
        if (attr instanceof Supplier<?> supplier) {
            Object resolved = supplier.get();
            return (resolved instanceof CsrfToken token) ? token : null;
        }
        return null;
    }
}