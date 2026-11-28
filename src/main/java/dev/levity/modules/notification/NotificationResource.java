package dev.levity.modules.notification;

import dev.levity.http.CurrentActor;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.UUID;

@RunOnVirtualThread
@Path("/api/notifications")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class NotificationResource {
    private final NotificationCommands notices;
    private final CurrentActor current;

    @Inject
    public NotificationResource(NotificationCommands notices, CurrentActor current) {
        this.notices = notices;
        this.current = current;
    }

    @GET
    public Response list(@QueryParam("read") Boolean read, @QueryParam("cursor") String cursor, @QueryParam("limit") Integer limit) {
        int pageSize = limit == null ? 20 : Math.min(Math.max(limit, 1), 50);
        return Response.ok(notices.list(current.require().id(), read, cursor, pageSize)).build();
    }

    @PATCH
    @Path("/{id}/read")
    public Response read(@PathParam("id") UUID id) {
        notices.markRead(current.require().id(), id);
        return Response.noContent().build();
    }

    @POST
    @Path("/read-all")
    public Response readAll() {
        notices.markAll(current.require().id());
        return Response.noContent().build();
    }
}
