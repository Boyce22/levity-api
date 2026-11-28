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
public class MemberRepository {
    /** A workspace member list is that workspace's aggregate, capped so one request cannot load every membership ever. */
    public static final int LIST_LIMIT = 500;

    public Optional<String> activeRole(Tx tx, UUID userId, UUID workspaceId) {
        return Jdbc.queryOne(tx, """
                SELECT role FROM workspace_members
                WHERE user_id = ? AND workspace_id = ? AND membership_status = 'ACTIVE'
                """, (rows) -> rows.getString(1), userId, workspaceId);
    }

    public void requireRole(Tx tx, UUID userId, UUID workspaceId, String... allowed) {
        String role = activeRole(tx, userId, workspaceId).orElseThrow(() -> DomainException.of(ErrorCode.FORBIDDEN));
        for (String candidate : allowed) {
            if (candidate.equals(role)) {
                return;
            }
        }
        throw DomainException.of(ErrorCode.FORBIDDEN);
    }

    /**
     * Partial unique index uq_workspace_members_live is the race guarantee.
     * Lock order for accept: invite row first, then this upsert.
     */
    public MemberRow upsertActive(Tx tx, UUID workspaceId, UUID userId, String role) {
        List<MemberRow> rows = Jdbc.updateReturning(tx, """
                INSERT INTO workspace_members (id, workspace_id, user_id, role, membership_status)
                VALUES (?, ?, ?, ?::workspace_role_enum, 'ACTIVE')
                ON CONFLICT (workspace_id, user_id) WHERE membership_status = 'ACTIVE'
                DO UPDATE SET role = EXCLUDED.role
                RETURNING id, workspace_id, user_id, role, membership_status, joined_at, left_at, last_accessed_at,
                          NULL::varchar, NULL::varchar, NULL::varchar, NULL::varchar
                """, MemberRepository::map, UUID.randomUUID(), workspaceId, userId, role);
        return rows.getFirst();
    }

    public void updateRole(Tx tx, UUID workspaceId, UUID userId, String role) {
        int updated = Jdbc.update(tx, """
                UPDATE workspace_members SET role = ?::workspace_role_enum
                WHERE workspace_id = ? AND user_id = ? AND membership_status = 'ACTIVE'
                """, role, workspaceId, userId);
        if (updated == 0) {
            throw DomainException.of(ErrorCode.NOT_FOUND);
        }
    }

    public void remove(Tx tx, UUID workspaceId, UUID userId, java.time.Instant now) {
        int updated = Jdbc.update(tx, """
                UPDATE workspace_members
                SET membership_status = 'REMOVED', left_at = ?
                WHERE workspace_id = ? AND user_id = ? AND membership_status = 'ACTIVE'
                """, java.sql.Timestamp.from(now), workspaceId, userId);
        if (updated == 0) {
            throw DomainException.of(ErrorCode.NOT_FOUND);
        }
    }

    private static MemberRow map(java.sql.ResultSet rows) throws java.sql.SQLException {
        return new MemberRow(
                rows.getObject(1, UUID.class),
                rows.getObject(2, UUID.class),
                rows.getObject(3, UUID.class),
                rows.getString(4),
                rows.getString(5),
                Jdbc.instant(rows, 6),
                Jdbc.instant(rows, 7),
                Jdbc.instant(rows, 8),
                rows.getString(9),
                rows.getString(10),
                rows.getString(11),
                rows.getString(12)
        );
    }

    public record MemberRow(
            UUID id,
            UUID workspaceId,
            UUID userId,
            String role,
            String membershipStatus,
            Instant joinedAt,
            Instant leftAt,
            Instant lastAccessedAt,
            String username,
            String firstName,
            String lastName,
            String avatarUrl
    ) {
    }
}
