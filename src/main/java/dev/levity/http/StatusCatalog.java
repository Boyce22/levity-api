package dev.levity.http;

import dev.levity.core.ErrorCode;

public final class StatusCatalog {
    private StatusCatalog() {
    }

    public static int status(ErrorCode code) {
        return switch (code) {
            case BAD_REQUEST -> 400;
            case UNAUTHORIZED -> 401;
            case FORBIDDEN -> 403;
            case NOT_FOUND -> 404;
            case CONFLICT, IDEMPOTENCY_CONFLICT -> 409;
            case UNPROCESSABLE -> 422;
            case RATE_LIMITED -> 429;
            case PAYLOAD_TOO_LARGE -> 413;
            case BUSY, OVERLOADED -> 503;
            case INTERNAL -> 500;
        };
    }
}
