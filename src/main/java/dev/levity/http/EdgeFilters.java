package dev.levity.http;

import dev.levity.core.Actor;
import dev.levity.core.ErrorCode;
import dev.levity.platform.security.AccessTokens;
import dev.levity.platform.security.RateLimiter;
import io.agroal.api.AgroalDataSource;
import io.quarkus.vertx.http.runtime.CurrentVertxRequest;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;
import org.jboss.logging.MDC;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Edge filters. Health and readiness stay outside admission and rate limit.
 * Rate limit fails closed when Redis errors: every failure is logged and the request is refused with BUSY.
 */
public final class EdgeFilters {
    private EdgeFilters() {
    }

    /** Fraction of -Xmx. Above this the process is already in GC risk, so new work is refused. */
    static final double HEAP_FRACTION = 0.85;
    static final int RETRY_AFTER_SECONDS = 2;
    /** JSON writes stay small. Multipart uploads use the 10 MiB container limit instead. */
    static final int JSON_BODY_LIMIT = 64 * 1024;
    private static final long LOG_WINDOW_MS = 10_000L;

    @Provider
    @Priority(Priorities.AUTHENTICATION - 20)
    @ApplicationScoped
    public static final class AdmissionFilter implements ContainerRequestFilter {
        private static final Logger LOG = Logger.getLogger(AdmissionFilter.class);
        private final AgroalDataSource pool;
        /**
         * Past this many pool waiters, a new request is refused (503 OVERLOADED) instead of joining a queue the client
         * will abandon. Needs quarkus.datasource.metrics.enabled, or awaitingCount always reads 0.
         * The old hard-coded 8 refused 60% of a 64-client burst that the pool drains in tens of milliseconds.
         */
        private final int poolWaitCeiling;
        private final AtomicInteger overloaded = new AtomicInteger();
        private volatile long windowStarted = System.currentTimeMillis();

        @Inject
        public AdmissionFilter(DataSource dataSource,
                               @ConfigProperty(name = "levity.admission.pool-wait-ceiling", defaultValue = "64") int poolWaitCeiling) {
            this.pool = (AgroalDataSource) dataSource;
            this.poolWaitCeiling = poolWaitCeiling;
        }

        @Override
        public void filter(ContainerRequestContext request) {
            if (isProbe(request)) {
                return;
            }
            String reason = null;
            long waiting = pool.getMetrics().awaitingCount();
            if (waiting > poolWaitCeiling) {
                reason = "pool";
            }
            Runtime runtime = Runtime.getRuntime();
            long used = runtime.totalMemory() - runtime.freeMemory();
            if (used > (long) (runtime.maxMemory() * HEAP_FRACTION)) {
                reason = "heap";
            }
            if (reason == null) {
                return;
            }
            note(reason);
            request.abortWith(refused(503, ErrorCode.OVERLOADED));
        }

        private void note(String reason) {
            int count = overloaded.incrementAndGet();
            long now = System.currentTimeMillis();
            if (now - windowStarted < LOG_WINDOW_MS) {
                return;
            }
            LOG.warnf("overloaded reason=%s refusals=%d", reason, count);
            overloaded.set(0);
            windowStarted = now;
        }
    }

    @Provider
    @Priority(Priorities.AUTHENTICATION - 10)
    @ApplicationScoped
    public static final class BodyLimitFilter implements ContainerRequestFilter {
        @Override
        public void filter(ContainerRequestContext request) {
            if (isProbe(request)) {
                return;
            }
            String type = request.getHeaderString(HttpHeaders.CONTENT_TYPE);
            if (type != null && type.startsWith(MediaType.APPLICATION_JSON)) {
                int length = request.getLength();
                if (length > JSON_BODY_LIMIT) {
                    request.abortWith(refused(413, ErrorCode.PAYLOAD_TOO_LARGE));
                }
            }
        }
    }

    @Provider
    @Priority(Priorities.AUTHENTICATION)
    @ApplicationScoped
    public static final class AuthFilter implements ContainerRequestFilter {
        private final AccessTokens tokens;
        private final CurrentActor current;

        @Inject
        public AuthFilter(AccessTokens tokens, CurrentActor current) {
            this.tokens = tokens;
            this.current = current;
        }

        @Override
        public void filter(ContainerRequestContext request) {
            if (isPublic(request)) {
                return;
            }
            String header = request.getHeaderString(HttpHeaders.AUTHORIZATION);
            if (header == null || !header.startsWith("Bearer ")) {
                request.abortWith(refused(401, ErrorCode.UNAUTHORIZED));
                return;
            }
            try {
                Actor actor = tokens.verify(header.substring("Bearer ".length()).trim());
                current.set(actor);
            } catch (RuntimeException ex) {
                request.abortWith(refused(401, ErrorCode.UNAUTHORIZED));
            }
        }
    }

    @Provider
    @Priority(Priorities.AUTHORIZATION)
    @ApplicationScoped
    public static final class OriginFilter implements ContainerRequestFilter {
        private final String origin;

        @Inject
        public OriginFilter(@ConfigProperty(name = "quarkus.http.cors.origins") String origin) {
            this.origin = origin;
        }

        @Override
        public void filter(ContainerRequestContext request) {
            String method = request.getMethod();
            if ("GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method)) {
                return;
            }
            String sent = request.getHeaderString("Origin");
            if (sent == null || sent.isBlank()) {
                return;
            }
            if (!origin.equals(sent)) {
                request.abortWith(refused(403, ErrorCode.FORBIDDEN));
            }
        }
    }

    @Provider
    @Priority(Priorities.AUTHORIZATION + 10)
    @ApplicationScoped
    public static final class RateLimitFilter implements ContainerRequestFilter {
        private static final Logger LOG = Logger.getLogger(RateLimitFilter.class);
        private final RateLimiter limiter;
        private final CurrentActor current;
        private final CurrentVertxRequest vertxRequest;

        @Inject
        public RateLimitFilter(RateLimiter limiter, CurrentActor current, CurrentVertxRequest vertxRequest) {
            this.limiter = limiter;
            this.current = current;
            this.vertxRequest = vertxRequest;
        }

        @Override
        public void filter(ContainerRequestContext request) {
            if (isProbe(request)) {
                return;
            }
            String bucket;
            if (current.optional() == null) {
                bucket = "ip:" + hashIp(clientAddress());
            } else {
                bucket = "user:" + current.optional().id();
            }
            RateLimiter.Decision decision = limiter.decide(bucket);
            if (!decision.allowed()) {
                LOG.warn("rate_limited");
                request.abortWith(refused(429, ErrorCode.RATE_LIMITED));
            }
        }

        /**
         * The socket peer. X-Forwarded-For is never read here: a client can write any value in it.
         * Behind a proxy, enable quarkus.http.proxy.proxy-address-forwarding with trusted-proxies set,
         * and Quarkus replaces the remote address only for requests that came through a trusted proxy.
         */
        private String clientAddress() {
            var routing = vertxRequest.getCurrent();
            if (routing == null || routing.request().remoteAddress() == null) {
                return "unknown";
            }
            return routing.request().remoteAddress().hostAddress();
        }
    }

    @Provider
    @ApplicationScoped
    public static final class AccessLog implements ContainerResponseFilter {
        private static final Logger LOG = Logger.getLogger(AccessLog.class);

        @Context
        jakarta.ws.rs.container.ResourceInfo resourceInfo;

        @Override
        public void filter(ContainerRequestContext request, ContainerResponseContext response) {
            Object started = request.getProperty("startedAt");
            long duration = started instanceof Long millis ? System.currentTimeMillis() - millis : 0L;
            String route = template();
            int status = response.getStatus();
            MDC.put("requestId", String.valueOf(request.getProperty("requestId")));
            MDC.put("route", route);
            MDC.put("status", Integer.toString(status));
            MDC.put("durationMs", Long.toString(duration));
            MDC.put("module", moduleOf(route));
            if (!isProbe(request)) {
                LOG.infof("request");
            }
            response.getHeaders().putSingle("X-Content-Type-Options", "nosniff");
            response.getHeaders().putSingle("X-Frame-Options", "DENY");
            response.getHeaders().putSingle("Content-Security-Policy", "default-src 'none'");
            String profile = System.getenv().getOrDefault("QUARKUS_PROFILE", "dev");
            if ("prod".equals(profile)) {
                response.getHeaders().putSingle("Strict-Transport-Security", "max-age=31536000");
            }
            MDC.clear();
        }

        private String template() {
            if (resourceInfo == null || resourceInfo.getResourceClass() == null) {
                return "unmatched";
            }
            String root = pathOf(resourceInfo.getResourceClass().getAnnotation(jakarta.ws.rs.Path.class));
            String leaf = resourceInfo.getResourceMethod() == null
                    ? ""
                    : pathOf(resourceInfo.getResourceMethod().getAnnotation(jakarta.ws.rs.Path.class));
            return root + leaf;
        }

        private static String pathOf(jakarta.ws.rs.Path path) {
            return path == null ? "" : path.value();
        }
    }

    @Provider
    @Priority(Priorities.AUTHENTICATION - 30)
    @ApplicationScoped
    public static final class RequestStamp implements ContainerRequestFilter {
        @Override
        public void filter(ContainerRequestContext request) {
            String requestId = request.getHeaderString("X-Request-Id");
            if (requestId == null || requestId.length() > 64) {
                requestId = UUID.randomUUID().toString();
            }
            request.setProperty("requestId", requestId);
            request.setProperty("startedAt", System.currentTimeMillis());
        }
    }

    /** Quarkus REST returns the path with a leading slash ("/health"); the rules below compare without it. */
    private static String relativePath(ContainerRequestContext request) {
        String path = request.getUriInfo().getPath();
        return path.startsWith("/") ? path.substring(1) : path;
    }

    static boolean isProbe(ContainerRequestContext request) {
        String path = relativePath(request);
        // Only the two product probes. /q/* (metrics, health, openapi) is served on the management port, not here.
        return path.equals("health") || path.equals("ready");
    }

    static boolean isPublic(ContainerRequestContext request) {
        if (isProbe(request)) {
            return true;
        }
        String path = relativePath(request);
        return path.isEmpty()
                || path.equals("api/auth/login")
                || path.equals("api/auth/register")
                || path.startsWith("files/content");
    }

    private static String moduleOf(String route) {
        if (route.contains("auth") || route.contains("users")) {
            return "identity";
        }
        if (route.contains("workspace")) {
            return "workspace";
        }
        if (route.contains("sprint")) {
            return "sprint";
        }
        if (route.contains("notification")) {
            return "notification";
        }
        if (route.contains("diagram")) {
            return "diagram";
        }
        if (route.contains("file")) {
            return "file";
        }
        if (route.contains("comment")) {
            return "board";
        }
        if (route.contains("board")) {
            return "board";
        }
        return "http";
    }

    private static String hashIp(String address) {
        String source = address == null ? "unknown" : address;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest, 0, 8);
        } catch (Exception ex) {
            return "unknown";
        }
    }

    static Response refused(int status, ErrorCode code) {
        Response.ResponseBuilder builder = Response.status(status)
                .type(MediaType.APPLICATION_JSON)
                .entity("{\"code\":\"" + code.name() + "\"}");
        if (status == 429 || status == 503) {
            builder.header("Retry-After", Integer.toString(RETRY_AFTER_SECONDS));
        }
        return builder.build();
    }

    static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    public static void unusedIo(IOException ex) {
        throw new IllegalStateException(ex);
    }
}
