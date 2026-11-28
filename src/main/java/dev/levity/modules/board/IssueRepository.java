package dev.levity.modules.board;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Tx;
import dev.levity.core.access.BoardAccess;
import dev.levity.db.Jdbc;
import jakarta.enterprise.context.ApplicationScoped;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class IssueRepository {
    public static final int EVENT_LIMIT = 100;

    public IssueRow insert(Tx tx, UUID issueId, UUID userId, String content, UUID columnId, double position, String description,
                           UUID priorityId, UUID tagId, UUID assigneeId, Integer storyPoints, Double estimatedHours, Instant now) {
        List<IssueRow> rows = Jdbc.updateReturning(tx, """
                INSERT INTO issues (id, content, position, description, assignee_id, priority_id, tag_id, column_id, created_by, created_at, story_points, estimated_hours)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                RETURNING id, content, position, description, cover_url, assignee_id, priority_id, tag_id, progress, due_date,
                          column_id, created_by, created_at, story_points, estimated_hours
                """, IssueRepository::map, issueId, content, position, description, assigneeId, priorityId, tagId, columnId, userId,
                Timestamp.from(now), storyPoints, estimatedHours);
        return rows.getFirst();
    }

    public void recordEvent(Tx tx, UUID issueId, UUID userId, String action, String field, String oldVal, String newVal) {
        Jdbc.update(tx, """
                INSERT INTO issue_events (id, issue_id, created_by, action_type, field, old_val, new_val)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), issueId, userId, action, field, oldVal, newVal);
    }

    public Optional<IssueRow> find(Tx tx, UUID issueId) {
        return Jdbc.queryOne(tx, """
                SELECT id, content, position, description, cover_url, assignee_id, priority_id, tag_id, progress, due_date,
                       column_id, created_by, created_at, story_points, estimated_hours
                FROM issues WHERE id = ?
                """, IssueRepository::map, issueId);
    }

    public Optional<BoardAccess.IssueRef> ref(Tx tx, UUID issueId) {
        return Jdbc.queryOne(tx, """
                SELECT i.id, i.column_id, c.board_id
                FROM issues i
                JOIN board_columns c ON c.id = i.column_id
                WHERE i.id = ?
                """, (rows) -> new BoardAccess.IssueRef(rows.getObject(1, UUID.class), rows.getObject(2, UUID.class), rows.getObject(3, UUID.class)), issueId);
    }

    public boolean onBoard(Tx tx, UUID issueId, UUID boardId) {
        return ref(tx, issueId).map(issue -> boardId.equals(issue.boardId())).orElse(false);
    }

    public List<BoardAccess.IssueScore> scores(Tx tx, UUID[] issueIds) {
        if (issueIds.length == 0) {
            return List.of();
        }
        return Jdbc.query(tx, """
                SELECT id, progress, story_points, estimated_hours
                FROM issues WHERE id = ANY (?)
                LIMIT ?
                """, (rows) -> new BoardAccess.IssueScore(
                rows.getObject(1, UUID.class),
                (Integer) rows.getObject(2),
                (Integer) rows.getObject(3),
                (Double) rows.getObject(4)
        ), issueIds, BoardRepository.ISSUE_LIMIT);
    }

    /**
     * Issues of one board. The comment count is a scalar subquery so it runs after LIMIT, not as a join that
     * multiplies rows before the limit. Index idx_issues_column_position supports the column filter.
     */
    public record BoardContent(List<BoardRepository.ColumnRow> columns, List<IssueRow> issues) {
    }

    /** Columns and issues of one board in a single round trip (Jdbc.queryTwo). */
    public BoardContent boardContent(Tx tx, UUID boardId) {
        Jdbc.Two<BoardRepository.ColumnRow, IssueRow> both = Jdbc.queryTwo(tx,
                BoardRepository.COLUMNS_SQL, BoardRepository.COLUMN_ROW,
                BOARD_ISSUES_SQL, BOARD_ISSUE_ROW,
                boardId, BoardRepository.COLUMN_LIMIT, boardId, BoardRepository.ISSUE_LIMIT);
        return new BoardContent(both.first(), both.second());
    }

    /** Params: board id, limit. */
    private static final String BOARD_ISSUES_SQL = """
            SELECT i.id, i.content, i.position, i.description, i.cover_url, i.assignee_id, i.priority_id, i.tag_id,
                   i.progress, i.due_date, i.column_id, i.created_by, i.created_at, i.story_points, i.estimated_hours,
                   (SELECT count(*)::int FROM issue_comments c WHERE c.issue_id = i.id) AS comment_count
            FROM issues i
            JOIN board_columns col ON col.id = i.column_id
            WHERE col.board_id = ?
            ORDER BY col.position, i.position
            LIMIT ?
            """;

    private static final Jdbc.RowReader<IssueRow> BOARD_ISSUE_ROW = (rows) -> {
        IssueRow issue = map(rows);
        issue.commentCount = rows.getInt(16);
        return issue;
    };

    public void delete(Tx tx, UUID issueId) {
        Jdbc.update(tx, "DELETE FROM issues WHERE id = ?", issueId);
    }

    public List<EventRow> history(Tx tx, UUID issueId) {
        return Jdbc.query(tx, """
                SELECT id, issue_id, created_by, action_type, field, old_val, new_val, created_at
                FROM issue_events
                WHERE issue_id = ?
                ORDER BY created_at DESC
                LIMIT ?
                """, (rows) -> new EventRow(
                rows.getObject(1, UUID.class), rows.getObject(2, UUID.class), rows.getObject(3, UUID.class),
                rows.getString(4), rows.getString(5), rows.getString(6), rows.getString(7),
                Jdbc.instant(rows, 8)
        ), issueId, EVENT_LIMIT);
    }

    /**
     * Locks the touched issues in id order before rewriting positions, so two drags cannot deadlock.
     * Columns are locked by the caller first, also in id order.
     */
    /**
     * Locks only issues that sit on boardId. Any id outside it (another board or workspace, or unknown) fails the
     * whole batch with NOT_FOUND, so a writer on one board cannot pull an issue in from elsewhere.
     * The write statement carries the same board filter, so it can never touch a row the check did not see.
     */
    public void move(Tx tx, UUID boardId, UUID[] issueIds, Double[] positions, UUID[] columnIds) {
        long distinct = java.util.Arrays.stream(issueIds).distinct().count();
        List<UUID> locked = Jdbc.query(tx, """
                SELECT id FROM issues
                WHERE id = ANY (?) AND column_id IN (SELECT id FROM board_columns WHERE board_id = ?)
                ORDER BY id LIMIT ? FOR UPDATE
                """, (rows) -> rows.getObject(1, UUID.class), (Object) issueIds, boardId, issueIds.length);
        if (locked.size() != distinct) {
            throw DomainException.of(ErrorCode.NOT_FOUND);
        }
        Jdbc.update(tx, """
                UPDATE issues AS issue
                SET position = moved.position,
                    column_id = COALESCE(moved.column_id, issue.column_id)
                FROM unnest(?::uuid[], ?::float8[], ?::uuid[]) AS moved(id, position, column_id)
                WHERE issue.id = moved.id AND issue.column_id IN (SELECT id FROM board_columns WHERE board_id = ?)
                """, (Object) issueIds, positions, (Object) columnIds, boardId);
    }

    private static IssueRow map(java.sql.ResultSet rows) throws java.sql.SQLException {
        return new IssueRow(
                rows.getObject(1, UUID.class), rows.getString(2), rows.getDouble(3), rows.getString(4), rows.getString(5),
                (UUID) rows.getObject(6), rows.getObject(7, UUID.class), (UUID) rows.getObject(8),
                (Integer) rows.getObject(9),
                Jdbc.instant(rows, 10),
                rows.getObject(11, UUID.class), rows.getObject(12, UUID.class), Jdbc.instant(rows, 13),
                (Integer) rows.getObject(14), (Double) rows.getObject(15)
        );
    }

    public static final class IssueRow {
        public final UUID id;
        public final String content;
        public final double position;
        public final String description;
        public final String coverUrl;
        public final UUID assigneeId;
        public final UUID priorityId;
        public final UUID tagId;
        public final Integer progress;
        public final Instant dueDate;
        public final UUID columnId;
        public final UUID createdBy;
        public final Instant createdAt;
        public final Integer storyPoints;
        public final Double estimatedHours;
        public int commentCount;

        public IssueRow(UUID id, String content, double position, String description, String coverUrl, UUID assigneeId,
                        UUID priorityId, UUID tagId, Integer progress, Instant dueDate, UUID columnId, UUID createdBy,
                        Instant createdAt, Integer storyPoints, Double estimatedHours) {
            this.id = id;
            this.content = content;
            this.position = position;
            this.description = description;
            this.coverUrl = coverUrl;
            this.assigneeId = assigneeId;
            this.priorityId = priorityId;
            this.tagId = tagId;
            this.progress = progress;
            this.dueDate = dueDate;
            this.columnId = columnId;
            this.createdBy = createdBy;
            this.createdAt = createdAt;
            this.storyPoints = storyPoints;
            this.estimatedHours = estimatedHours;
        }
    }

    public record EventRow(UUID id, UUID issueId, UUID createdBy, String actionType, String field, String oldVal, String newVal, Instant createdAt) {
    }
}
