package com.alarina.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.Refill;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Per-client token-bucket store for the rate limiters.
 *
 * <p>Three independent limits, each its own bucket family keyed by a
 * tagged string so the families never collide:
 * <ul>
 *   <li>API flood limit (RateLimitInterceptor) - key "api:" + ip</li>
 *   <li>Login/registration per-IP flood limit - key "authip:" + ip</li>
 *   <li>Login per-account guessing brake - key "authacct:" + email</li>
 * </ul>
 *
 * <p>Buckets live in a Caffeine cache, NOT an unbounded map: entries
 * expire 15 minutes after last use and a hard maximum size is enforced,
 * so an attacker cannot exhaust memory by forcing endless distinct keys
 * (e.g. minting fake account keys). Evicting a bucket only resets that
 * one client's window - harmless. Single-instance only; a multi-instance
 * deployment would swap in a shared store (e.g. bucket4j-redis).
 */
@Component
public class BucketProvider {

    private final int apiRequestsPerMinute;
    private final int authPerIpPerMinute;
    private final int authPerAccountPerMinute;
    private final int sellerSearchPerHour;

    private final Cache<String, Bucket> buckets = Caffeine.newBuilder()
            .maximumSize(100_000)
            .expireAfterAccess(Duration.ofMinutes(15))
            .build();

    // Seller-search ceiling lives in its OWN cache: a per-HOUR limit needs an
    // eviction longer than the shared 15-minute one, or an idle-15-min buyer's
    // ceiling would reset early. 65 minutes means an active prober never evicts,
    // while idle eviction lands just after the hourly refill would have.
    private final Cache<String, Bucket> sellerSearchBuckets = Caffeine.newBuilder()
            .maximumSize(100_000)
            .expireAfterAccess(Duration.ofMinutes(65))
            .build();

    public BucketProvider(
            @Value("${alarina.security.rate-limit-requests-per-minute:60}")
            int apiRequestsPerMinute,
            @Value("${alarina.security.auth-rate-limit-per-ip-per-minute:15}")
            int authPerIpPerMinute,
            @Value("${alarina.security.auth-rate-limit-per-account-per-minute:5}")
            int authPerAccountPerMinute,
            @Value("${alarina.security.seller-search-per-hour:10}")
            int sellerSearchPerHour) {
        this.apiRequestsPerMinute = apiRequestsPerMinute;
        this.authPerIpPerMinute = authPerIpPerMinute;
        this.authPerAccountPerMinute = authPerAccountPerMinute;
        this.sellerSearchPerHour = sellerSearchPerHour;
    }

    /** API flood bucket for this client IP. */
    public Bucket resolveApiBucket(String clientIp) {
        return buckets.get("api:" + clientIp,
                k -> newBucket(apiRequestsPerMinute));
    }

    /** Login/registration per-IP flood bucket for this client IP. */
    public Bucket resolveAuthIpBucket(String clientIp) {
        return buckets.get("authip:" + clientIp,
                k -> newBucket(authPerIpPerMinute));
    }

    /** Login per-account guessing-brake bucket for this account key. */
    public Bucket resolveAuthAccountBucket(String accountKey) {
        return buckets.get("authacct:" + accountKey,
                k -> newBucket(authPerAccountPerMinute));
    }

    private Bucket newBucket(int perMinute) {
        Bandwidth limit = Bandwidth.classic(
                perMinute,
                Refill.intervally(perMinute, Duration.ofMinutes(1)));
        return Bucket.builder().addLimit(limit).build();
    }

    /**
     * Seller-search ceiling bucket for this buyer — 10 tokens per HOUR (the
     * total-search cap, one half of the two-part limit; the other half is the
     * DB-backed 24h wrong-attempt lockout). Keyed per authenticated buyer, in
     * the dedicated 65-minute cache. Uses an hourly refill directly — NOT the
     * per-minute newBucket helper.
     */
    public Bucket resolveSellerSearchBucket(Long userId) {
        return sellerSearchBuckets.get("sellersearch:" + userId,
                k -> {
                    Bandwidth limit = Bandwidth.classic(
                            sellerSearchPerHour,
                            Refill.intervally(sellerSearchPerHour, Duration.ofHours(1)));
                    return Bucket.builder().addLimit(limit).build();
                });
    }

    /** Test/admin helper - clears all buckets. */
    public void clearAll() {
        buckets.invalidateAll();
    }

    /** Test helper - clears only the seller-search buckets (own cache). */
    public void clearSellerSearchBuckets() {
        sellerSearchBuckets.invalidateAll();
    }
}