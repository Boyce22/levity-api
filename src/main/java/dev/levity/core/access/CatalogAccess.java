package dev.levity.core.access;

import dev.levity.core.Tx;

import java.util.UUID;

public interface CatalogAccess {
    UUID mediumPriorityId(Tx tx, UUID workspaceId);

    void assertPriority(Tx tx, UUID workspaceId, UUID priorityId);

    void assertTag(Tx tx, UUID workspaceId, UUID tagId);
}
