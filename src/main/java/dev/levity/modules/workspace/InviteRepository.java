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
public class InviteRepository {
    public static final int LIST_LIMIT = 100;

    public InviteRow insert(Tx tx, UUID inviteId, UUID workspaceId, UUID createdBy, int maxUses, String role, Instant expiresAt) {
        List<InviteRow> rows = Jdbc.updateReturning(tx, """
                INSERT INTO workspace_invites (id, workspace_id, created_by, max_uses, workspace_role, expires_at)
                VALUES (?, ?, ?, ?, ?::workspace_role_enum, ?)
                RETURNING id, workspace_id, token, created_by, max_uses, current_uses, expires_at, revoked_at, workspace_role, created_at
                """, InviteRepository::map, inviteId, workspaceId, createdBy, maxUses, role,
                expiresAt == null ? null : Timestamp.from(expiresAt));
        return rows.getFirst();
    }

    public void insertGrants(Tx tx, UUID inviteId, List<Grant> grants) {
        UUID[] boardIds = new UUID[grants.size()];
        String[] roles = new String[grants.size()];
        for (int index = 0; index < grants.size(); index++) {
            boardIds[index] = grants.get(index).boardId();
            roles[index] = grants.get(index).boardRole();
        }
        Jdbc.update(tx, """
                INSERT INTO invite_board_grants (id, invite_id, board_id, board_role)
                SELECT gen_random_uuid(), ?, ids, roles::board_role_enum
                FROM unnest(?::uuid[], ?::varchar[]) AS g(ids, roles)
                """, inviteId, boardIds, roles);
    }

    public List<Grant> grants(Tx tx, UUID inviteId) {
        return Jdbc.query(tx, """
                SELECT board_id, board_role FROM invite_board_grants
                WHERE invite_id = ?
                ORDER BY board_id
                LIMIT 100
                """, (rows) -> new Grant(rows.getObject(1, UUID.class), rows.getString(2)), inviteId);
    }

    /**
     * Locks the invite row. The WHERE clause is the quota check: current_uses is incremented only when a use remains.
     * The ledger row is inserted by the caller in the same transaction.
     */
    public Optional<InviteRow> consume(Tx tx, UUID token) {
        List<InviteRow> rows = Jdbc.updateReturning(tx, """
                UPDATE workspace_invites
                SET current_uses = current_uses + 1
                WHERE token = ?
                  AND revoked_at IS NULL
                  AND current_uses < max_uses
                  AND (expires_at IS NULL OR expires_at > now())
                RETURNING id, workspace_id, token, created_by, max_uses, current_uses, expires_at, revoked_at, workspace_role, created_at
                """, InviteRepository::map, token);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(rows.getFirst());
    }

    public void insertRedemption(Tx tx, UUID inviteId, UUID userId) {
        Jdbc.update(tx, """
                INSERT INTO invite_redemptions (id, invite_id, user_id) VALUES (?, ?, ?)
                """, UUID.randomUUID(), inviteId, userId);
    }

    public Optional<InviteRow> findByToken(Tx tx, UUID token) {
        return Jdbc.queryOne(tx, """
                SELECT id, workspace_id, token, created_by, max_uses, current_uses, expires_at, revoked_at, workspace_role, created_at
                FROM workspace_invites WHERE token = ?
                """, InviteRepository::map, token);
    }

    public List<InviteRow> list(Tx tx, UUID workspaceId) {
        return Jdbc.query(tx, """
                SELECT id, workspace_id, token, created_by, max_uses, current_uses, expires_at, revoked_at, workspace_role, created_at
                FROM workspace_invites
                WHERE workspace_id = ?
                ORDER BY created_at DESC
                LIMIT ?
                """, InviteRepository::map, workspaceId, LIST_LIMIT);
    }

    public void revoke(Tx tx, UUID workspaceId, UUID inviteId, Instant now) {
        int updated = Jdbc.update(tx, """
                UPDATE workspace_invites SET revoked_at = ?
                WHERE id = ? AND workspace_id = ? AND revoked_at IS NULL
                """, Timestamp.from(now), inviteId, workspaceId);
        if (updated == 0) {
            throw DomainException.of(ErrorCode.NOT_FOUND);
        }
    }

    private static InviteRow map(java.sql.ResultSet rows) throws java.sql.SQLException {
        return new InviteRow(
                rows.getObject(1, UUID.class),
                rows.getObject(2, UUID.class),
                rows.getObject(3, UUID.class),
                rows.getObject(4, UUID.class),
                rows.getInt(5),
                rows.getInt(6),
                Jdbc.instant(rows, 7),
                Jdbc.instant(rows, 8),
                rows.getString(9),
                Jdbc.instant(rows, 10)
        );
    }

    public record Grant(UUID boardId, String boardRole) {
    }

    public record InviteRow(
            UUID id,
            UUID workspaceId,
            UUID token,
            UUID createdBy,
            int maxUses,
            int currentUses,
            Instant expiresAt,
            Instant revokedAt,
            String workspaceRole,
            Instant createdAt
    ) {
    }
}
