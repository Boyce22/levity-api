package dev.levity.modules.notification;

import dev.levity.core.Tx;
import dev.levity.core.access.NotificationAccess;
import dev.levity.db.Jdbc;
import jakarta.enterprise.context.ApplicationScoped;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class NotificationRepository implements NotificationAccess {
    public static final int PAGE_LIMIT = 50;

    @Override
    public void notifyAll(Tx tx, List<Notice> notices) {
        if (notices.isEmpty()) {
            return;
        }
        UUID[] users = new UUID[notices.size()];
        UUID[] actors = new UUID[notices.size()];
        UUID[] issues = new UUID[notices.size()];
        String[] types = new String[notices.size()];
        for (int index = 0; index < notices.size(); index++) {
            Notice notice = notices.get(index);
            users[index] = notice.userId();
            actors[index] = notice.actorId();
            issues[index] = notice.issueId();
            types[index] = notice.type();
        }
        Jdbc.update(tx, """
                INSERT INTO notifications (id, user_id, actor_id, issue_id, type)
                SELECT gen_random_uuid(), user_id, actor_id, issue_id, type::notifications_type_enum
                FROM unnest(?::uuid[], ?::uuid[], ?::uuid[], ?::varchar[]) AS n(user_id, actor_id, issue_id, type)
                """, (Object) users, (Object) actors, (Object) issues, types);
    }

    public List<NoticeRow> page(Tx tx, UUID userId, Boolean read, String cursor, int limit) {
        return Jdbc.query(tx, """
                SELECT id, user_id, actor_id, issue_id, type, read, created_at,
                       count(*) OVER () AS page_total
                FROM notifications
                WHERE user_id = ?
                  AND (?::boolean IS NULL OR read = ?)
                  AND (?::timestamptz IS NULL OR created_at < ?::timestamptz)
                ORDER BY created_at DESC
                LIMIT ?
                """, (rows) -> new NoticeRow(
                rows.getObject(1, UUID.class), rows.getObject(2, UUID.class), (UUID) rows.getObject(3),
                (UUID) rows.getObject(4), rows.getString(5), rows.getBoolean(6),
                Jdbc.instant(rows, 7), rows.getInt(8)
        ), userId, read, read, cursor == null ? null : java.sql.Timestamp.from(java.time.Instant.parse(cursor)),
                cursor == null ? null : java.sql.Timestamp.from(java.time.Instant.parse(cursor)), limit);
    }

    public void markRead(Tx tx, UUID userId, UUID noticeId) {
        Jdbc.update(tx, "UPDATE notifications SET read = true WHERE id = ? AND user_id = ?", noticeId, userId);
    }

    public void markAllRead(Tx tx, UUID userId) {
        Jdbc.update(tx, "UPDATE notifications SET read = true WHERE user_id = ? AND read = false", userId);
    }

    public record NoticeRow(UUID id, UUID userId, UUID actorId, UUID issueId, String type, boolean read, Instant createdAt, int pageTotal) {
    }
}
