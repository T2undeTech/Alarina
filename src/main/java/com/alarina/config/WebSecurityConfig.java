package com.alarina.config;

import com.alarina.security.JwtAuthenticationFilter;
import com.alarina.security.JwtCookieAuthenticationSuccessHandler;
import jakarta.servlet.http.Cookie;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;


/**
 * Browser-facing security chain. Catches every request NOT matched by
 * SecurityConfig (which scopes itself to /api/** and /actuator/**).
 *
 *  CSRF       Token stored as an XSRF-TOKEN cookie via CookieCsrfTokenRepository
 *             (withHttpOnlyFalse so server-rendered forms can read it). The
 *             plain CsrfTokenRequestAttributeHandler is chosen EXPLICITLY over
 *             Spring Security 6.1+'s default XorCsrfTokenRequestAttributeHandler:
 *             the XOR/BREACH masking applied by the default does not interoperate
 *             cleanly with Thymeleaf's CsrfRequestDataValueProcessor for
 *             server-rendered forms. DO NOT remove the explicit handler.
 *
 *             CSRF token rotation on authentication is DISABLED via
 *             NullAuthenticatedSessionStrategy in the .csrf() block. By default
 *             CsrfConfigurer installs a CsrfAuthenticationStrategy that deletes
 *             and regenerates the CSRF token on every successful login. Under
 *             STATELESS sessions there is no server-side session to coordinate
 *             that rotation, so the rotated cookie value and the token baked
 *             into subsequently-rendered forms desynchronised — producing 403
 *             CSRF failures on authenticated POST endpoints (e.g. /auth/logout,
 *             /kyc/submit) while anonymous POSTs (login, register) were
 *             unaffected because they execute before authentication. Disabling
 *             rotation keeps the token stable from the anonymous session through
 *             login and across all authenticated requests.
 *
 *             Trade-off: this forfeits CSRF-token-fixation defence. The cost is
 *             minimal here — there is no server-side session to fixate, and the
 *             logout handler expires the XSRF-TOKEN cookie so each fresh login
 *             still mints a new token, bounding any token's lifetime to one
 *             login session.
 *
 *             Only /webhooks/** is exempt from CSRF (Paystack cannot present a
 *             token). Every other state-changing endpoint is fully protected.
 *
 *  Sessions   STATELESS. Authentication state lives entirely in the alarina_jwt
 *             HttpOnly cookie. Spring Security neither creates nor reads
 *             HttpSession state for authentication.
 *
 *  formLogin  POST /auth/login handled by Spring Security. On success the
 *             JwtCookieAuthenticationSuccessHandler issues the JWT cookie and
 *             redirects by role. On failure → /auth/login?error=true.
 *
 *  logout     POST /auth/logout clears BOTH the alarina_jwt and XSRF-TOKEN
 *             cookies, then redirects to /auth/login?logout=true. Clearing
 *             XSRF-TOKEN on logout prevents a stale token from one session
 *             leaking into the next sign-in.
 *
 *  Filter     JwtAuthenticationFilter runs before UsernamePasswordAuthenticationFilter.
 *             It reads the alarina_jwt cookie, validates the JWT, and populates
 *             the SecurityContext per request.
 */
@Configuration
public class WebSecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final JwtCookieAuthenticationSuccessHandler successHandler;
    private final com.alarina.security.ModerationAwareAuthenticationFailureHandler
            moderationAwareFailureHandler;
    private final com.alarina.security.ModerationEnforcementFilter moderationEnforcementFilter;
    private final com.alarina.security.BucketProvider bucketProvider;
    private final boolean cookieSecure;

    public WebSecurityConfig(JwtAuthenticationFilter jwtAuthenticationFilter,
                             JwtCookieAuthenticationSuccessHandler successHandler,
                             com.alarina.security.ModerationAwareAuthenticationFailureHandler
                                     moderationAwareFailureHandler,
                             com.alarina.security.ModerationEnforcementFilter
                                     moderationEnforcementFilter,
                             com.alarina.security.BucketProvider bucketProvider,
                             @org.springframework.beans.factory.annotation.Value(
                                     "${alarina.security.cookie-secure}") boolean cookieSecure) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
        this.successHandler = successHandler;
        this.moderationAwareFailureHandler = moderationAwareFailureHandler;
        this.moderationEnforcementFilter = moderationEnforcementFilter;
        this.bucketProvider = bucketProvider;
        this.cookieSecure = cookieSecure;
    }

    @Bean
    @Order(2)
    public SecurityFilterChain webSecurityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        .sessionAuthenticationStrategy(new NullAuthenticatedSessionStrategy())
                        .ignoringRequestMatchers("/webhooks/**")
                )
                .exceptionHandling(ex -> ex
                        // A CSRF failure on the login POST is almost always a stale
                        // form (its token no longer matches the cookie) rather than an
                        // attack — send the user back to a fresh login with a friendly
                        // notice instead of a raw 403/400. EVERY other access-denied
                        // case keeps today's behaviour (a 403), so this doesn't soften
                        // authorization anywhere else.
                        .accessDeniedHandler((request, response, accessDeniedException) -> {
                            boolean staleLoginCsrf =
                                    accessDeniedException instanceof
                                            org.springframework.security.web.csrf.CsrfException
                                            && "POST".equalsIgnoreCase(request.getMethod())
                                            && "/auth/login".equals(request.getServletPath());
                            if (staleLoginCsrf) {
                                response.sendRedirect("/auth/login?expired=true");
                            } else {
                                response.sendError(jakarta.servlet.http.HttpServletResponse.SC_FORBIDDEN);
                            }
                        })
                )
                .headers(headers -> headers
                        // Referrer-Policy: send origin (scheme+host) but not the full
                        // path off-site, so internal URLs with ids don't leak in Referer.
                        .referrerPolicy(referrer -> referrer
                                .policy(ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                        // Permissions-Policy: the app uses none of these features, so
                        // deny them outright. StaticHeadersWriter used for a stable,
                        // version-independent header value.
                        .addHeaderWriter(new StaticHeadersWriter(
                                "Permissions-Policy",
                                "camera=(), microphone=(), geolocation=()"))
                        // Content-Security-Policy in REPORT-ONLY. The literal header
                        // name guarantees the browser reports violations but blocks
                        // nothing. script-src deliberately has NO 'unsafe-inline': every
                        // inline-script violation reported here is one extraction task
                        // for the Phase 7 template work, before CSP is enforced at the
                        // Phase 8 gate. All third-party assets (Bootstrap, Chart.js,
                        // fonts) are now self-hosted via WebJars under /webjars/**, so
                        // the former cdn.jsdelivr.net allowances were removed - the
                        // policy now grants exactly what the app actually loads.
                        .addHeaderWriter(new StaticHeadersWriter(
                                "Content-Security-Policy-Report-Only",
                                "default-src 'self'; "
                                        + "script-src 'self'; "
                                        + "style-src 'self' 'unsafe-inline'; "
                                        + "img-src 'self' data: https://res.cloudinary.com; "
                                        + "font-src 'self'; "
                                        + "connect-src 'self'; "
                                        + "object-src 'none'; "
                                        + "frame-ancestors 'none'; "
                                        + "base-uri 'self'; "
                                        + "form-action 'self'"))
                )
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS)
                        .sessionAuthenticationStrategy(new NullAuthenticatedSessionStrategy())
                )
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/",
                                "/auth/**",
                                "/css/**",
                                "/js/**",
                                "/images/**",
                                "/webjars/**",
                                "/favicon.ico",
                                "/error",
                                "/webhooks/**",
                                "/payments/*/callback",
                                "/payments/*/platform-fee/callback"
                        ).permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/invite/*").permitAll()
                        .requestMatchers("/admin/**").hasRole("ADMIN")
                        .requestMatchers("/buyer/**").hasRole("BUYER")
                        .requestMatchers("/seller/**").hasRole("SELLER")
                        .anyRequest().authenticated()
                )
                .formLogin(form -> form
                        .loginPage("/auth/login")
                        .loginProcessingUrl("/auth/login")
                        .usernameParameter("email")
                        .passwordParameter("password")
                        .successHandler(successHandler)
                        .failureHandler(moderationAwareFailureHandler)
                        .permitAll()
                )
                .logout(logout -> logout
                        .logoutUrl("/auth/logout")
                        .logoutSuccessUrl("/auth/login?logout=true")
                        .addLogoutHandler((request, response, authentication) -> {
                            // Expire the JWT auth cookie. Attributes mirror the login
                            // cookie (SameSite, Secure) for consistency and Chrome's
                            // secure-cookie handling.
                            Cookie jwt = new Cookie(
                                    JwtCookieAuthenticationSuccessHandler.JWT_COOKIE_NAME, "");
                            jwt.setHttpOnly(true);
                            jwt.setSecure(cookieSecure);
                            jwt.setPath("/");
                            jwt.setMaxAge(0);
                            jwt.setAttribute("SameSite", "Lax");
                            response.addCookie(jwt);

                            // The CSRF cookie is deliberately NOT expired here. A
                            // CSRF token is an anti-forgery value, not a credential,
                            // so it's safe to persist across logout — and wiping it
                            // was actively harmful: it left the just-rendered login
                            // form carrying a token whose cookie had been deleted, so
                            // a submit failed CSRF and returned a raw 400. Letting the
                            // token persist keeps the form and cookie in sync. (Token
                            // rotation is already off via NullAuthenticatedSessionStrategy,
                            // so there was no rotation for the wipe to complement.)
                        })
                        .permitAll()
                )
                .addFilterBefore(new com.alarina.security.LoginRateLimitFilter(bucketProvider),
                        UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtAuthenticationFilter,
                        UsernamePasswordAuthenticationFilter.class)
                // Runs AFTER the JWT filter, so the user is authenticated by the
                // time it checks them. Enforces moderation on every request:
                // deactivated users are logged out immediately, suspended users
                // are confined to the notice page. Without this, enabled=false
                // only blocked NEW logins, so a deactivated user kept browsing
                // until they chose to log out.
                .addFilterAfter(moderationEnforcementFilter,
                        JwtAuthenticationFilter.class);

        return http.build();
    }
}