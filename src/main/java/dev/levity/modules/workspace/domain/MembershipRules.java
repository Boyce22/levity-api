package dev.levity.modules.workspace.domain;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;

import java.time.Instant;
import java.util.UUID;

public final class MembershipRules {
    private MembershipRules() {
    }

    public static void ensureCanChangeRole(String actorRole, UUID actorId, UUID memberUserId, String memberRole, String nextRole) {
        if (actorId.equals(memberUserId)) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "OWN_ROLE");
        }
        if ("ADMIN".equals(actorRole) && "OWNER".equals(memberRole)) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "ADMIN_CANNOT_TOUCH_OWNER");
        }
        if ("ADMIN".equals(actorRole) && ("OWNER".equals(nextRole) || "ADMIN".equals(nextRole))) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "ADMIN_CANNOT_PROMOTE");
        }
    }

    /**
     * An invite cannot hand out more than its author could grant through changeRole:
     * an ADMIN invites MEMBERs only; only an OWNER invites ADMIN or OWNER.
     */
    public static void ensureCanInvite(String actorRole, String invitedRole) {
        if ("OWNER".equals(actorRole)) {
            return;
        }
        if ("ADMIN".equals(actorRole) && "MEMBER".equals(invitedRole)) {
            return;
        }
        throw DomainException.reason(ErrorCode.BAD_REQUEST, "ADMIN_CANNOT_PROMOTE");
    }

    public static void ensureCanRemove(String actorRole, UUID actorId, UUID memberUserId, String memberRole) {
        if (actorId.equals(memberUserId)) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "OWN_MEMBERSHIP");
        }
        if ("ADMIN".equals(actorRole) && "OWNER".equals(memberRole)) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "ADMIN_CANNOT_REMOVE_OWNER");
        }
    }

    /** Quota is decided on the row that was just locked. Expired, revoked, or exhausted invites are unusable. */
    public static void ensureStillWithinQuota(int usesAfterIncrement, int maxUses, Instant expiresAt, Instant revokedAt, Instant now) {
        if (revokedAt != null || usesAfterIncrement > maxUses) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "INVITE_UNUSABLE");
        }
        if (expiresAt != null && !expiresAt.isAfter(now)) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "INVITE_UNUSABLE");
        }
    }
}
