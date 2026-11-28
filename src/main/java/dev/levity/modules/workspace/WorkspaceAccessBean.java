package dev.levity.modules.workspace;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Tx;
import dev.levity.core.access.CatalogAccess;
import dev.levity.core.access.WorkspaceAccess;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.UUID;

@ApplicationScoped
public final class WorkspaceAccessBean implements WorkspaceAccess, CatalogAccess {
    private final MemberRepository members;
    private final CatalogRepository catalog;

    @Inject
    public WorkspaceAccessBean(MemberRepository members, CatalogRepository catalog) {
        this.members = members;
        this.catalog = catalog;
    }

    @Override
    public void assertMember(Tx tx, UUID userId, UUID workspaceId) {
        members.requireRole(tx, userId, workspaceId, "OWNER", "ADMIN", "MEMBER");
    }

    @Override
    public void assertManager(Tx tx, UUID userId, UUID workspaceId) {
        members.requireRole(tx, userId, workspaceId, "OWNER", "ADMIN");
    }

    @Override
    public void assertOwner(Tx tx, UUID userId, UUID workspaceId) {
        members.requireRole(tx, userId, workspaceId, "OWNER");
    }

    @Override
    public UUID mediumPriorityId(Tx tx, UUID workspaceId) {
        return catalog.systemId(tx, workspaceId, "medium").orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
    }

    @Override
    public void assertPriority(Tx tx, UUID workspaceId, UUID priorityId) {
        if (!catalog.priorityInWorkspace(tx, workspaceId, priorityId)) {
            throw DomainException.of(ErrorCode.BAD_REQUEST);
        }
    }

    @Override
    public void assertTag(Tx tx, UUID workspaceId, UUID tagId) {
        if (!catalog.tagInWorkspace(tx, workspaceId, tagId)) {
            throw DomainException.of(ErrorCode.BAD_REQUEST);
        }
    }
}
