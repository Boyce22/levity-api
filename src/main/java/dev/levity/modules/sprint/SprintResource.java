package dev.levity.modules.sprint;

import dev.levity.http.CurrentActor;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.UUID;

@RunOnVirtualThread
@Path("/api/boards/{boardId}/sprints")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class SprintResource {
    private final SprintCommands sprints;
    private final CurrentActor current;

    @Inject
    public SprintResource(SprintCommands sprints, CurrentActor current) {
        this.sprints = sprints;
        this.current = current;
    }

    @GET
    public Response list(@PathParam("boardId") UUID boardId) {
        return Response.ok(sprints.list(current.require().id(), boardId)).build();
    }

    @POST
    public Response create(@PathParam("boardId") UUID boardId, @Valid CreateBody body) {
        return Response.status(201).entity(sprints.create(current.require().id(), boardId, body.name(), body.goal(),
                body.startDate(), body.endDate(), body.trackingMode(), body.capacityPoints())).build();
    }

    @POST
    @Path("/{sprintId}/activate")
    public Response activate(@PathParam("boardId") UUID boardId, @PathParam("sprintId") UUID sprintId) {
        return Response.ok(sprints.activate(current.require().id(), boardId, sprintId)).build();
    }

    @POST
    @Path("/{sprintId}/complete")
    public Response complete(@PathParam("boardId") UUID boardId, @PathParam("sprintId") UUID sprintId, CompleteBody body) {
        UUID carry = body == null ? null : body.toSprintId();
        return Response.ok(sprints.complete(current.require().id(), boardId, sprintId, carry)).build();
    }

    @DELETE
    @Path("/{sprintId}")
    public Response delete(@PathParam("boardId") UUID boardId, @PathParam("sprintId") UUID sprintId) {
        sprints.delete(current.require().id(), boardId, sprintId);
        return Response.noContent().build();
    }

    @POST
    @Path("/{sprintId}/issues")
    public Response addIssue(@PathParam("boardId") UUID boardId, @PathParam("sprintId") UUID sprintId, @Valid AddBody body) {
        int position = body.position() == null ? 0 : body.position();
        sprints.addIssue(current.require().id(), boardId, sprintId, body.issueId(), position);
        return Response.status(201).build();
    }

    public record CreateBody(
            @NotBlank String name,
            String goal,
            @NotBlank String startDate,
            @NotBlank String endDate,
            @NotBlank @Pattern(regexp = "POINTS|COUNT|HOURS") String trackingMode,
            Double capacityPoints
    ) {
    }

    public record CompleteBody(UUID toSprintId) {
    }

    public record AddBody(@NotNull UUID issueId, Integer position) {
    }
}
