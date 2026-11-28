package dev.levity.modules.board;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Tx;
import dev.levity.db.Jdbc;
import jakarta.enterprise.context.ApplicationScoped;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@ApplicationScoped
public class BoardRepository {
    /** One board screen. A column past this is not rendered by the client in one payload. */
    public static final int COLUMN_LIMIT = 50;
    public static final int ISSUE_LIMIT = 500;
    public static final int MEMBER_LOOKUP_LIMIT = 200;

    public UUID insertBoard(Tx tx, UUID boardId, UUID workspaceId, String name, UUID createdBy, double position) {
        Jdbc.update(tx, """
                INSERT INTO boards (id, workspace_id, name, position, created_by)
                VALUES (?, ?, ?, ?, ?)
                """, boardId, workspaceId, name, position, createdBy);
        return boardId;
    }

    public void insertColumns(Tx tx, UUID boardId, UUID createdBy) {
        Jdbc.update(tx, """
                INSERT INTO board_columns (id, board_id, title, position, column_type, created_by)
                VALUES
                  (?, ?, 'To Do', 0, 'TODO', ?),
                  (?, ?, 'In Progress', 1, 'IN_PROGRESS', ?),
                  (?, ?, 'Review', 2, 'REVIEW', ?),
                  (?, ?, 'Done', 3, 'DONE', ?)
                """, UUID.randomUUID(), boardId, createdBy,
                UUID.randomUUID(), boardId, createdBy,
                UUID.randomUUID(), boardId, createdBy,
                UUID.randomUUID(), boardId, createdBy);
    }

    /**
     * A grant never lowers an existing role: board_role_enum is declared ADMIN, EDITOR, VIEWER,
     * so LEAST keeps the stronger one. Accepting a VIEWER invite must not demote a board ADMIN.
     */
    public void addMember(Tx tx, UUID boardId, UUID userId, String role) {
        Jdbc.update(tx, """
                INSERT INTO board_members (id, board_id, user_id, role, membership_status)
                VALUES (?, ?, ?, ?::board_role_enum, 'ACTIVE')
                ON CONFLICT (board_id, user_id) WHERE membership_status = 'ACTIVE'
                DO UPDATE SET role = LEAST(board_members.role, EXCLUDED.role), left_at = NULL
                """, UUID.randomUUID(), boardId, userId, role);
    }

    /**
     * A board role counts only while the user is still an active member of the board's workspace and
     * neither the board nor the workspace is deleted. Removal from the workspace also revokes board rows
     * (revokeInWorkspace); this join covers rows left behind before that existed.
     */
    public Optional<String> role(Tx tx, UUID userId, UUID boardId) {
        return Jdbc.queryOne(tx, """
                SELECT member.role
                FROM board_members member
                JOIN boards b ON b.id = member.board_id AND b.deleted_at IS NULL
                JOIN workspaces w ON w.id = b.workspace_id AND w.deleted_at IS NULL
                JOIN workspace_members wm ON wm.workspace_id = b.workspace_id AND wm.user_id = member.user_id
                                         AND wm.membership_status = 'ACTIVE'
                WHERE member.user_id = ? AND member.board_id = ? AND member.membership_status = 'ACTIVE'
                """, (rows) -> rows.getString(1), userId, boardId);
    }

    /** Called when a user leaves or is removed from a workspace: every board membership there ends too. */
    public void revokeInWorkspace(Tx tx, UUID workspaceId, UUID userId, Instant now) {
        Jdbc.update(tx, """
                UPDATE board_members member
                SET membership_status = 'REMOVED', left_at = ?
                FROM boards b
                WHERE b.id = member.board_id AND b.workspace_id = ?
                  AND member.user_id = ? AND member.membership_status = 'ACTIVE'
                """, java.sql.Timestamp.from(now), workspaceId, userId);
    }

    /**
     * Same rule as {@link #role}, returning the board's workspace instead of the role: a read that needs both the
     * access check and the workspace pays one round trip, not two.
     */
    public Optional<UUID> memberWorkspace(Tx tx, UUID userId, UUID boardId) {
        return Jdbc.queryOne(tx, """
                SELECT b.workspace_id
                FROM board_members member
                JOIN boards b ON b.id = member.board_id AND b.deleted_at IS NULL
                JOIN workspaces w ON w.id = b.workspace_id AND w.deleted_at IS NULL
                JOIN workspace_members wm ON wm.workspace_id = b.workspace_id AND wm.user_id = member.user_id
                                         AND wm.membership_status = 'ACTIVE'
                WHERE member.user_id = ? AND member.board_id = ? AND member.membership_status = 'ACTIVE'
                """, (rows) -> rows.getObject(1, UUID.class), userId, boardId);
    }

    public Optional<UUID> workspaceOf(Tx tx, UUID boardId) {
        return Jdbc.queryOne(tx, """
                SELECT workspace_id FROM boards WHERE id = ? AND deleted_at IS NULL
                """, (rows) -> rows.getObject(1, UUID.class), boardId);
    }

    public List<dev.levity.core.access.BoardAccess.HomeBoard> listForMember(Tx tx, UUID workspaceId, UUID userId) {
        return Jdbc.query(tx, """
                SELECT b.id, b.workspace_id, b.name, b.position, member.role
                FROM board_members member
                JOIN boards b ON b.id = member.board_id
                WHERE member.user_id = ?
                  AND member.membership_status = 'ACTIVE'
                  AND b.workspace_id = ?
                  AND b.deleted_at IS NULL
                ORDER BY b.position
                LIMIT ?
                """, (rows) -> new dev.levity.core.access.BoardAccess.HomeBoard(
                rows.getObject(1, UUID.class),
                rows.getObject(2, UUID.class),
                rows.getString(3),
                rows.getDouble(4),
                rows.getString(5)
        ), userId, workspaceId, COLUMN_LIMIT);
    }

    public void requireWriter(Tx tx, UUID userId, UUID boardId) {
        String role = role(tx, userId, boardId).orElseThrow(() -> DomainException.of(ErrorCode.FORBIDDEN));
        if (!"ADMIN".equals(role) && !"EDITOR".equals(role)) {
            throw DomainException.of(ErrorCode.FORBIDDEN);
        }
    }

    public void requireMember(Tx tx, UUID userId, UUID boardId) {
        role(tx, userId, boardId).orElseThrow(() -> DomainException.of(ErrorCode.FORBIDDEN));
    }

    public Set<UUID> activeMembers(Tx tx, UUID boardId, UUID[] userIds) {
        if (userIds.length == 0) {
            return Set.of();
        }
        // Same rule as role(): a stale board row of someone who left the workspace does not count.
        List<UUID> found = Jdbc.query(tx, """
                SELECT member.user_id
                FROM board_members member
                JOIN boards b ON b.id = member.board_id
                JOIN workspace_members wm ON wm.workspace_id = b.workspace_id AND wm.user_id = member.user_id
                                         AND wm.membership_status = 'ACTIVE'
                WHERE member.board_id = ? AND member.membership_status = 'ACTIVE' AND member.user_id = ANY (?)
                LIMIT ?
                """, (rows) -> rows.getObject(1, UUID.class), boardId, userIds, MEMBER_LOOKUP_LIMIT);
        return Set.copyOf(found);
    }

    /** Index idx_board_columns_board_position delivers ORDER BY position and stops at the limit. */
    /** Params: board id, limit. IssueRepository.boardContent sends it together with the issue list. */
    static final String COLUMNS_SQL = """
            SELECT id, board_id, title, position, wip_limit, column_type, created_by, created_at
            FROM board_columns
            WHERE board_id = ?
            ORDER BY position
            LIMIT ?
            """;

    static final Jdbc.RowReader<ColumnRow> COLUMN_ROW = (rows) -> new ColumnRow(
            rows.getObject(1, UUID.class), rows.getObject(2, UUID.class), rows.getString(3), rows.getDouble(4),
            (Integer) rows.getObject(5), rows.getString(6), rows.getObject(7, UUID.class),
            Jdbc.instant(rows, 8));

    /** Locks the column before the WIP count so two creates cannot both pass the limit. */
    public ColumnLock lockColumn(Tx tx, UUID columnId) {
        return Jdbc.queryOne(tx, """
                SELECT id, board_id, wip_limit FROM board_columns WHERE id = ? FOR UPDATE
                """, (rows) -> new ColumnLock(rows.getObject(1, UUID.class), rows.getObject(2, UUID.class), (Integer) rows.getObject(3)), columnId)
                .orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
    }

    public int countIssues(Tx tx, UUID columnId) {
        return Jdbc.queryOne(tx, "SELECT count(*)::int FROM issues WHERE column_id = ?", (rows) -> rows.getInt(1), columnId).orElse(0);
    }

    public record ColumnRow(UUID id, UUID boardId, String title, double position, Integer wipLimit, String columnType, UUID createdBy, Instant createdAt) {
    }

    public record ColumnLock(UUID id, UUID boardId, Integer wipLimit) {
    }
}
