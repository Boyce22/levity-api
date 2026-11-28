package dev.levity.modules.sprint.domain;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.access.BoardAccess;

import java.util.List;

public final class SprintRules {
    private SprintRules() {
    }

    public static void ensurePlanning(String status) {
        if (!"PLANNING".equals(status)) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "SPRINT_NOT_PLANNING");
        }
    }

    public static void ensureActive(String status) {
        if (!"ACTIVE".equals(status)) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "SPRINT_NOT_ACTIVE");
        }
    }

    /** Completed work only. Progress of 100 is the done signal the previous API used. */
    public static double velocity(String trackingMode, List<BoardAccess.IssueScore> completed) {
        double total = 0;
        for (BoardAccess.IssueScore score : completed) {
            if ("POINTS".equals(trackingMode)) {
                total += score.storyPoints() == null ? 0 : score.storyPoints();
            } else if ("HOURS".equals(trackingMode)) {
                total += score.estimatedHours() == null ? 0 : score.estimatedHours();
            } else {
                total += 1;
            }
        }
        return total;
    }
}
