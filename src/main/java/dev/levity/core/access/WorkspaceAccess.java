package dev.levity.core.access;

import dev.levity.core.Tx;

import java.util.UUID;

public interface WorkspaceAccess {
    void assertMember(Tx tx, UUID userId, UUID workspaceId);

    void assertManager(Tx tx, UUID userId, UUID workspaceId);

    void assertOwner(Tx tx, UUID userId, UUID workspaceId);
}
