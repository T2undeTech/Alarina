package com.alarina.config;

import com.alarina.security.JwtAuthenticationEntryPoint;
import com.alarina.security.JwtAuthenticationFilter;
import com.alarina.security.ModerationEnforcementFilter;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    private final JwtAuthenticationEntryPoint jwtAuthEntryPoint;

    public SecurityConfig(JwtAuthenticationEntryPoint jwtAuthEntryPoint) {
        this.jwtAuthEntryPoint = jwtAuthEntryPoint;
    }



    @Bean
    @Order(1)
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .securityMatcher("/api/**", "/actuator/**")
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/api/health",
                                "/api/info",
                                "/actuator/health",
                                "/actuator/info"
                        ).permitAll()
                        .anyRequest().denyAll()
                )
                .exceptionHandling(ex -> ex.authenticationEntryPoint(jwtAuthEntryPoint));

        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        // Strength 12 is roughly 250ms per hash on modern hardware.
        // Slow enough to deter offline brute-force attacks, fast enough
        // not to noticeably delay user logins.
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    public AuthenticationManager authenticationManager(
            AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }

    /**
     * Disable Spring Boot's automatic servlet-filter registration of
     * JwtAuthenticationFilter. The filter is added explicitly to the web
     * chain via .addFilterBefore() in WebSecurityConfig; without this bean,
     * Spring Boot would ALSO auto-register the @Component filter as a generic
     * servlet filter on "/*", firing it twice per request. OncePerRequestFilter
     * would short-circuit the duplicate, but registering it once via the
     * security chain only is cleaner.
     */
    @Bean
    public FilterRegistrationBean<JwtAuthenticationFilter> jwtFilterRegistration(
            JwtAuthenticationFilter filter) {
        FilterRegistrationBean<JwtAuthenticationFilter> registration =
                new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    /**
     * Same treatment for ModerationEnforcementFilter - a pre-existing gap
     * found during the rate-limit branch. The filter is a @Component that
     * is added explicitly to the web chain via .addFilterAfter() in
     * WebSecurityConfig, so without this bean Spring Boot ALSO
     * auto-registers it as a generic servlet filter on "/*", running a
     * second copy outside the security chain on every request.
     */
    @Bean
    public FilterRegistrationBean<ModerationEnforcementFilter> moderationFilterRegistration(
            ModerationEnforcementFilter filter) {
        FilterRegistrationBean<ModerationEnforcementFilter> registration =
                new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
}