package dev.levity.core;

import java.util.Map;

public final class DomainException extends RuntimeException {
    private final ErrorCode code;
    private final Map<String, Object> details;

    public DomainException(ErrorCode code, Map<String, Object> details) {
        super(code.name());
        this.code = code;
        this.details = details == null ? Map.of() : Map.copyOf(details);
    }

    public static DomainException of(ErrorCode code) {
        return new DomainException(code, Map.of());
    }

    public static DomainException reason(ErrorCode code, String reason) {
        return new DomainException(code, Map.of("reason", reason));
    }

    public ErrorCode code() {
        return code;
    }

    public Map<String, Object> details() {
        return details;
    }
}
