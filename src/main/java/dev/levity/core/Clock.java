package dev.levity.core;

import java.time.Instant;

public interface Clock {
    Instant now();
}
