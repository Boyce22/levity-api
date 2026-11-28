package dev.levity.platform.security;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.keys.KeyCommands;
import io.quarkus.redis.datasource.string.StringCommands;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Duration;

@ApplicationScoped
public class RateLimiter {
    private static final Logger LOG = Logger.getLogger(RateLimiter.class);
    /** Same ceiling as the previous production limiter: 100 requests per 15 minutes per bucket. */
    public static final int LIMIT = 100;
    public static final Duration WINDOW = Duration.ofMinutes(15);

    private final StringCommands<String, String> strings;
    private final KeyCommands<String> keys;

    @Inject
    public RateLimiter(RedisDataSource redis) {
        this.strings = redis.string(String.class);
        this.keys = redis.key();
    }

    public Decision decide(String bucket) {
        String redisKey = "rl:" + bucket;
        try {
            long count = strings.incr(redisKey);
            if (count == 1L) {
                keys.expire(redisKey, WINDOW);
            }
            if (count > LIMIT) {
                return new Decision(false);
            }
            return new Decision(true);
        } catch (RuntimeException ex) {
            // Fail closed. Authentication does not use this path. Every Redis failure is logged.
            LOG.warn("rate limit redis unavailable", ex);
            throw DomainException.of(ErrorCode.BUSY);
        }
    }

    public record Decision(boolean allowed) {
    }
}
