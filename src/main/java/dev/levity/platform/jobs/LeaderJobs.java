package dev.levity.platform.jobs;

import dev.levity.core.Isolation;
import dev.levity.core.UnitOfWork;
import dev.levity.platform.idempotency.IdempotencyStore;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@ApplicationScoped
public class LeaderJobs {
    private static final Logger LOG = Logger.getLogger(LeaderJobs.class);
    /** Dedicated advisory lock key. The session lock dies with this connection, which is outside the pool. */
    private static final long LOCK_KEY = 0x4C4556_495459L;
    /** How often a free replica tries to take the seat. */
    private static final long ELECTION_MS = 5_000L;
    private static final long PURGE_INTERVAL_MS = 60_000L;
    private static final String JOB_NAME = "idempotency-purge";

    private final String jdbcUrl;
    private final String username;
    private final String password;
    private final UnitOfWork unitOfWork;
    private final IdempotencyStore receipts;
    private final AtomicBoolean leader = new AtomicBoolean(false);
    private final AtomicBoolean purgeRunning = new AtomicBoolean(false);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);
    private final AtomicInteger exitCode = new AtomicInteger(0);
    private volatile Connection seat;
    private volatile Thread loop;
    private volatile long lastPurge;

    @Inject
    public LeaderJobs(
            @ConfigProperty(name = "quarkus.datasource.jdbc.url") String jdbcUrl,
            @ConfigProperty(name = "quarkus.datasource.username") String username,
            @ConfigProperty(name = "quarkus.datasource.password") String password,
            UnitOfWork unitOfWork,
            IdempotencyStore receipts,
            MeterRegistry meters
    ) {
        this.jdbcUrl = jdbcUrl;
        this.username = username;
        this.password = password;
        this.unitOfWork = unitOfWork;
        this.receipts = receipts;
        meters.gauge("levity.leader", leader, flag -> flag.get() ? 1.0 : 0.0);
    }

    void onStart(@Observes StartupEvent event) {
        loop = Thread.ofPlatform().name("levity-leader").start(this::loop);
    }

    void onStop(@Observes ShutdownEvent event) {
        shuttingDown.set(true);
        leader.set(false);
        Thread current = loop;
        if (current != null) {
            current.interrupt();
            try {
                current.join(5_000L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        closeSeat();
    }

    public boolean leader() {
        return leader.get();
    }

    private void loop() {
        while (!shuttingDown.get()) {
            try {
                if (!ensureSeat()) {
                    leader.set(false);
                    sleep(ELECTION_MS);
                    continue;
                }
                if (System.currentTimeMillis() - lastPurge >= PURGE_INTERVAL_MS) {
                    tickPurge();
                }
                sleep(ELECTION_MS);
            } catch (RuntimeException ex) {
                LOG.warn("leader loop", ex);
                leader.set(false);
                closeSeat();
                sleep(ELECTION_MS);
            }
        }
    }

    private boolean ensureSeat() {
        try {
            if (seat != null && seat.isValid(2)) {
                return leader.get();
            }
        } catch (SQLException ex) {
            closeSeat();
        }
        closeSeat();
        try {
            Connection opened = DriverManager.getConnection(jdbcUrl, username, password);
            opened.setAutoCommit(true);
            try (PreparedStatement statement = opened.prepareStatement("SELECT pg_try_advisory_lock(?)")) {
                statement.setLong(1, LOCK_KEY);
                try (ResultSet rows = statement.executeQuery()) {
                    rows.next();
                    boolean acquired = rows.getBoolean(1);
                    if (!acquired) {
                        opened.close();
                        leader.set(false);
                        return false;
                    }
                }
            }
            seat = opened;
            leader.set(true);
            LOG.info("leader acquired");
            return true;
        } catch (SQLException ex) {
            leader.set(false);
            LOG.warn("leader election failed", ex);
            return false;
        }
    }

    private void tickPurge() {
        lastPurge = System.currentTimeMillis();
        if (!purgeRunning.compareAndSet(false, true)) {
            LOG.debugf("job skipped name=%s", JOB_NAME);
            return;
        }
        long started = System.currentTimeMillis();
        try {
            unitOfWork.run(tx -> {
                receipts.purge(tx, Instant.now(), null, null, null);
                return null;
            }, Isolation.READ_COMMITTED);
        } catch (RuntimeException ex) {
            LOG.warnf(ex, "job error name=%s", JOB_NAME);
            exitCode.set(1);
        } finally {
            purgeRunning.set(false);
            LOG.debugf("job durationMs=%d name=%s", System.currentTimeMillis() - started, JOB_NAME);
        }
    }

    private void closeSeat() {
        Connection current = seat;
        seat = null;
        leader.set(false);
        if (current != null) {
            try {
                current.close();
            } catch (SQLException ex) {
                LOG.debug("seat close", ex);
            }
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
