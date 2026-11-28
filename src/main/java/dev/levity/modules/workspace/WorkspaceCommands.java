package dev.levity.modules.workspace;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;
import dev.levity.core.Clock;
import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Isolation;
import dev.levity.core.Tx;
import dev.levity.core.UnitOfWork;
import dev.levity.core.access.BoardAccess;
import dev.levity.modules.workspace.domain.MembershipRules;
import dev.levity.platform.idempotency.IdempotencyStore;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class WorkspaceCommands {
    /** A single invite cannot grant more boards than one workspace screen lists. */
    public static final int MAX_GRANTS = 50;

    private final UnitOfWork unitOfWork;
    private final WorkspaceRepository workspaces;
    private final MemberRepository members;
    private final MemberListRead memberList;
    private final InviteRepository invites;
    private final CatalogRepository catalog;
    private final BoardAccess boards;
    private final Clock clock;
    private final IdempotencyStore idempotency;
    private final JsonMapper mapper;

    @Inject
    public WorkspaceCommands(
            UnitOfWork unitOfWork,
            WorkspaceRepository workspaces,
            MemberRepository members,
            MemberListRead memberList,
            InviteRepository invites,
            CatalogRepository catalog,
            BoardAccess boards,
            Clock clock,
            IdempotencyStore idempotency,
            JsonMapper mapper
    ) {
        this.unitOfWork = unitOfWork;
        this.workspaces = workspaces;
        this.members = members;
        this.memberList = memberList;
        this.invites = invites;
        this.catalog = catalog;
        this.boards = boards;
        this.clock = clock;
        this.idempotency = idempotency;
        this.mapper = mapper;
    }

    public List<WorkspaceRepository.WorkspaceRow> list(UUID userId) {
        return unitOfWork.run(tx -> workspaces.listForUser(tx, userId), Isolation.READ_COMMITTED);
    }

    /**
     * Effect order matches the previous API: workspace, owner membership, system priorities, default board.
     * @throws DomainException none on the happy path. Unique names are not required.
     */
    public WorkspaceRepository.WorkspaceRow create(UUID userId, String name) {
        return unitOfWork.run(tx -> {
            UUID workspaceId = UUID.randomUUID();
            Instant now = clock.now();
            workspaces.insert(tx, workspaceId, name, userId, now);
            members.upsertActive(tx, workspaceId, userId, "OWNER");
            catalog.seedSystem(tx, workspaceId, userId);
            boards.seed(tx, workspaceId, name, userId, 0);
            return workspaces.listForUser(tx, userId).stream()
                    .filter(row -> row.id().equals(workspaceId))
                    .findFirst()
                    .orElseThrow(() -> DomainException.of(ErrorCode.INTERNAL));
        }, Isolation.READ_COMMITTED);
    }

    /** @throws DomainException FORBIDDEN when the actor is not owner or admin. NOT_FOUND when the workspace is gone. */
    public WorkspaceRepository.WorkspaceRow rename(UUID userId, UUID workspaceId, String name) {
        return unitOfWork.run(tx -> {
            members.requireRole(tx, userId, workspaceId, "OWNER", "ADMIN");
            return workspaces.rename(tx, workspaceId, name, clock.now()).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
        }, Isolation.READ_COMMITTED);
    }

    /** @throws DomainException FORBIDDEN when the actor is not the owner. */
    public void delete(UUID userId, UUID workspaceId) {
        unitOfWork.run(tx -> {
            members.requireRole(tx, userId, workspaceId, "OWNER");
            workspaces.softDelete(tx, workspaceId, clock.now());
            return null;
        }, Isolation.READ_COMMITTED);
    }

    public List<BoardAccess.HomeBoard> boards(UUID userId, UUID workspaceId) {
        return unitOfWork.run(tx -> {
            members.requireRole(tx, userId, workspaceId, "OWNER", "ADMIN", "MEMBER");
            return boards.listForMember(tx, workspaceId, userId);
        }, Isolation.READ_COMMITTED);
    }

    public BoardAccess.HomeBoard createBoard(UUID userId, UUID workspaceId, String name) {
        return unitOfWork.run(tx -> {
            members.requireRole(tx, userId, workspaceId, "OWNER", "ADMIN");
            List<BoardAccess.HomeBoard> existing = boards.listForMember(tx, workspaceId, userId);
            double next = -1;
            for (BoardAccess.HomeBoard board : existing) {
                if (board.position() > next) {
                    next = board.position();
                }
            }
            BoardAccess.BoardSeed seeded = boards.seed(tx, workspaceId, name, userId, next + 1);
            return new BoardAccess.HomeBoard(seeded.id(), workspaceId, name, seeded.position(), "ADMIN");
        }, Isolation.READ_COMMITTED);
    }

    public List<MemberRepository.MemberRow> members(UUID userId, UUID workspaceId) {
        return unitOfWork.run(tx -> {
            members.requireRole(tx, userId, workspaceId, "OWNER", "ADMIN", "MEMBER");
            return memberList.list(tx, workspaceId);
        }, Isolation.READ_COMMITTED);
    }

    /** @throws DomainException BAD_REQUEST OWN_ROLE, ADMIN_CANNOT_TOUCH_OWNER, ADMIN_CANNOT_PROMOTE. */
    public MemberRepository.MemberRow changeRole(UUID actorId, UUID workspaceId, UUID memberUserId, String nextRole) {
        return unitOfWork.run(tx -> {
            String actorRole = members.activeRole(tx, actorId, workspaceId).orElseThrow(() -> DomainException.of(ErrorCode.FORBIDDEN));
            if (!"OWNER".equals(actorRole) && !"ADMIN".equals(actorRole)) {
                throw DomainException.of(ErrorCode.FORBIDDEN);
            }
            MemberRepository.MemberRow member = memberList.findActive(tx, workspaceId, memberUserId)
                    .orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
            MembershipRules.ensureCanChangeRole(actorRole, actorId, memberUserId, member.role(), nextRole);
            members.updateRole(tx, workspaceId, memberUserId, nextRole);
            return memberList.findActive(tx, workspaceId, memberUserId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
        }, Isolation.READ_COMMITTED);
    }

    /** @throws DomainException BAD_REQUEST OWN_MEMBERSHIP, ADMIN_CANNOT_REMOVE_OWNER. */
    public void removeMember(UUID actorId, UUID workspaceId, UUID memberUserId) {
        unitOfWork.run(tx -> {
            String actorRole = members.activeRole(tx, actorId, workspaceId).orElseThrow(() -> DomainException.of(ErrorCode.FORBIDDEN));
            if (!"OWNER".equals(actorRole) && !"ADMIN".equals(actorRole)) {
                throw DomainException.of(ErrorCode.FORBIDDEN);
            }
            MemberRepository.MemberRow member = memberList.findActive(tx, workspaceId, memberUserId)
                    .orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
            MembershipRules.ensureCanRemove(actorRole, actorId, memberUserId, member.role());
            Instant now = clock.now();
            members.remove(tx, workspaceId, memberUserId, now);
            boards.revokeInWorkspace(tx, workspaceId, memberUserId, now);
            return null;
        }, Isolation.READ_COMMITTED);
    }

    public InviteView createInvite(UUID userId, UUID workspaceId, int maxUses, Integer expiresInHours, String role, List<BoardGrant> grants) {
        if (grants == null || grants.isEmpty() || grants.size() > MAX_GRANTS) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "BOARD_GRANTS");
        }
        List<InviteRepository.Grant> ordered = new ArrayList<>();
        for (BoardGrant grant : grants) {
            ordered.add(new InviteRepository.Grant(grant.boardId(), grant.boardRole()));
        }
        ordered.sort(Comparator.comparing(InviteRepository.Grant::boardId));
        UUID previous = null;
        for (InviteRepository.Grant grant : ordered) {
            if (grant.boardId().equals(previous)) {
                throw DomainException.reason(ErrorCode.BAD_REQUEST, "DUPLICATE_BOARD");
            }
            previous = grant.boardId();
        }
        return unitOfWork.run(tx -> {
            String actorRole = members.activeRole(tx, userId, workspaceId).orElseThrow(() -> DomainException.of(ErrorCode.FORBIDDEN));
            if (!"OWNER".equals(actorRole) && !"ADMIN".equals(actorRole)) {
                throw DomainException.of(ErrorCode.FORBIDDEN);
            }
            MembershipRules.ensureCanInvite(actorRole, role);
            for (InviteRepository.Grant grant : ordered) {
                UUID owner = boards.workspaceIdOf(tx, grant.boardId());
                if (!workspaceId.equals(owner)) {
                    throw DomainException.reason(ErrorCode.BAD_REQUEST, "BOARD_WORKSPACE");
                }
            }
            Instant expiresAt = expiresInHours == null ? null : clock.now().plusSeconds(expiresInHours * 3600L);
            InviteRepository.InviteRow invite = invites.insert(tx, UUID.randomUUID(), workspaceId, userId, maxUses, role, expiresAt);
            invites.insertGrants(tx, invite.id(), ordered);
            return new InviteView(invite, ordered);
        }, Isolation.READ_COMMITTED);
    }

    public List<InviteView> listInvites(UUID userId, UUID workspaceId) {
        return unitOfWork.run(tx -> {
            members.requireRole(tx, userId, workspaceId, "OWNER", "ADMIN");
            List<InviteRepository.InviteRow> rows = invites.list(tx, workspaceId);
            List<InviteView> views = new ArrayList<>();
            for (InviteRepository.InviteRow invite : rows) {
                views.add(new InviteView(invite, invites.grants(tx, invite.id())));
            }
            return views;
        }, Isolation.READ_COMMITTED);
    }

    /** The workspace in the URL must be the invite's; a mismatch is NOT_FOUND, same as an unknown token. */
    public InviteView inviteByToken(UUID workspaceId, UUID token) {
        return unitOfWork.run(tx -> {
            InviteRepository.InviteRow invite = invites.findByToken(tx, token)
                    .filter(found -> found.workspaceId().equals(workspaceId))
                    .orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
            return new InviteView(invite, invites.grants(tx, invite.id()));
        }, Isolation.READ_COMMITTED);
    }

    /**
     * Lock order: invite row (quota), redemption ledger, workspace membership, then board memberships sorted by board id.
     * @throws DomainException BAD_REQUEST INVITE_UNUSABLE when the invite cannot be consumed.
     * @throws DomainException IDEMPOTENCY_CONFLICT when the key was stored for a different request hash.
     */
    public AcceptResult accept(UUID userId, UUID workspaceId, UUID token, String idempotencyKey, String requestHash) {
        return unitOfWork.run(tx -> acceptInTx(tx, userId, workspaceId, token, idempotencyKey, requestHash), Isolation.READ_COMMITTED);
    }

    private AcceptResult acceptInTx(Tx tx, UUID userId, UUID workspaceId, UUID token, String idempotencyKey, String requestHash) {
        if (idempotencyKey != null) {
            var prior = idempotency.find(tx, userId, idempotencyKey);
            if (prior.isPresent()) {
                if (!prior.get().requestHash().equals(requestHash)) {
                    throw DomainException.of(ErrorCode.IDEMPOTENCY_CONFLICT);
                }
                return new AcceptResult(null, prior.get());
            }
        }
        InviteRepository.InviteRow invite = invites.consume(tx, token).orElseThrow(() -> DomainException.reason(ErrorCode.BAD_REQUEST, "INVITE_UNUSABLE"));
        if (!invite.workspaceId().equals(workspaceId)) {
            // Throwing rolls back the consume above, so the quota is untouched.
            throw DomainException.of(ErrorCode.NOT_FOUND);
        }
        MembershipRules.ensureStillWithinQuota(invite.currentUses(), invite.maxUses(), invite.expiresAt(), invite.revokedAt(), clock.now());
        invites.insertRedemption(tx, invite.id(), userId);
        members.upsertActive(tx, invite.workspaceId(), userId, invite.workspaceRole());
        List<InviteRepository.Grant> grants = invites.grants(tx, invite.id());
        if (grants.isEmpty()) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "BOARD_GRANTS");
        }
        for (InviteRepository.Grant grant : grants) {
            boards.grant(tx, grant.boardId(), userId, grant.boardRole());
        }
        MemberRepository.MemberRow member = memberList.findActive(tx, invite.workspaceId(), userId)
                .orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
        AcceptResult fresh = new AcceptResult(member, null);
        if (idempotencyKey != null) {
            idempotency.save(tx, userId, idempotencyKey, requestHash, 200, write(member), clock.now());
        }
        return fresh;
    }

    public List<CatalogRepository.TagRow> tags(UUID userId, UUID workspaceId) {
        return unitOfWork.run(tx -> {
            members.requireRole(tx, userId, workspaceId, "OWNER", "ADMIN", "MEMBER");
            return catalog.tags(tx, workspaceId);
        }, Isolation.READ_COMMITTED);
    }

    public CatalogRepository.TagRow createTag(UUID userId, UUID workspaceId, String name, String color) {
        return unitOfWork.run(tx -> {
            members.requireRole(tx, userId, workspaceId, "OWNER", "ADMIN");
            UUID tagId = UUID.randomUUID();
            catalog.insertTag(tx, tagId, workspaceId, name, color, userId);
            return catalog.tags(tx, workspaceId).stream().filter(tag -> tag.id().equals(tagId)).findFirst()
                    .orElseThrow(() -> DomainException.of(ErrorCode.INTERNAL));
        }, Isolation.READ_COMMITTED);
    }

    /** @throws DomainException CONFLICT SYSTEM_PRIORITY when the priority was seeded for the workspace. */
    public void deletePriority(UUID userId, UUID workspaceId, UUID priorityId) {
        unitOfWork.run(tx -> {
            members.requireRole(tx, userId, workspaceId, "OWNER", "ADMIN");
            catalog.deletePriority(tx, workspaceId, priorityId);
            return null;
        }, Isolation.READ_COMMITTED);
    }

    public List<CatalogRepository.PriorityRow> priorities(UUID userId, UUID workspaceId) {
        return unitOfWork.run(tx -> {
            members.requireRole(tx, userId, workspaceId, "OWNER", "ADMIN", "MEMBER");
            return catalog.priorities(tx, workspaceId);
        }, Isolation.READ_COMMITTED);
    }

    public void deleteTag(UUID userId, UUID workspaceId, UUID tagId) {
        unitOfWork.run(tx -> {
            members.requireRole(tx, userId, workspaceId, "OWNER", "ADMIN");
            catalog.deleteTag(tx, workspaceId, tagId);
            return null;
        }, Isolation.READ_COMMITTED);
    }

    public CatalogRepository.PriorityRow createPriority(UUID userId, UUID workspaceId, String name, String color, String icon, int position) {
        return unitOfWork.run(tx -> {
            members.requireRole(tx, userId, workspaceId, "OWNER", "ADMIN");
            UUID priorityId = UUID.randomUUID();
            catalog.insertPriority(tx, priorityId, workspaceId, name, color, icon, position, userId);
            return catalog.priorities(tx, workspaceId).stream().filter(priority -> priority.id().equals(priorityId)).findFirst()
                    .orElseThrow(() -> DomainException.of(ErrorCode.INTERNAL));
        }, Isolation.READ_COMMITTED);
    }

    public void revoke(UUID userId, UUID workspaceId, UUID inviteId) {
        unitOfWork.run(tx -> {
            members.requireRole(tx, userId, workspaceId, "OWNER", "ADMIN");
            invites.revoke(tx, workspaceId, inviteId, clock.now());
            return null;
        }, Isolation.READ_COMMITTED);
    }

    private String write(MemberRepository.MemberRow member) {
        try {
            return mapper.writeValueAsString(member);
        } catch (JacksonException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public record BoardGrant(UUID boardId, String boardRole) {
    }

    public record InviteView(InviteRepository.InviteRow invite, List<InviteRepository.Grant> grants) {
    }

    public record AcceptResult(MemberRepository.MemberRow member, IdempotencyStore.Receipt replay) {
    }
}
