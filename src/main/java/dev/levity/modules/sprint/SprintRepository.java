package dev.levity.modules.sprint;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Tx;
import dev.levity.db.Jdbc;
import jakarta.enterprise.context.ApplicationScoped;

import java.sql.Date;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class SprintRepository {
    public static final int LIST_LIMIT = 100;

    public SprintRow insert(Tx tx, UUID sprintId, UUID boardId, String name, String goal, String start, String end,
                            String tracking, Double capacity, UUID createdBy) {
        List<SprintRow> rows = Jdbc.updateReturning(tx, """
                INSERT INTO sprints (id, board_id, name, goal, start_date, end_date, tracking_mode, capacity_points, created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?::sprint_tracking_mode_enum, ?, ?)
                RETURNING id, board_id, name, goal, start_date, end_date, status, tracking_mode, capacity_points, velocity_points, created_by, created_at
                """, SprintRepository::map, sprintId, boardId, name, goal, Date.valueOf(start), Date.valueOf(end), tracking, capacity, createdBy);
        return rows.getFirst();
    }

    public List<SprintRow> list(Tx tx, UUID boardId) {
        return Jdbc.query(tx, """
                SELECT id, board_id, name, goal, start_date, end_date, status, tracking_mode, capacity_points, velocity_points, created_by, created_at
                FROM sprints WHERE board_id = ? ORDER BY created_at DESC LIMIT ?
                """, SprintRepository::map, boardId, LIST_LIMIT);
    }

    public Optional<SprintRow> find(Tx tx, UUID boardId, UUID sprintId) {
        return Jdbc.queryOne(tx, """
                SELECT id, board_id, name, goal, start_date, end_date, status, tracking_mode, capacity_points, velocity_points, created_by, created_at
                FROM sprints WHERE id = ? AND board_id = ?
                """, SprintRepository::map, sprintId, boardId);
    }

    public Optional<SprintRow> active(Tx tx, UUID boardId) {
        return Jdbc.queryOne(tx, """
                SELECT id, board_id, name, goal, start_date, end_date, status, tracking_mode, capacity_points, velocity_points, created_by, created_at
                FROM sprints WHERE board_id = ? AND status = 'ACTIVE' LIMIT 1
                """, SprintRepository::map, boardId);
    }

    /** uq_sprints_one_active is the guarantee that two activations cannot both commit. */
    public SprintRow activate(Tx tx, UUID boardId, UUID sprintId) {
        List<SprintRow> rows = Jdbc.updateReturning(tx, """
                UPDATE sprints SET status = 'ACTIVE'
                WHERE id = ? AND board_id = ? AND status = 'PLANNING'
                RETURNING id, board_id, name, goal, start_date, end_date, status, tracking_mode, capacity_points, velocity_points, created_by, created_at
                """, SprintRepository::map, sprintId, boardId);
        if (rows.isEmpty()) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "SPRINT_NOT_PLANNING");
        }
        return rows.getFirst();
    }

    public void complete(Tx tx, UUID sprintId, double velocity) {
        Jdbc.update(tx, "UPDATE sprints SET status = 'COMPLETED', velocity_points = ? WHERE id = ? AND status = 'ACTIVE'", velocity, sprintId);
    }

    public void deletePlanning(Tx tx, UUID sprintId) {
        int updated = Jdbc.update(tx, "DELETE FROM sprints WHERE id = ? AND status = 'PLANNING'", sprintId);
        if (updated == 0) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "SPRINT_NOT_PLANNING");
        }
    }

    public List<UUID> liveIssueIds(Tx tx, UUID sprintId) {
        return Jdbc.query(tx, """
                SELECT issue_id FROM sprint_issues
                WHERE sprint_id = ? AND removed_at IS NULL
                ORDER BY position
                LIMIT ?
                """, (rows) -> rows.getObject(1, UUID.class), sprintId, LIST_LIMIT);
    }

    public void addIssue(Tx tx, UUID sprintId, UUID issueId, int position) {
        Jdbc.update(tx, """
                INSERT INTO sprint_issues (id, sprint_id, issue_id, position)
                VALUES (?, ?, ?, ?)
                """, UUID.randomUUID(), sprintId, issueId, position);
    }

    public void removeIssue(Tx tx, UUID sprintId, UUID issueId) {
        Jdbc.update(tx, """
                UPDATE sprint_issues SET removed_at = now()
                WHERE sprint_id = ? AND issue_id = ? AND removed_at IS NULL
                """, sprintId, issueId);
    }

    public void carryOver(Tx tx, UUID fromSprint, UUID toSprint, UUID issueId) {
        Jdbc.update(tx, """
                UPDATE sprint_issues SET removed_at = now(), moved_to_sprint_id = ?
                WHERE sprint_id = ? AND issue_id = ? AND removed_at IS NULL
                """, toSprint, fromSprint, issueId);
        Jdbc.update(tx, """
                INSERT INTO sprint_issues (id, sprint_id, issue_id, position)
                VALUES (?, ?, ?, 0)
                """, UUID.randomUUID(), toSprint, issueId);
    }

    private static SprintRow map(java.sql.ResultSet rows) throws java.sql.SQLException {
        return new SprintRow(
                rows.getObject(1, UUID.class), rows.getObject(2, UUID.class), rows.getString(3), rows.getString(4),
                rows.getDate(5).toString(), rows.getDate(6).toString(), rows.getString(7), rows.getString(8),
                (Double) rows.getObject(9), (Double) rows.getObject(10), rows.getObject(11, UUID.class),
                Jdbc.instant(rows, 12)
        );
    }

    public record SprintRow(
            UUID id, UUID boardId, String name, String goal, String startDate, String endDate, String status,
            String trackingMode, Double capacityPoints, Double velocityPoints, UUID createdBy, Instant createdAt
    ) {
    }
}
