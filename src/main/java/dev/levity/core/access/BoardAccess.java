package dev.levity.core.access;

import dev.levity.core.Tx;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface BoardAccess {
    void assertMember(Tx tx, UUID userId, UUID boardId);

    void assertWriter(Tx tx, UUID userId, UUID boardId);

    UUID workspaceIdOf(Tx tx, UUID boardId);

    void grant(Tx tx, UUID boardId, UUID userId, String boardRole);

    /** Ends every board membership the user holds in that workspace. */
    void revokeInWorkspace(Tx tx, UUID workspaceId, UUID userId, java.time.Instant now);

    BoardSeed seed(Tx tx, UUID workspaceId, String name, UUID userId, double position);

    List<HomeBoard> listForMember(Tx tx, UUID workspaceId, UUID userId);

    boolean issueOnBoard(Tx tx, UUID issueId, UUID boardId);

    List<IssueScore> scores(Tx tx, List<UUID> issueIds);

    Set<UUID> activeMemberIds(Tx tx, UUID boardId, List<UUID> userIds);

    Optional<IssueRef> findIssue(Tx tx, UUID issueId);

    record BoardSeed(UUID id, double position) {
    }

    record HomeBoard(UUID id, UUID workspaceId, String name, double position, String role) {
    }

    record IssueScore(UUID issueId, Integer progress, Integer storyPoints, Double estimatedHours) {
    }

    record IssueRef(UUID id, UUID columnId, UUID boardId) {
    }
}
