package dev.levity.modules.board;

import dev.levity.core.Clock;
import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Isolation;
import dev.levity.core.Tx;
import dev.levity.core.UnitOfWork;
import dev.levity.core.access.CatalogAccess;
import dev.levity.core.access.NotificationAccess;
import dev.levity.modules.board.domain.WipRules;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class IssueCommands {
    /** One drag payload. Larger batches are a client bug, not a table scan. */
    public static final int MOVE_LIMIT = 200;

    private final UnitOfWork unitOfWork;
    private final BoardRepository boards;
    private final IssueRepository issues;
    private final CatalogAccess catalog;
    private final NotificationAccess notifications;
    private final Clock clock;

    @Inject
    public IssueCommands(UnitOfWork unitOfWork, BoardRepository boards, IssueRepository issues, CatalogAccess catalog,
                         NotificationAccess notifications, Clock clock) {
        this.unitOfWork = unitOfWork;
        this.boards = boards;
        this.issues = issues;
        this.catalog = catalog;
        this.notifications = notifications;
        this.clock = clock;
    }

    public BoardView load(UUID userId, UUID boardId) {
        // Round trips: settings+BEGIN, access check (returns the workspace), columns+issues together, COMMIT.
        return unitOfWork.run(tx -> {
            UUID workspaceId = boards.memberWorkspace(tx, userId, boardId)
                    .orElseThrow(() -> DomainException.of(ErrorCode.FORBIDDEN));
            IssueRepository.BoardContent content = issues.boardContent(tx, boardId);
            return new BoardView(workspaceId, content.columns(), content.issues());
        }, Isolation.REPEATABLE_READ_RO);
    }

    /**
     * Lock order: the destination column, then the new issue row. The column lock is what makes the WIP count stable.
     * @throws DomainException BAD_REQUEST WIP_LIMIT when the column is full.
     */
    public IssueRepository.IssueRow create(UUID userId, UUID boardId, String content, UUID columnId, double position,
                                          String description, UUID priorityId, UUID tagId, UUID assigneeId,
                                          Integer storyPoints, Double estimatedHours) {
        return unitOfWork.run(tx -> {
            BoardRepository.ColumnLock column = boards.lockColumn(tx, columnId);
            if (!boardId.equals(column.boardId())) {
                throw DomainException.of(ErrorCode.NOT_FOUND);
            }
            boards.requireWriter(tx, userId, boardId);
            int current = boards.countIssues(tx, columnId);
            WipRules.ensureRoom(column.wipLimit(), current, 1);
            UUID workspaceId = boards.workspaceOf(tx, boardId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
            UUID chosenPriority = priorityId == null ? catalog.mediumPriorityId(tx, workspaceId) : priorityId;
            catalog.assertPriority(tx, workspaceId, chosenPriority);
            if (tagId != null) {
                catalog.assertTag(tx, workspaceId, tagId);
            }
            // Otherwise any user id in the system could be assigned and would get an ASSIGNMENT notice.
            if (assigneeId != null && !boards.activeMembers(tx, boardId, new UUID[] {assigneeId}).contains(assigneeId)) {
                throw DomainException.reason(ErrorCode.BAD_REQUEST, "ASSIGNEE");
            }
            UUID issueId = UUID.randomUUID();
            IssueRepository.IssueRow created = issues.insert(tx, issueId, userId, content, columnId, position, description,
                    chosenPriority, tagId, assigneeId, storyPoints, estimatedHours, clock.now());
            issues.recordEvent(tx, issueId, userId, "created", "issue", null, null);
            if (assigneeId != null && !assigneeId.equals(userId)) {
                notifications.notifyAll(tx, List.of(new NotificationAccess.Notice(assigneeId, userId, issueId, "ASSIGNMENT")));
            }
            return created;
        }, Isolation.READ_COMMITTED);
    }

    public void delete(UUID userId, UUID boardId, UUID issueId) {
        unitOfWork.run(tx -> {
            requireIssue(tx, userId, boardId, issueId, true);
            issues.delete(tx, issueId);
            return null;
        }, Isolation.READ_COMMITTED);
    }

    public List<IssueRepository.EventRow> history(UUID userId, UUID boardId, UUID issueId) {
        return unitOfWork.run(tx -> {
            requireIssue(tx, userId, boardId, issueId, false);
            return issues.history(tx, issueId);
        }, Isolation.READ_COMMITTED);
    }

    /**
     * Lock order: destination columns by id, then issues by id. Two concurrent drags take the same locks in the same order.
     */
    public void move(UUID userId, UUID boardId, List<Move> moves) {
        if (moves.isEmpty() || moves.size() > MOVE_LIMIT) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "MOVE_BATCH");
        }
        List<Move> ordered = new ArrayList<>(moves);
        ordered.sort(Comparator.comparing(Move::issueId));
        unitOfWork.run(tx -> {
            boards.requireWriter(tx, userId, boardId);
            List<UUID> columnIds = new ArrayList<>();
            for (Move move : ordered) {
                if (move.columnId() != null) {
                    columnIds.add(move.columnId());
                }
            }
            columnIds.sort(Comparator.naturalOrder());
            for (UUID columnId : columnIds) {
                BoardRepository.ColumnLock column = boards.lockColumn(tx, columnId);
                if (!boardId.equals(column.boardId())) {
                    throw DomainException.reason(ErrorCode.BAD_REQUEST, "COLUMN_BOARD");
                }
            }
            UUID[] ids = new UUID[ordered.size()];
            Double[] positions = new Double[ordered.size()];
            UUID[] columns = new UUID[ordered.size()];
            for (int index = 0; index < ordered.size(); index++) {
                ids[index] = ordered.get(index).issueId();
                positions[index] = ordered.get(index).position();
                columns[index] = ordered.get(index).columnId();
            }
            issues.move(tx, boardId, ids, positions, columns);
            return null;
        }, Isolation.READ_COMMITTED);
    }

    private void requireIssue(Tx tx, UUID userId, UUID boardId, UUID issueId, boolean write) {
        var issue = issues.ref(tx, issueId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
        if (!boardId.equals(issue.boardId())) {
            throw DomainException.of(ErrorCode.NOT_FOUND);
        }
        if (write) {
            boards.requireWriter(tx, userId, boardId);
        } else {
            boards.requireMember(tx, userId, boardId);
        }
    }

    public record Move(UUID issueId, double position, UUID columnId) {
    }

    public record BoardView(UUID workspaceId, List<BoardRepository.ColumnRow> columns, List<IssueRepository.IssueRow> issues) {
    }
}
