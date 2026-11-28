package dev.levity.modules.workspace;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Tx;
import dev.levity.db.Jdbc;
import jakarta.enterprise.context.ApplicationScoped;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class WorkspaceRepository {
    public static final int LIST_LIMIT = 100;

    public List<WorkspaceRow> listForUser(Tx tx, UUID userId) {
        return Jdbc.query(tx, """
                SELECT w.id, w.name, w.status, w.created_by, w.created_at, w.updated_at
                FROM workspaces w
                JOIN workspace_members member ON member.workspace_id = w.id
                WHERE member.user_id = ?
                  AND member.membership_status = 'ACTIVE'
                  AND w.deleted_at IS NULL
                ORDER BY w.created_at DESC
                LIMIT ?
                """, WorkspaceRepository::map, userId, LIST_LIMIT);
    }

    public void insert(Tx tx, UUID workspaceId, String name, UUID createdBy, Instant now) {
        Timestamp stamp = Timestamp.from(now);
        Jdbc.update(tx, """
                INSERT INTO workspaces (id, name, status, created_by, created_at, updated_at)
                VALUES (?, ?, 'ACTIVE', ?, ?, ?)
                """, workspaceId, name, createdBy, stamp, stamp);
    }

    public Optional<WorkspaceRow> rename(Tx tx, UUID workspaceId, String name, Instant now) {
        return Jdbc.updateReturning(tx, """
                UPDATE workspaces SET name = ?, updated_at = ?
                WHERE id = ? AND deleted_at IS NULL
                RETURNING id, name, status, created_by, created_at, updated_at
                """, WorkspaceRepository::map, name, Timestamp.from(now), workspaceId).stream().findFirst();
    }

    public void softDelete(Tx tx, UUID workspaceId, Instant now) {
        int updated = Jdbc.update(tx, """
                UPDATE workspaces SET deleted_at = ?, updated_at = ?
                WHERE id = ? AND deleted_at IS NULL
                """, Timestamp.from(now), Timestamp.from(now), workspaceId);
        if (updated == 0) {
            throw DomainException.of(ErrorCode.NOT_FOUND);
        }
    }

    private static WorkspaceRow map(java.sql.ResultSet rows) throws java.sql.SQLException {
        return new WorkspaceRow(
                rows.getObject(1, UUID.class),
                rows.getString(2),
                rows.getString(3),
                rows.getObject(4, UUID.class),
                Jdbc.instant(rows, 5),
                Jdbc.instant(rows, 6)
        );
    }

    public record WorkspaceRow(UUID id, String name, String status, UUID createdBy, Instant createdAt, Instant updatedAt) {
    }
}
