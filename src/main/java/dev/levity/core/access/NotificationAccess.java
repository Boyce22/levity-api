package dev.levity.core.access;

import dev.levity.core.Tx;

import java.util.List;
import java.util.UUID;

public interface NotificationAccess {
    void notifyAll(Tx tx, List<Notice> notices);

    record Notice(UUID userId, UUID actorId, UUID issueId, String type) {
    }
}
