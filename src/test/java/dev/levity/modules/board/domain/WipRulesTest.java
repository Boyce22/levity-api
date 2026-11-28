package dev.levity.modules.board.domain;

import dev.levity.core.DomainException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

class WipRulesTest {
    @Test
    void nullLimitDoesNotCap() {
        WipRules.ensureRoom(null, 100, 1);
    }

    @Test
    void fullColumnRejectsTheNextCard() {
        assertThrows(DomainException.class, () -> WipRules.ensureRoom(2, 2, 1));
    }
}
