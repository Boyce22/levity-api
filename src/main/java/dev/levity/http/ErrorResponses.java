package dev.levity.http;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import jakarta.inject.Inject;
import jakarta.validation.ConstraintViolationException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import org.jboss.logging.Logger;

@Provider
public final class ErrorResponses implements ExceptionMapper<Throwable> {
    private static final Logger LOG = Logger.getLogger(ErrorResponses.class);

    private final JsonMapper mapper;

    @Inject
    public ErrorResponses(JsonMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Response toResponse(Throwable failure) {
        if (failure instanceof DomainException domain) {
            return json(StatusCatalog.status(domain.code()), domain.code(), domain.details());
        }
        if (failure instanceof ConstraintViolationException) {
            return json(400, ErrorCode.BAD_REQUEST, java.util.Map.of());
        }
        if (failure instanceof WebApplicationException web) {
            int status = web.getResponse().getStatus();
            ErrorCode code = switch (status) {
                case 400 -> ErrorCode.BAD_REQUEST;
                case 401 -> ErrorCode.UNAUTHORIZED;
                case 403 -> ErrorCode.FORBIDDEN;
                case 404 -> ErrorCode.NOT_FOUND;
                case 413 -> ErrorCode.PAYLOAD_TOO_LARGE;
                case 429 -> ErrorCode.RATE_LIMITED;
                default -> ErrorCode.INTERNAL;
            };
            if (status >= 500) {
                LOG.error("http failure", failure);
            }
            return json(status, code, java.util.Map.of());
        }
        LOG.error("unhandled", failure);
        return json(500, ErrorCode.INTERNAL, java.util.Map.of());
    }

    private Response json(int status, ErrorCode code, java.util.Map<String, Object> details) {
        ObjectNode body = mapper.createObjectNode();
        body.put("code", code.name());
        details.forEach((key, detail) -> body.put(key, String.valueOf(detail)));
        return Response.status(status).type(MediaType.APPLICATION_JSON).entity(body).build();
    }
}
