package dev.levity.core;

import dev.levity.http.StatusCatalog;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class ErrorCatalogTest {
    @Test
    void everyCodeHasOneStatus() {
        for (ErrorCode code : ErrorCode.values()) {
            int status = StatusCatalog.status(code);
            assertTrue(status >= 400 && status <= 599, code.name());
        }
    }
}
