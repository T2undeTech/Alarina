package com.alarina.security;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.Refill;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Per-client token-bucket store for the rate limiter.
 *
 * <p>One bucket per client identifier (IP address). Buckets start full
 * and refill linearly: {@code N} tokens over 1 minute. A request
 * consumes 1 token; when the bucket is empty, the request is rejected
 * with HTTP 429 by {@link RateLimitInterceptor}.
 *
 * <p>Storage is an in-memory ConcurrentHashMap — fine for a single
 * instance. For multi-instance deployments, swap in a distributed
 * implementation (Redis-backed bucket4j-redis) later.
 */
@Component
public class BucketProvider {

    private final int requestsPerMinute;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public BucketProvider(
            @Value("${alarina.security.rate-limit-requests-per-minute:60}")
            int requestsPerMinute) {
        this.requestsPerMinute = requestsPerMinute;
    }

    /** Returns (or creates on first call) the bucket for this client key. */
    public Bucket resolveBucket(String clientKey) {
        return buckets.computeIfAbsent(clientKey, k -> newBucket());
    }

    private Bucket newBucket() {
        Bandwidth limit = Bandwidth.classic(
                requestsPerMinute,
                Refill.intervally(requestsPerMinute, Duration.ofMinutes(1)));
        return Bucket.builder().addLimit(limit).build();
    }

    /** Test/admin helper — clears all buckets. */
    public void clearAll() {
        buckets.clear();
    }
}