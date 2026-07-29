package com.alarina.security;

import com.alarina.service.CustomUserDetailsService;
import com.alarina.service.JwtService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Arrays;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String JWT_COOKIE = "alarina_jwt";

    private final JwtService jwtService;
    private final CustomUserDetailsService userDetailsService;

    public JwtAuthenticationFilter(JwtService jwtService,
                                   CustomUserDetailsService userDetailsService) {
        this.jwtService = jwtService;
        this.userDetailsService = userDetailsService;
    }

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain) throws ServletException, IOException {

        // Authentication is carried in the alarina_jwt HttpOnly cookie set by
        // the web chain on login. There is no header-based path: the REST API
        // that once accepted Bearer tokens was retired, so this filter serves
        // the cookie-authenticated web chain only.
        String token = extractJwtFromCookie(request);

        // No JWT in either location → not our concern, continue the filter chain.
        // SecurityConfig / WebSecurityConfig will handle the unauthenticated request.
        if (token == null) {
            filterChain.doFilter(request, response);
            return;
        }

        final String email;
        try {
            email = jwtService.extractUsername(token);
        } catch (Exception e) {
            // Malformed / expired / tampered token → silently continue.
            filterChain.doFilter(request, response);
            return;
        }

        // Only proceed if (a) token had a subject and (b) request isn't already authenticated.
        if (email != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            UserDetails userDetails = userDetailsService.loadUserByUsername(email);

            if (jwtService.isTokenValid(token, userDetails)
                    && tokenVersionMatches(token, userDetails)) {
                UsernamePasswordAuthenticationToken authToken =
                        new UsernamePasswordAuthenticationToken(
                                userDetails,
                                null,                       // credentials wiped post-auth
                                userDetails.getAuthorities()
                        );
                authToken.setDetails(
                        new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(authToken);
            }
        }

        filterChain.doFilter(request, response);
    }

    /**
     * True if the token's version claim matches the user's current
     * tokenVersion. Both sides normalize null to 0, so a legacy token
     * (no claim) matches a user who has never bumped, and any password
     * change (which increments the user's version) instantly invalidates
     * every previously issued token, including legacy ones.
     *
     * <p>The principal is always a UserPrincipal: CustomUserDetailsService
     * is the only source of UserDetails in this application, and it always
     * returns UserPrincipal. A non-UserPrincipal is therefore unreachable;
     * we fail closed (no match) rather than invent handling for it.
     */
    private boolean tokenVersionMatches(String token, UserDetails userDetails) {
        if (!(userDetails instanceof UserPrincipal up)) {
            return false;
        }
        Integer tokenVersion = jwtService.extractTokenVersion(token);
        Integer userVersion = up.getUser().getTokenVersion();
        int t = tokenVersion == null ? 0 : tokenVersion;
        int u = userVersion == null ? 0 : userVersion;
        return t == u;
    }

    /**
     * Reads the JWT from the 'alarina_jwt' HttpOnly cookie set by the
     * web chain's JwtCookieAuthenticationSuccessHandler. Returns null
     * if no such cookie is present.
     */
    private String extractJwtFromCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        return Arrays.stream(cookies)
                .filter(c -> JWT_COOKIE.equals(c.getName()))
                .map(Cookie::getValue)
                .findFirst()
                .orElse(null);
    }
}