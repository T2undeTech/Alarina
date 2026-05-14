package com.alarina.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Development-only Spring Security configuration.
 *
 * <p>Disables authentication entirely so endpoints can be exercised with
 * curl, Postman, or a browser without HTTP Basic auth. This is essential
 * during development because no login UI exists yet (that arrives in Phase 5),
 * and we need to be able to test controller logic with raw HTTP calls.
 *
 * <p>SAFETY: This class is annotated {@code @Profile("!prod")}, meaning it
 * is only active when the {@code prod} Spring profile is NOT set. In Phase 9
 * production deployment, the {@code prod} profile will be activated and this
 * configuration will be silently excluded. A separate {@code SecurityConfig}
 * (Phase 4 Section 2) provides the real JWT-based protection.
 *
 * <p>What it does specifically:
 * <ul>
 *   <li>Permits every HTTP request without authentication.</li>
 *   <li>Disables CSRF protection (CSRF is for stateful sessions; we use JWT in prod).</li>
 *   <li>Disables HTTP Basic and form login (no auth challenge for any endpoint).</li>
 *   <li>Sets session policy to STATELESS (no JSESSIONID cookies).</li>
 * </ul>
 */
@Configuration
@Profile("!prod")
public class DevSecurityConfig {

    @Bean
    public SecurityFilterChain devSecurityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
        return http.build();
    }
}