package dev.levity.modules.identity;

import dev.levity.http.CurrentActor;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.openapi.annotations.security.SecurityRequirement;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

import java.util.UUID;

@RunOnVirtualThread
@Path("/api")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Tag(name = "Identity")
public class IdentityResource {
    private final AuthCommands auth;
    private final UserCommands users;
    private final CurrentActor current;

    @Inject
    public IdentityResource(AuthCommands auth, UserCommands users, CurrentActor current) {
        this.auth = auth;
        this.users = users;
        this.current = current;
    }

    @POST
    @Path("/auth/login")
    @SecurityRequirement(name = "none")
    public AuthCommands.AuthView login(@Valid LoginBody body) {
        return auth.login(body.username(), body.password());
    }

    @POST
    @Path("/auth/register")
    public Response register(@Valid RegisterBody body) {
        return Response.status(201).entity(auth.register(body.username(), body.password(), body.email())).build();
    }

    @GET
    @Path("/users/me")
    public UserCommands.Profile me() {
        return users.me(current.require().id());
    }

    @PATCH
    @Path("/users/me")
    public UserCommands.Profile patch(@Valid UpdateBody body) {
        return users.update(current.require().id(), body.firstName(), body.lastName(), body.avatarUrl(), body.bio(), body.email());
    }

    @GET
    @Path("/users")
    public java.util.List<UserSearchRead.UserSummary> search(@QueryParam("workspace_id") UUID workspaceId, @QueryParam("search") String search) {
        return users.search(current.require().id(), workspaceId, search);
    }

    public record LoginBody(@NotBlank @Size(min = 3, max = 30) String username, @NotBlank @Size(min = 5, max = 200) String password) {
    }

    public record RegisterBody(
            @NotBlank @Size(min = 3, max = 30) String username,
            @NotBlank @Size(min = 5, max = 200) String password,
            @Email String email
    ) {
    }

    public record UpdateBody(
            @Size(max = 50) String firstName,
            @Size(max = 50) String lastName,
            @Size(max = 500) String avatarUrl,
            @Size(max = 500) String bio,
            @Email String email
    ) {
    }
}
