package dev.levity.modules.identity;

import dev.levity.core.Tx;
import dev.levity.core.access.IdentityLookup;
import dev.levity.db.Jdbc;
import jakarta.enterprise.context.ApplicationScoped;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class UserRepository {
    /** A workspace member picker is one screen, not a scan of every user. */
    public static final int SEARCH_LIMIT = 20;
    /** One person does not own an unbounded number of workspaces on the home screen. */
    public static final int WORKSPACE_LIMIT = 100;

    public Optional<UserRow> findLiveByUsername(Tx tx, String username) {
        return Jdbc.queryOne(tx, """
                SELECT id, username, password, email, first_name, last_name, avatar_url, bio,
                       account_status, updated_at, last_login_at, created_at
                FROM users
                WHERE username = ? AND deleted_at IS NULL
                """, UserRepository::map, username);
    }

    public Optional<UserRow> findLiveById(Tx tx, UUID userId) {
        return Jdbc.queryOne(tx, """
                SELECT id, username, password, email, first_name, last_name, avatar_url, bio,
                       account_status, updated_at, last_login_at, created_at
                FROM users
                WHERE id = ? AND deleted_at IS NULL
                """, UserRepository::map, userId);
    }

    public void insert(Tx tx, UUID userId, String username, String passwordHash, String email, String avatarUrl, Instant now) {
        Timestamp stamp = Timestamp.from(now);
        Jdbc.update(tx, """
                INSERT INTO users (id, username, password, email, avatar_url, account_status, updated_at, created_at, last_login_at)
                VALUES (?, ?, ?, ?, ?, 'ACTIVE', ?, ?, ?)
                """, userId, username, passwordHash, email, avatarUrl, stamp, stamp, stamp);
    }

    public void touchLastLogin(Tx tx, UUID userId, Instant now) {
        Jdbc.update(tx, "UPDATE users SET last_login_at = ? WHERE id = ?", Timestamp.from(now), userId);
    }

    public void updateProfile(Tx tx, UUID userId, String firstName, String lastName, String avatarUrl, String bio, String email, Instant now) {
        Jdbc.update(tx, """
                UPDATE users
                SET first_name = COALESCE(?, first_name),
                    last_name = COALESCE(?, last_name),
                    avatar_url = COALESCE(?, avatar_url),
                    bio = COALESCE(?, bio),
                    email = COALESCE(?, email),
                    updated_at = ?
                WHERE id = ? AND deleted_at IS NULL
                """, firstName, lastName, avatarUrl, bio, email, Timestamp.from(now), userId);
    }

    public void setAvatarKey(Tx tx, UUID userId, String key) {
        Jdbc.update(tx, "UPDATE users SET avatar_url = ?, updated_at = now() WHERE id = ? AND deleted_at IS NULL", key, userId);
    }

    public List<IdentityLookup.NamedUser> liveByUsernames(Tx tx, List<String> usernames) {
        if (usernames.isEmpty()) {
            return List.of();
        }
        return Jdbc.query(tx, """
                SELECT id, username
                FROM users
                WHERE deleted_at IS NULL AND username = ANY (?)
                LIMIT ?
                """, (rows) -> new IdentityLookup.NamedUser(rows.getObject(1, UUID.class), rows.getString(2)),
                usernames.toArray(String[]::new), SEARCH_LIMIT);
    }

    public static UserRow map(ResultSet rows) throws SQLException {
        return new UserRow(
                rows.getObject("id", UUID.class),
                rows.getString("username"),
                rows.getString("password"),
                rows.getString("email"),
                rows.getString("first_name"),
                rows.getString("last_name"),
                rows.getString("avatar_url"),
                rows.getString("bio"),
                rows.getString("account_status"),
                Jdbc.instant(rows, "updated_at"),
                Jdbc.instant(rows, "last_login_at"),
                Jdbc.instant(rows, "created_at")
        );
    }

    public record UserRow(
            UUID id,
            String username,
            String passwordHash,
            String email,
            String firstName,
            String lastName,
            String avatarUrl,
            String bio,
            String accountStatus,
            Instant updatedAt,
            Instant lastLoginAt,
            Instant createdAt
    ) {
    }

    }
