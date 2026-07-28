package com.alarina.config;

import com.alarina.security.RateLimitInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Registers Spring MVC interceptors. Currently only RateLimitInterceptor.
 *
 * <p>Applied to /api/** - after the REST API retirement the living
 * surface there is /api/health and /api/info, public unauthenticated
 * endpoints, and this keeps a basic flood guard on them. Browser login
 * and registration are NOT reachable from this layer (Spring Security
 * answers the login POST before MVC ever sees it); their rate limiting
 * lives in LoginRateLimitFilter inside the security chain.
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final RateLimitInterceptor rateLimitInterceptor;

    public WebMvcConfig(RateLimitInterceptor rateLimitInterceptor) {
        this.rateLimitInterceptor = rateLimitInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(rateLimitInterceptor)
                .addPathPatterns("/api/**");
    }
}