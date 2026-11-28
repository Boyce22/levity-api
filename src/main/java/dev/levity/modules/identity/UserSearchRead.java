package dev.levity.modules.identity;

import dev.levity.core.Tx;
import dev.levity.db.Jdbc;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.List;
import java.util.UUID;

/** Read model: users joined to workspace_members. Does not write or lock that table. */
@ApplicationScoped
public class UserSearchRead {
    /**
     * Driven by the workspace membership index. Cost grows with that workspace and stops at the limit.
     * The ILIKE is applied after the membership filter, not as a scan of every user.
     */
    public List<UserSummary> search(Tx tx, UUID workspaceId, String search) {
        String term = search == null ? "" : search;
        return Jdbc.query(tx, """
                SELECT u.id, u.username, u.first_name, u.last_name, u.avatar_url
                FROM workspace_members member
                JOIN users u ON u.id = member.user_id
                WHERE member.workspace_id = ?
                  AND member.membership_status = 'ACTIVE'
                  AND u.deleted_at IS NULL
                  AND (? = '' OR u.username ILIKE ('%' || ? || '%') OR COALESCE(u.first_name, '') ILIKE ('%' || ? || '%'))
                ORDER BY u.username
                LIMIT ?
                """, (rows) -> new UserSummary(
                rows.getObject(1, UUID.class),
                rows.getString(2),
                rows.getString(3),
                rows.getString(4),
                rows.getString(5)
        ), workspaceId, term, term, term, UserRepository.SEARCH_LIMIT);
    }

    public record UserSummary(UUID id, String username, String firstName, String lastName, String avatarUrl) {
    }
}
