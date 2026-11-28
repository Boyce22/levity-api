package dev.levity.http;

import dev.levity.core.ErrorCode;
import dev.levity.platform.BootChecks;
import io.quarkus.redis.datasource.RedisDataSource;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Response;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Map;

@Path("/")
public class ProbeResource {
    private final BootChecks boot;
    private final DataSource dataSource;
    private final RedisDataSource redis;
    static final long READY_CACHE_MS = 1000;
    private volatile long checkedAt;
    private volatile boolean lastReady;
    private final java.util.concurrent.locks.ReentrantLock checking = new java.util.concurrent.locks.ReentrantLock();

    @Inject
    public ProbeResource(BootChecks boot, DataSource dataSource, RedisDataSource redis) {
        this.boot = boot;
        this.dataSource = dataSource;
        this.redis = redis;
    }

    @GET
    public Map<String, Object> root() {
        return Map.of(
                "name", "levity-api",
                "version", "1.0.0",
                "endpoints", "/api"
        );
    }

    /** Liveness: the process answers. It does not touch Postgres or Redis. */
    @GET
    @Path("health")
    public Map<String, String> health() {
        return Map.of("status", "UP");
    }

    /**
     * Public and outside the rate limit, so it must be cheap: one pooled connection (never two at once), and the
     * verdict is reused for READY_CACHE_MS. A flood of probes costs at most one database check per second.
     */
    @GET
    @Path("ready")
    public Response ready() {
        if (!boot.ready()) {
            return EdgeFilters.refused(503, ErrorCode.BUSY);
        }
        long now = System.currentTimeMillis();
        if (now - checkedAt < READY_CACHE_MS) {
            return verdict(lastReady);
        }
        // tryLock, not synchronized: no carrier pinning around JDBC, and concurrent probes answer with the last verdict.
        if (checking.tryLock()) {
            try {
                if (now - checkedAt >= READY_CACHE_MS) {
                    lastReady = check();
                    checkedAt = System.currentTimeMillis();
                }
            } finally {
                checking.unlock();
            }
        }
        return verdict(lastReady);
    }

    private boolean check() {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT 1")) {
            rows.next();
            redis.key().exists("levity:ready");
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private static Response verdict(boolean ready) {
        return ready ? Response.ok(Map.of("status", "UP")).build() : EdgeFilters.refused(503, ErrorCode.BUSY);
    }
}
