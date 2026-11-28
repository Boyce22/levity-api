package dev.levity.modules.board.domain;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;

public final class WipRules {
    private WipRules() {
    }

    /** A null limit means the column does not cap cards. Zero extra is a reorder inside the same column. */
    public static void ensureRoom(Integer limit, int current, int extra) {
        if (limit == null || extra <= 0) {
            return;
        }
        if (current + extra > limit) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "WIP_LIMIT");
        }
    }
}
