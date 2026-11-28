package dev.levity.platform.security;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import io.quarkus.redis.datasource.RedisDataSource;
import io.vertx.redis.client.Response;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.time.Duration;

/**
 * Fixed-window counters in Redis. Each check is one round trip: INCR and the first EXPIRE run in one script,
 * so a crash between them can no longer leave a key without TTL (a bucket that never reopens).
 * Fails closed: a Redis error is logged and the request is refused with BUSY.
 */
@ApplicationScoped
public class RateLimiter {
    private static final Logger LOG = Logger.getLogger(RateLimiter.class);
    private static final String INCR_WITH_TTL = """
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end
            return count
            """;

    private final RedisDataSource redis;
    private final int limit;
    private final Duration window;
    private final int loginFailures;
    private final Duration loginWindow;

    @Inject
    public RateLimiter(
            RedisDataSource redis,
            @ConfigProperty(name = "levity.rate-limit.requests", defaultValue = "100") int limit,
            @ConfigProperty(name = "levity.rate-limit.window", defaultValue = "PT15M") Duration window,
            @ConfigProperty(name = "levity.rate-limit.login-failures", defaultValue = "10") int loginFailures,
            @ConfigProperty(name = "levity.rate-limit.login-window", defaultValue = "PT15M") Duration loginWindow
    ) {
        this.redis = redis;
        this.limit = limit;
        this.window = window;
        this.loginFailures = loginFailures;
        this.loginWindow = loginWindow;
    }

    /** Counts this request against the bucket; refused once the window holds more than the configured limit. */
    public Decision decide(String bucket) {
        long count = increment("rl:" + bucket, window);
        return new Decision(count <= limit);
    }

    /**
     * Per-username brake on password guessing. It runs before bcrypt, so a blocked name costs no hashing.
     * Only failures count, so a user who types the right password is not slowed by someone else's attempts
     * until those attempts reach the ceiling.
     */
    public boolean loginBlocked(String username) {
        try {
            String value = redis.value(String.class).get(loginKey(username));
            return value != null && Long.parseLong(value) >= loginFailures;
        } catch (RuntimeException ex) {
            LOG.warn("rate limit redis unavailable", ex);
            throw DomainException.of(ErrorCode.BUSY);
        }
    }

    public void loginFailed(String username) {
        increment(loginKey(username), loginWindow);
    }

    private long increment(String key, Duration ttl) {
        try {
            Response response = redis.execute("EVAL", INCR_WITH_TTL, "1", key, Long.toString(ttl.toSeconds()));
            return response.toLong();
        } catch (RuntimeException ex) {
            LOG.warn("rate limit redis unavailable", ex);
            throw DomainException.of(ErrorCode.BUSY);
        }
    }

    private static String loginKey(String username) {
        return "rl:login:" + username.toLowerCase(java.util.Locale.ROOT);
    }

    public record Decision(boolean allowed) {
    }
}
