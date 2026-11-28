package dev.levity.modules.workspace;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Tx;
import dev.levity.db.Jdbc;
import jakarta.enterprise.context.ApplicationScoped;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class CatalogRepository {
    public static final int LIST_LIMIT = 200;

    private static final String[][] SYSTEM = {
            {"low", "LOW", "#94A3B8", "arrow-down", "0"},
            {"medium", "MEDIUM", "#3B82F6", "minus", "1"},
            {"high", "HIGH", "#F97316", "arrow-up", "2"},
            {"critical", "CRITICAL", "#EF4444", "alert-circle", "3"}
    };

    public void seedSystem(Tx tx, UUID workspaceId, UUID createdBy) {
        for (String[] priority : SYSTEM) {
            Jdbc.update(tx, """
                    INSERT INTO workspace_priorities
                      (id, workspace_id, name, color, icon, position, code, is_system, status, created_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, true, 'ACTIVE', ?)
                    """, UUID.randomUUID(), workspaceId, priority[1], priority[2], priority[3],
                    Integer.parseInt(priority[4]), priority[0], createdBy);
        }
    }

    public Optional<UUID> systemId(Tx tx, UUID workspaceId, String code) {
        return Jdbc.queryOne(tx, """
                SELECT id FROM workspace_priorities
                WHERE workspace_id = ? AND code = ? AND is_system = true AND deleted_at IS NULL
                """, (rows) -> rows.getObject(1, UUID.class), workspaceId, code);
    }

    public boolean priorityInWorkspace(Tx tx, UUID workspaceId, UUID priorityId) {
        return Jdbc.queryOne(tx, """
                SELECT 1 FROM workspace_priorities
                WHERE id = ? AND workspace_id = ? AND deleted_at IS NULL
                LIMIT 1
                """, (rows) -> 1, priorityId, workspaceId).isPresent();
    }

    public boolean tagInWorkspace(Tx tx, UUID workspaceId, UUID tagId) {
        return Jdbc.queryOne(tx, """
                SELECT 1 FROM workspace_tags
                WHERE id = ? AND workspace_id = ? AND deleted_at IS NULL
                LIMIT 1
                """, (rows) -> 1, tagId, workspaceId).isPresent();
    }

    public List<TagRow> tags(Tx tx, UUID workspaceId) {
        return Jdbc.query(tx, """
                SELECT id, workspace_id, name, color, status, created_at, updated_at
                FROM workspace_tags
                WHERE workspace_id = ? AND deleted_at IS NULL
                ORDER BY name
                LIMIT ?
                """, (rows) -> new TagRow(
                rows.getObject(1, UUID.class), rows.getObject(2, UUID.class), rows.getString(3),
                rows.getString(4), rows.getString(5),
                Jdbc.instant(rows, 6), Jdbc.instant(rows, 7)
        ), workspaceId, LIST_LIMIT);
    }

    public void insertTag(Tx tx, UUID tagId, UUID workspaceId, String name, String color, UUID createdBy) {
        Jdbc.update(tx, """
                INSERT INTO workspace_tags (id, workspace_id, name, color, created_by)
                VALUES (?, ?, ?, ?, ?)
                """, tagId, workspaceId, name, color, createdBy);
    }

    /** Scoped to the authorized workspace: a tag id from another workspace is NOT_FOUND. */
    public void deleteTag(Tx tx, UUID workspaceId, UUID tagId) {
        int updated = Jdbc.update(tx, """
                UPDATE workspace_tags SET deleted_at = now(), status = 'ARCHIVED'
                WHERE id = ? AND workspace_id = ? AND deleted_at IS NULL
                """, tagId, workspaceId);
        if (updated == 0) {
            throw DomainException.of(ErrorCode.NOT_FOUND);
        }
    }

    public List<PriorityRow> priorities(Tx tx, UUID workspaceId) {
        return Jdbc.query(tx, """
                SELECT id, workspace_id, name, color, icon, position, code, is_system, status, created_at, updated_at
                FROM workspace_priorities
                WHERE workspace_id = ? AND deleted_at IS NULL
                ORDER BY position
                LIMIT ?
                """, (rows) -> new PriorityRow(
                rows.getObject(1, UUID.class), rows.getObject(2, UUID.class), rows.getString(3), rows.getString(4),
                rows.getString(5), rows.getInt(6), rows.getString(7), rows.getBoolean(8), rows.getString(9),
                Jdbc.instant(rows, 10), Jdbc.instant(rows, 11)
        ), workspaceId, LIST_LIMIT);
    }

    public void insertPriority(Tx tx, UUID priorityId, UUID workspaceId, String name, String color, String icon, int position, UUID createdBy) {
        Jdbc.update(tx, """
                INSERT INTO workspace_priorities (id, workspace_id, name, color, icon, position, is_system, created_by)
                VALUES (?, ?, ?, ?, ?, ?, false, ?)
                """, priorityId, workspaceId, name, color, icon, position, createdBy);
    }

    /** Scoped to the authorized workspace: a priority id from another workspace is NOT_FOUND. */
    public void deletePriority(Tx tx, UUID workspaceId, UUID priorityId) {
        Boolean system = Jdbc.queryOne(tx, """
                SELECT is_system FROM workspace_priorities WHERE id = ? AND workspace_id = ? AND deleted_at IS NULL
                FOR UPDATE
                """, (rows) -> rows.getBoolean(1), priorityId, workspaceId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
        if (system) {
            throw DomainException.reason(ErrorCode.CONFLICT, "SYSTEM_PRIORITY");
        }
        Jdbc.update(tx, "UPDATE workspace_priorities SET deleted_at = now(), status = 'ARCHIVED' WHERE id = ? AND workspace_id = ?",
                priorityId, workspaceId);
    }

    public record TagRow(UUID id, UUID workspaceId, String name, String color, String status, Instant createdAt, Instant updatedAt) {
    }

    public record PriorityRow(
            UUID id, UUID workspaceId, String name, String color, String icon, int position,
            String code, boolean system, String status, Instant createdAt, Instant updatedAt
    ) {
    }
}
