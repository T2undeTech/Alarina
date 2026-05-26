package com.alarina.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;

import java.util.function.Supplier;

/**
 * CSRF token handler that eagerly resolves the deferred CsrfToken Supplier
 * and stores the concrete CsrfToken instance in request attributes.
 *
 * <p><b>Why this exists.</b> Spring Security 6's default
 * {@link CsrfTokenRequestAttributeHandler} stores a {@code Supplier<CsrfToken>}
 * under the request attribute names {@code CsrfToken.class.getName()} and
 * {@code "_csrf"} (deferred loading optimisation). Several downstream
 * consumers — most importantly the {@code CsrfRequestDataValueProcessor}
 * that Thymeleaf relies on to auto-inject the hidden {@code _csrf} input
 * into rendered forms — cast the attribute directly to {@code CsrfToken}
 * and skip injection on cast failure. The result is silent CSRF form
 * injection failure on user-rendered forms (logout button, KYC submit,
 * any other authenticated-page form), causing legitimate POSTs to be
 * rejected with HTTP 403.
 *
 * <p>This handler resolves the deferred Supplier inside the CSRF filter's
 * {@code handle()} call and stores the actual {@code CsrfToken} in the
 * attributes, eliminating the cast failure. The cost is one unconditional
 * token resolution per request — read the XSRF-TOKEN cookie if present,
 * or generate-and-store-to-cookie if absent. Negligible overhead for an
 * application of this size, and standard practice for stateless web apps
 * that mix server-side form rendering with cookie-based CSRF storage.
 */
public class EagerCsrfTokenRequestHandler extends CsrfTokenRequestAttributeHandler {

    @Override
    public void handle(HttpServletRequest request,
                       HttpServletResponse response,
                       Supplier<CsrfToken> deferredCsrfToken) {

        // Eagerly resolve to a concrete CsrfToken — reads existing cookie
        // value if present, otherwise generates a fresh token and writes
        // it to the response cookie.
        CsrfToken resolved = deferredCsrfToken.get();

        // Store the actual CsrfToken (not a Supplier) under both standard
        // attribute names so every downstream consumer — including
        // Thymeleaf's CsrfRequestDataValueProcessor, our own
        // GlobalModelAttributes resolver, and any custom template logic —
        // sees a CsrfToken instance and not a Supplier wrapper.
        request.setAttribute(HttpServletRequest.class.getName(), request);
        request.setAttribute(CsrfToken.class.getName(), resolved);
        request.setAttribute(resolved.getParameterName(), resolved);  // typically "_csrf"
    }
}