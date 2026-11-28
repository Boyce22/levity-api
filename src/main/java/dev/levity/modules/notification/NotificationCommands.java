package dev.levity.modules.notification;

import dev.levity.core.Isolation;
import dev.levity.core.UnitOfWork;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class NotificationCommands {
    private final NotificationRepository notices;
    private final UnitOfWork unitOfWork;

    @Inject
    public NotificationCommands(NotificationRepository notices, UnitOfWork unitOfWork) {
        this.notices = notices;
        this.unitOfWork = unitOfWork;
    }

    public Page list(UUID userId, Boolean read, String cursor, int limit) {
        List<NotificationRepository.NoticeRow> rows = unitOfWork.run(
                tx -> notices.page(tx, userId, read, cursor, limit), Isolation.READ_COMMITTED);
        List<Item> items = new ArrayList<>();
        int total = 0;
        for (NotificationRepository.NoticeRow notice : rows) {
            total = notice.pageTotal();
            items.add(new Item(notice.id(), notice.userId(), notice.actorId(), notice.issueId(), notice.type(), notice.read(), notice.createdAt()));
        }
        return new Page(items, total, limit);
    }

    public void markRead(UUID userId, UUID noticeId) {
        unitOfWork.run(tx -> {
            notices.markRead(tx, userId, noticeId);
            return null;
        }, Isolation.READ_COMMITTED);
    }

    public void markAll(UUID userId) {
        unitOfWork.run(tx -> {
            notices.markAllRead(tx, userId);
            return null;
        }, Isolation.READ_COMMITTED);
    }

    public record Item(UUID id, UUID userId, UUID actorId, UUID issueId, String type, boolean read, Instant createdAt) {
    }

    public record Page(List<Item> items, int total, int limit) {
    }
}
