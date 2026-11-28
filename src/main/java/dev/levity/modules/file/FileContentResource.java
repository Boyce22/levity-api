package dev.levity.modules.file;

import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/** Signed download. Public route: the signature is the credential (see EdgeFilters.isPublic). */
@RunOnVirtualThread
@Path("/files")
public class FileContentResource {
    private final FileCommands files;

    @Inject
    public FileContentResource(FileCommands files) {
        this.files = files;
    }

    @GET
    @Path("/content")
    public Response content(@QueryParam("key") String key, @QueryParam("exp") String expires, @QueryParam("sig") String signature) {
        byte[] bytes = files.readSigned(key, expires, signature);
        return Response.ok(bytes).type(MediaType.APPLICATION_OCTET_STREAM).build();
    }
}
