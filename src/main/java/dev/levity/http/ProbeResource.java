package dev.levity.http;

import dev.levity.core.ErrorCode;
import dev.levity.platform.BootChecks;
import io.agroal.api.AgroalDataSource;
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

    @GET
    @Path("ready")
    public Response ready() {
        if (!boot.ready()) {
            return EdgeFilters.refused(503, ErrorCode.BUSY);
        }
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT 1")) {
            rows.next();
            if (dataSource instanceof AgroalDataSource agroal && !agroal.isHealthy(false)) {
                return EdgeFilters.refused(503, ErrorCode.BUSY);
            }
            redis.key().exists("levity:ready");
            return Response.ok(Map.of("status", "UP")).build();
        } catch (Exception ex) {
            return EdgeFilters.refused(503, ErrorCode.BUSY);
        }
    }
}
