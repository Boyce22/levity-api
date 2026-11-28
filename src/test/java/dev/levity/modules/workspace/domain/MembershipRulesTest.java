package dev.levity.modules.workspace.domain;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MembershipRulesTest {
    @Test
    void adminCannotPromoteOrTouchOwner() {
        UUID actor = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        DomainException denied = assertThrows(DomainException.class,
                () -> MembershipRules.ensureCanChangeRole("ADMIN", actor, member, "MEMBER", "ADMIN"));
        assertEquals(ErrorCode.BAD_REQUEST, denied.code());
        assertEquals("ADMIN_CANNOT_PROMOTE", denied.details().get("reason"));
    }

    @Test
    void adminInvitesMembersOnly() {
        MembershipRules.ensureCanInvite("ADMIN", "MEMBER");
        for (String role : new String[] {"ADMIN", "OWNER"}) {
            DomainException denied = assertThrows(DomainException.class, () -> MembershipRules.ensureCanInvite("ADMIN", role));
            assertEquals("ADMIN_CANNOT_PROMOTE", denied.details().get("reason"));
        }
    }

    @Test
    void ownerInvitesAnyRole() {
        MembershipRules.ensureCanInvite("OWNER", "MEMBER");
        MembershipRules.ensureCanInvite("OWNER", "ADMIN");
        MembershipRules.ensureCanInvite("OWNER", "OWNER");
    }

    @Test
    void memberCannotInvite() {
        assertThrows(DomainException.class, () -> MembershipRules.ensureCanInvite("MEMBER", "MEMBER"));
    }

    @Test
    void exhaustedInviteIsUnusable() {
        DomainException denied = assertThrows(DomainException.class,
                () -> MembershipRules.ensureStillWithinQuota(2, 1, null, null, Instant.parse("2026-01-01T00:00:00Z")));
        assertEquals("INVITE_UNUSABLE", denied.details().get("reason"));
    }

    @Test
    void quotaStillOpen() {
        MembershipRules.ensureStillWithinQuota(1, 1, null, null, Instant.parse("2026-01-01T00:00:00Z"));
    }
}
