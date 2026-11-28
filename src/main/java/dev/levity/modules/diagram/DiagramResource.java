package dev.levity.modules.diagram;

import tools.jackson.databind.JsonNode;
import dev.levity.http.CurrentActor;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.UUID;

@RunOnVirtualThread
@Path("/api/diagrams")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class DiagramResource {
    private final DiagramCommands diagrams;
    private final CurrentActor current;

    @Inject
    public DiagramResource(DiagramCommands diagrams, CurrentActor current) {
        this.diagrams = diagrams;
        this.current = current;
    }

    @GET
    @Path("/{issueId}")
    public Response load(@PathParam("issueId") UUID issueId) {
        return Response.ok(diagrams.load(current.require().id(), issueId)).build();
    }

    @PUT
    public Response save(JsonNode body) {
        UUID issueId = UUID.fromString(body.path("issue_id").asText());
        JsonNode elements = body.path("data").path("elements");
        int maxPoints = 0;
        for (JsonNode element : elements) {
            maxPoints = Math.max(maxPoints, element.path("points").size());
        }
        diagrams.save(current.require().id(), issueId, body.path("data").toString(), elements.size(), maxPoints);
        return Response.ok().build();
    }

    @DELETE
    @Path("/{issueId}")
    public Response delete(@PathParam("issueId") UUID issueId) {
        diagrams.delete(current.require().id(), issueId);
        return Response.noContent().build();
    }
}
