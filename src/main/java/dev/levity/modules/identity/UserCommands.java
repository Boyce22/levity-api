package dev.levity.modules.identity;

import dev.levity.core.Clock;
import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Isolation;
import dev.levity.core.UnitOfWork;
import dev.levity.core.access.WorkspaceAccess;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@ApplicationScoped
public class UserCommands {
    private final UserRepository users;
    private final UserSearchRead searchRead;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final WorkspaceAccess workspaces;

    @Inject
    public UserCommands(UserRepository users, UserSearchRead searchRead, UnitOfWork unitOfWork, Clock clock, WorkspaceAccess workspaces) {
        this.users = users;
        this.searchRead = searchRead;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.workspaces = workspaces;
    }

    /** @throws DomainException NOT_FOUND when the token user was deleted. */
    public Profile me(UUID userId) {
        return unitOfWork.run(tx -> profile(users.findLiveById(tx, userId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND))), Isolation.READ_COMMITTED);
    }

    /** @throws DomainException NOT_FOUND when the token user was deleted. CONFLICT when the email is taken. */
    public Profile update(UUID userId, String firstName, String lastName, String avatarUrl, String bio, String email) {
        return unitOfWork.run(tx -> {
            users.findLiveById(tx, userId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND));
            users.updateProfile(tx, userId, firstName, lastName, avatarUrl, bio, email, clock.now());
            return profile(users.findLiveById(tx, userId).orElseThrow(() -> DomainException.of(ErrorCode.NOT_FOUND)));
        }, Isolation.READ_COMMITTED);
    }

    private static Profile profile(UserRepository.UserRow user) {
        return new Profile(user.id(), user.username(), user.firstName(), user.lastName(), user.avatarUrl(), user.bio(),
                user.email(), user.accountStatus(), user.updatedAt(), user.lastLoginAt(), user.createdAt());
    }

    public record Profile(UUID id, String username, String firstName, String lastName, String avatarUrl, String bio,
                          String email, String accountStatus, Instant updatedAt, Instant lastLoginAt, Instant createdAt) {
    }

    public List<UserSearchRead.UserSummary> search(UUID actorId, UUID workspaceId, String search) {
        if (workspaceId == null) {
            return List.of();
        }
        return unitOfWork.run(tx -> {
            users.findLiveById(tx, actorId).orElseThrow(() -> DomainException.of(ErrorCode.UNAUTHORIZED));
            // Only members see a workspace directory; before this any signed-in user could list any workspace.
            workspaces.assertMember(tx, actorId, workspaceId);
            return searchRead.search(tx, workspaceId, search);
        }, Isolation.READ_COMMITTED);
    }
}
