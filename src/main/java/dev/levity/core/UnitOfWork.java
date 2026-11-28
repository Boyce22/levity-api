package dev.levity.core;

import java.util.function.Function;

public interface UnitOfWork {
    <T> T run(Function<Tx, T> work, Isolation isolation);
}
