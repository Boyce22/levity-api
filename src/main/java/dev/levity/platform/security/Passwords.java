package dev.levity.platform.security;

import at.favre.lib.crypto.bcrypt.BCrypt;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;

@ApplicationScoped
public class Passwords {
    /** Matches the previous API (bcrypt cost 12). Cost is CPU, so it does not run on the event loop. */
    private static final int COST = 12;
    /** One hash at a time per core. The queue is small so a burst becomes BUSY instead of a thread pile. */
    private static final int QUEUE_CEILING = 32;

    private final ExecutorService executor;

    @Inject
    public Passwords() {
        int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
        this.executor = new ThreadPoolExecutor(
                cores,
                cores,
                0L,
                TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(QUEUE_CEILING),
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    public String hash(String plain) {
        return call(() -> BCrypt.withDefaults().hashToString(COST, plain.toCharArray()));
    }

    public boolean matches(String plain, String hashed) {
        return call(() -> BCrypt.verifyer().verify(plain.toCharArray(), hashed).verified);
    }

    public int queueSize() {
        if (executor instanceof ThreadPoolExecutor pool) {
            return pool.getQueue().size();
        }
        return 0;
    }

    private <T> T call(Callable<T> work) {
        Future<T> future;
        try {
            future = executor.submit(work);
        } catch (RejectedExecutionException ex) {
            throw DomainException.of(ErrorCode.BUSY);
        }
        try {
            return future.get(5, TimeUnit.SECONDS);
        } catch (TimeoutException ex) {
            future.cancel(true);
            throw DomainException.of(ErrorCode.BUSY);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw DomainException.of(ErrorCode.BUSY);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException(ex.getCause());
        }
    }
}
