package dev.levity.modules.file;

import dev.levity.http.CurrentActor;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.resteasy.reactive.RestForm;
import org.jboss.resteasy.reactive.multipart.FileUpload;

import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;

/**
 * Class path must not be "/": ProbeResource already owns it, and JAX-RS picks the class by its path
 * before looking at methods, so a second "/" class never matches. The signed download lives in FileContentResource.
 */
@RunOnVirtualThread
@Path("/api/files")
public class FileResource {
    private final FileCommands files;
    private final CurrentActor current;

    @Inject
    public FileResource(FileCommands files, CurrentActor current) {
        this.files = files;
        this.current = current;
    }

    @POST
    @Path("/attachments")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response attachment(@RestForm("workspace_id") String workspaceId, @RestForm("file") FileUpload upload) throws IOException {
        byte[] bytes = Files.readAllBytes(upload.uploadedFile());
        return Response.status(201).entity(files.uploadAttachment(current.require().id(), UUID.fromString(workspaceId), upload.contentType(), bytes)).build();
    }

    @POST
    @Path("/avatar")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response avatar(@RestForm("file") FileUpload upload) throws IOException {
        byte[] bytes = Files.readAllBytes(upload.uploadedFile());
        return Response.status(201).entity(files.uploadAvatar(current.require().id(), upload.contentType(), bytes)).build();
    }
}
