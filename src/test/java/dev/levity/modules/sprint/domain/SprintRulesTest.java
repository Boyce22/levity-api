package dev.levity.modules.sprint.domain;

import dev.levity.core.access.BoardAccess;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SprintRulesTest {
    @Test
    void pointsModeSumsOnlyCompletedCards() {
        BoardAccess.IssueScore done = new BoardAccess.IssueScore(UUID.randomUUID(), 100, 5, 2.0);
        BoardAccess.IssueScore also = new BoardAccess.IssueScore(UUID.randomUUID(), 100, null, null);
        assertEquals(5.0, SprintRules.velocity("POINTS", List.of(done, also)));
    }

    @Test
    void countModeCountsCards() {
        BoardAccess.IssueScore done = new BoardAccess.IssueScore(UUID.randomUUID(), 100, 8, 3.0);
        assertEquals(1.0, SprintRules.velocity("COUNT", List.of(done)));
    }
}
