package com.alarina.security;

import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Token-bucket rate limiter applied to /api/** paths.
 *
 * <p>Limits each client (identified by IP) to N requests per minute.
 * On exhaustion, returns HTTP 429 with a {@code X-Rate-Limit-Retry-
 * After-Seconds} header so well-behaved clients can back off.
 */
@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(RateLimitInterceptor.class);

    private final BucketProvider bucketProvider;

    public RateLimitInterceptor(BucketProvider bucketProvider) {
        this.bucketProvider = bucketProvider;
    }

    @Override
    public boolean preHandle(HttpServletRequest request,
                             HttpServletResponse response,
                             Object handler) throws Exception {
        String clientIp = extractClientIp(request);
        Bucket bucket = bucketProvider.resolveApiBucket(clientIp);
        ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);

        if (probe.isConsumed()) {
            response.setHeader("X-Rate-Limit-Remaining",
                    String.valueOf(probe.getRemainingTokens()));
            return true;
        }

        long retryAfterSeconds = Math.max(1,
                TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()));
        log.warn("Rate limit exceeded for clientIp={}, path={}, retryAfter={}s",
                clientIp, request.getRequestURI(), retryAfterSeconds);
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("X-Rate-Limit-Retry-After-Seconds",
                String.valueOf(retryAfterSeconds));
        response.getWriter().write(
                "{\"status\":429,"
                        + "\"error\":\"TooManyRequests\","
                        + "\"message\":\"Rate limit exceeded. Retry after "
                        + retryAfterSeconds + " seconds.\"}");
        return false;
    }

    private String extractClientIp(HttpServletRequest request) {
        // Deliberately IGNORES X-Forwarded-For: that header is plain text
        // the sender writes, so trusting it lets an attacker mint a fresh
        // bucket per request (a full bypass, plus unbounded map growth).
        // Use the connection's real address. Behind the production proxy,
        // the Phase 9 remote-ip configuration makes this the true client
        // address - the same gate the audit log's IP column relies on.
        return request.getRemoteAddr();
    }
}