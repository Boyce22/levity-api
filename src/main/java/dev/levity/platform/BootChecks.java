package dev.levity.platform;

import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

@ApplicationScoped
public class BootChecks {
    private static final Logger LOG = Logger.getLogger(BootChecks.class);
    private static final Set<String> PLACEHOLDERS = Set.of(
            "replace-with-at-least-32-characters",
            "dev-only-secret-not-for-production-use",
            "dev-only-storage-secret-not-for-prod"
    );

    private final String profile;
    private final String jwtSecret;
    private final String storageSecret;
    private final RedisDataSource redis;
    private final long shutdownTimeoutMs;
    private final AtomicBoolean ready = new AtomicBoolean(false);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    @Inject
    public BootChecks(
            @ConfigProperty(name = "levity.profile") String profile,
            @ConfigProperty(name = "levity.jwt.secret") String jwtSecret,
            @ConfigProperty(name = "levity.storage.secret") String storageSecret,
            @ConfigProperty(name = "levity.shutdown.timeout-ms") long shutdownTimeoutMs,
            RedisDataSource redis
    ) {
        this.profile = profile;
        this.jwtSecret = jwtSecret;
        this.storageSecret = storageSecret;
        this.shutdownTimeoutMs = shutdownTimeoutMs;
        this.redis = redis;
    }

    public boolean ready() {
        return ready.get() && !shuttingDown.get();
    }

    void onStart(@Observes StartupEvent event) {
        if ("prod".equals(profile)) {
            requireSecret(jwtSecret, "JWT_SECRET");
            requireSecret(storageSecret, "STORAGE_SECRET");
        }
        try {
            redis.key().exists("levity:boot");
        } catch (RuntimeException ex) {
            throw new IllegalStateException("Redis did not respond; refusing to start", ex);
        }
        ready.set(true);
        LOG.info("ready");
    }

    void onStop(@Observes ShutdownEvent event) {
        if (!shuttingDown.compareAndSet(false, true)) {
            return;
        }
        ready.set(false);
        long deadline = System.currentTimeMillis() + shutdownTimeoutMs;
        while (System.currentTimeMillis() < deadline) {
            return;
        }
    }

    private static void requireSecret(String secret, String name) {
        if (secret == null || secret.length() < 32 || PLACEHOLDERS.contains(secret.toLowerCase(Locale.ROOT))) {
            throw new IllegalStateException(name + " is missing or a placeholder");
        }
    }
}
