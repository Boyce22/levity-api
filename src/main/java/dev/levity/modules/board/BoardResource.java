package dev.levity.modules.board;

import dev.levity.http.CurrentActor;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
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
@Path("/api/boards")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class BoardResource {
    private final IssueCommands issues;
    private final CurrentActor current;

    @Inject
    public BoardResource(IssueCommands issues, CurrentActor current) {
        this.issues = issues;
        this.current = current;
    }

    @GET
    @Path("/{boardId}")
    public Response load(@PathParam("boardId") UUID boardId) {
        return Response.ok(issues.load(current.require().id(), boardId)).build();
    }

    @POST
    @Path("/{boardId}/issues")
    public Response create(@PathParam("boardId") UUID boardId, @Valid CreateIssue body) {
        double position = body.position() == null ? 0 : body.position();
        return Response.status(201).entity(issues.create(current.require().id(), boardId, body.content(), body.columnId(), position,
                body.description(), body.priorityId(), body.tagId(), body.assigneeId(), body.storyPoints(), body.estimatedHours())).build();
    }

    @PATCH
    @Path("/{boardId}/issues/positions")
    public Response positions(@PathParam("boardId") UUID boardId, @Valid List<MoveBody> body) {
        List<IssueCommands.Move> moves = body.stream()
                .map(move -> new IssueCommands.Move(move.id(), move.position(), move.columnId()))
                .toList();
        issues.move(current.require().id(), boardId, moves);
        return Response.noContent().build();
    }

    @DELETE
    @Path("/{boardId}/issues/{issueId}")
    public Response delete(@PathParam("boardId") UUID boardId, @PathParam("issueId") UUID issueId) {
        issues.delete(current.require().id(), boardId, issueId);
        return Response.noContent().build();
    }

    @GET
    @Path("/{boardId}/issues/{issueId}/history")
    public Response history(@PathParam("boardId") UUID boardId, @PathParam("issueId") UUID issueId) {
        return Response.ok(issues.history(current.require().id(), boardId, issueId)).build();
    }

    public record CreateIssue(
            @NotBlank @Size(max = 500) String content,
            @NotNull UUID columnId,
            Double position,
            @Size(max = 10000) String description,
            UUID priorityId,
            UUID tagId,
            UUID assigneeId,
            Integer storyPoints,
            Double estimatedHours
    ) {
    }

    public record MoveBody(@NotNull UUID id, double position, UUID columnId) {
    }
}
