package dev.levity.modules.board;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Tx;
import dev.levity.core.access.BoardAccess;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@ApplicationScoped
public final class BoardAccessBean implements BoardAccess {
    private final BoardRepository boards;
    private final IssueRepository issues;

    @Inject
    public BoardAccessBean(BoardRepository boards, IssueRepository issues) {
        this.boards = boards;
        this.issues = issues;
    }

    @Override
    public void assertMember(Tx tx, UUID userId, UUID boardId) {
        boards.requireMember(tx, userId, boardId);
    }

    @Override
    public void assertWriter(Tx tx, UUID userId, UUID boardId) {
        boards.requireWriter(tx, userId, boardId);
    }

    @Override
    public UUID workspaceIdOf(Tx tx, UUID boardId) {
        return boards.workspaceOf(tx, boardId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
    }

    @Override
    public void grant(Tx tx, UUID boardId, UUID userId, String boardRole) {
        boards.workspaceOf(tx, boardId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
        boards.addMember(tx, boardId, userId, boardRole);
    }

    @Override
    public void revokeInWorkspace(Tx tx, UUID workspaceId, UUID userId, java.time.Instant now) {
        boards.revokeInWorkspace(tx, workspaceId, userId, now);
    }

    @Override
    public BoardSeed seed(Tx tx, UUID workspaceId, String name, UUID userId, double position) {
        UUID boardId = UUID.randomUUID();
        boards.insertBoard(tx, boardId, workspaceId, name, userId, position);
        boards.insertColumns(tx, boardId, userId);
        boards.addMember(tx, boardId, userId, "ADMIN");
        return new BoardSeed(boardId, position);
    }

    @Override
    public List<HomeBoard> listForMember(Tx tx, UUID workspaceId, UUID userId) {
        return boards.listForMember(tx, workspaceId, userId);
    }

    @Override
    public boolean issueOnBoard(Tx tx, UUID issueId, UUID boardId) {
        return issues.onBoard(tx, issueId, boardId);
    }

    @Override
    public List<IssueScore> scores(Tx tx, List<UUID> issueIds) {
        return issues.scores(tx, issueIds.toArray(UUID[]::new));
    }

    @Override
    public Set<UUID> activeMemberIds(Tx tx, UUID boardId, List<UUID> userIds) {
        return boards.activeMembers(tx, boardId, userIds.toArray(UUID[]::new));
    }

    @Override
    public Optional<IssueRef> findIssue(Tx tx, UUID issueId) {
        return issues.ref(tx, issueId);
    }
}
