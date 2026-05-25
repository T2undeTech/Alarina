package com.alarina.config;

import com.alarina.security.JwtAuthenticationFilter;
import com.alarina.security.JwtCookieAuthenticationSuccessHandler;
import jakarta.servlet.http.Cookie;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;

/**
 * Browser-facing security chain. Catches every request NOT matched by
 * SecurityConfig (which scopes itself to /api/** and /actuator/**).
 *
 *  - CSRF: enabled, token stored in XSRF-TOKEN cookie (CookieCsrfTokenRepository).
 *          Webhooks (/webhooks/**) and the /api/** chain are exempt.
 *  - Sessions: STATELESS — authentication state lives entirely in the
 *              alarina_jwt cookie. No HttpSession, no JSESSIONID.
 *  - formLogin: Spring Security handles POST /auth/login. On success,
 *               JwtCookieAuthenticationSuccessHandler issues the JWT cookie
 *               and redirects by role. On failure, redirects to
 *               /auth/login?error=true.
 *  - logout: POST /auth/logout clears the alarina_jwt cookie and redirects to
 *            /auth/login?logout=true.
 *  - JwtAuthenticationFilter: reads the cookie, populates SecurityContext.
 */
@Configuration
public class WebSecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final JwtCookieAuthenticationSuccessHandler successHandler;

    public WebSecurityConfig(JwtAuthenticationFilter jwtAuthenticationFilter,
                             JwtCookieAuthenticationSuccessHandler successHandler) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
        this.successHandler          = successHandler;
    }

    @Bean
    @Order(2)
    public SecurityFilterChain webSecurityFilterChain(HttpSecurity http) throws Exception {
        http
                // CSRF token in a JS-readable cookie so the notifications.html
                // fetch() POST can include it as X-XSRF-TOKEN.
                // /webhooks/** is exempted because Paystack cannot send a CSRF token.
                .csrf(csrf -> csrf
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        .ignoringRequestMatchers("/webhooks/**", "/auth/logout")
                )
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/",
                                "/auth/**",
                                "/css/**",
                                "/js/**",
                                "/images/**",
                                "/favicon.ico",
                                "/error",
                                "/webhooks/**"
                        ).permitAll()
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
                        .failureUrl("/auth/login?error=true")
                        .permitAll()
                )
                .logout(logout -> logout
                        .logoutUrl("/auth/logout")
                        .logoutSuccessUrl("/auth/login?logout=true")
                        .addLogoutHandler((request, response, authentication) -> {
                            Cookie expired = new Cookie(
                                    JwtCookieAuthenticationSuccessHandler.JWT_COOKIE_NAME, "");
                            expired.setHttpOnly(true);
                            expired.setPath("/");
                            expired.setMaxAge(0);
                            response.addCookie(expired);
                        })
                        .permitAll()
                )
                .addFilterBefore(jwtAuthenticationFilter,
                        UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}