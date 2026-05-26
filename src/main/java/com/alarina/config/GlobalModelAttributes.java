package com.alarina.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.ModelAttribute;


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
}