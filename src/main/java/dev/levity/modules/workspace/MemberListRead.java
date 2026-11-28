package dev.levity.modules.workspace;

import dev.levity.core.Tx;
import dev.levity.db.Jdbc;
import jakarta.enterprise.context.ApplicationScoped;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Read model: workspace_members joined to users. Does not write or lock users. */
@ApplicationScoped
public class MemberListRead {
    public List<MemberRepository.MemberRow> list(Tx tx, UUID workspaceId) {
        return Jdbc.query(tx, """
                SELECT member.id, member.workspace_id, member.user_id, member.role, member.membership_status,
                       member.joined_at, member.left_at, member.last_accessed_at,
                       u.username, u.first_name, u.last_name, u.avatar_url
                FROM workspace_members member
                JOIN users u ON u.id = member.user_id
                WHERE member.workspace_id = ? AND member.membership_status = 'ACTIVE'
                ORDER BY member.joined_at
                LIMIT ?
                """, MemberListRead::map, workspaceId, MemberRepository.LIST_LIMIT);
    }

    public Optional<MemberRepository.MemberRow> findActive(Tx tx, UUID workspaceId, UUID userId) {
        return Jdbc.queryOne(tx, """
                SELECT member.id, member.workspace_id, member.user_id, member.role, member.membership_status,
                       member.joined_at, member.left_at, member.last_accessed_at,
                       u.username, u.first_name, u.last_name, u.avatar_url
                FROM workspace_members member
                JOIN users u ON u.id = member.user_id
                WHERE member.workspace_id = ? AND member.user_id = ? AND member.membership_status = 'ACTIVE'
                """, MemberListRead::map, workspaceId, userId);
    }

    static MemberRepository.MemberRow map(ResultSet rows) throws SQLException {
        return new MemberRepository.MemberRow(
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
}
