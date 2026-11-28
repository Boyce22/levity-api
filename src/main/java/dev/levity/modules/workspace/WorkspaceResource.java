package dev.levity.modules.workspace;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.http.CurrentActor;
import dev.levity.platform.idempotency.IdempotencyStore;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.List;
import java.util.UUID;

@RunOnVirtualThread
@Path("/api/workspaces")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class WorkspaceResource {
    private final WorkspaceCommands commands;
    private final CurrentActor current;

    @Inject
    public WorkspaceResource(WorkspaceCommands commands, CurrentActor current) {
        this.commands = commands;
        this.current = current;
    }

    @GET
    public Response list() {
        return Response.ok(commands.list(current.require().id())).build();
    }

    @POST
    public Response create(@Valid NameBody body) {
        return Response.status(201).entity(commands.create(current.require().id(), body.name())).build();
    }

    @PATCH
    @Path("/{id}")
    public Response rename(@PathParam("id") UUID id, @Valid NameBody body) {
        return Response.ok(commands.rename(current.require().id(), id, body.name())).build();
    }

    @DELETE
    @Path("/{id}")
    public Response delete(@PathParam("id") UUID id) {
        commands.delete(current.require().id(), id);
        return Response.noContent().build();
    }

    @GET
    @Path("/{id}/boards")
    public Response boards(@PathParam("id") UUID id) {
        return Response.ok(commands.boards(current.require().id(), id)).build();
    }

    @POST
    @Path("/{id}/boards")
    public Response createBoard(@PathParam("id") UUID id, @Valid NameBody body) {
        return Response.status(201).entity(commands.createBoard(current.require().id(), id, body.name())).build();
    }

    @GET
    @Path("/{id}/members")
    public Response members(@PathParam("id") UUID id) {
        return Response.ok(commands.members(current.require().id(), id)).build();
    }

    @PATCH
    @Path("/{id}/members/{memberId}/role")
    public Response role(@PathParam("id") UUID id, @PathParam("memberId") UUID memberId, @Valid RoleBody body) {
        return Response.ok(commands.changeRole(current.require().id(), id, memberId, body.role())).build();
    }

    @DELETE
    @Path("/{id}/members/{memberId}")
    public Response remove(@PathParam("id") UUID id, @PathParam("memberId") UUID memberId) {
        commands.removeMember(current.require().id(), id, memberId);
        return Response.noContent().build();
    }

    @POST
    @Path("/{id}/invites")
    public Response invite(@PathParam("id") UUID id, @Valid InviteBody body) {
        List<WorkspaceCommands.BoardGrant> grants = body.boardGrants().stream()
                .map(grant -> new WorkspaceCommands.BoardGrant(grant.boardId(), grant.boardRole()))
                .toList();
        String role = body.workspaceRole() == null ? "MEMBER" : body.workspaceRole();
        int maxUses = body.maxUses() == null ? 1 : body.maxUses();
        return Response.status(201).entity(commands.createInvite(current.require().id(), id, maxUses, body.expiresInHours(), role, grants)).build();
    }

    @GET
    @Path("/{id}/invites")
    public Response invites(@PathParam("id") UUID id) {
        return Response.ok(commands.listInvites(current.require().id(), id)).build();
    }

    @GET
    @Path("/{id}/invites/{token}")
    public Response invite(@PathParam("id") UUID id, @PathParam("token") UUID token) {
        return Response.ok(commands.inviteByToken(id, token)).build();
    }

    @POST
    @Path("/{id}/invites/{token}/accept")
    public Response accept(@PathParam("id") UUID id, @PathParam("token") UUID token, @HeaderParam("Idempotency-Key") String key) {
        String hash = IdempotencyStore.hash(id + ":" + token);
        WorkspaceCommands.AcceptResult outcome = commands.accept(current.require().id(), id, token, blankToNull(key), hash);
        if (outcome.replay() != null) {
            return Response.status(outcome.replay().statusCode()).entity(outcome.replay().responseBody()).type(MediaType.APPLICATION_JSON).build();
        }
        return Response.ok(outcome.member()).build();
    }

    @DELETE
    @Path("/{id}/invites/{inviteId}")
    public Response revoke(@PathParam("id") UUID id, @PathParam("inviteId") UUID inviteId) {
        commands.revoke(current.require().id(), id, inviteId);
        return Response.noContent().build();
    }

    @GET
    @Path("/{id}/tags")
    public Response tags(@PathParam("id") UUID id) {
        return Response.ok(commands.tags(current.require().id(), id)).build();
    }

    @POST
    @Path("/{id}/tags")
    public Response createTag(@PathParam("id") UUID id, @Valid TagBody body) {
        return Response.status(201).entity(commands.createTag(current.require().id(), id, body.name(), body.color())).build();
    }

    @DELETE
    @Path("/{id}/tags/{tagId}")
    public Response deleteTag(@PathParam("id") UUID id, @PathParam("tagId") UUID tagId) {
        commands.deleteTag(current.require().id(), id, tagId);
        return Response.noContent().build();
    }

    @GET
    @Path("/{id}/priorities")
    public Response priorities(@PathParam("id") UUID id) {
        return Response.ok(commands.priorities(current.require().id(), id)).build();
    }

    @POST
    @Path("/{id}/priorities")
    public Response createPriority(@PathParam("id") UUID id, @Valid PriorityBody body) {
        int position = body.position() == null ? 0 : body.position();
        return Response.status(201).entity(commands.createPriority(current.require().id(), id, body.name(), body.color(), body.icon(), position)).build();
    }

    @DELETE
    @Path("/{id}/priorities/{priorityId}")
    public Response deletePriority(@PathParam("id") UUID id, @PathParam("priorityId") UUID priorityId) {
        commands.deletePriority(current.require().id(), id, priorityId);
        return Response.noContent().build();
    }

    private static String blankToNull(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        if (key.length() > IdempotencyStore.MAX_KEY_LENGTH) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "IDEMPOTENCY_KEY");
        }
        return key;
    }

    public record NameBody(@NotBlank @Size(min = 1, max = 100) String name) {
    }

    public record RoleBody(@NotBlank @Pattern(regexp = "OWNER|ADMIN|MEMBER") String role) {
    }

    public record GrantBody(@NotNull UUID boardId, @NotBlank @Pattern(regexp = "ADMIN|EDITOR|VIEWER") String boardRole) {
    }

    public record InviteBody(
            @Min(1) @Max(100) Integer maxUses,
            @Min(1) @Max(720) Integer expiresInHours,
            @Pattern(regexp = "OWNER|ADMIN|MEMBER") String workspaceRole,
            @NotNull @Size(min = 1, max = 50) List<GrantBody> boardGrants
    ) {
    }

    public record TagBody(@NotBlank @Size(max = 50) String name, @NotBlank @Pattern(regexp = "#[0-9A-Fa-f]{6}") String color) {
    }

    public record PriorityBody(
            @NotBlank @Size(max = 50) String name,
            @NotBlank @Pattern(regexp = "#[0-9A-Fa-f]{6}") String color,
            @NotBlank @Size(max = 10) String icon,
            @Min(0) Integer position
    ) {
    }
}
