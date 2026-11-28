package dev.levity.http;

import dev.levity.modules.board.BoardResource;
import dev.levity.modules.diagram.DiagramResource;
import dev.levity.modules.file.FileContentResource;
import dev.levity.modules.file.FileResource;
import dev.levity.modules.identity.IdentityResource;
import dev.levity.modules.notification.NotificationResource;
import dev.levity.modules.sprint.SprintResource;
import dev.levity.modules.workspace.WorkspaceResource;
import jakarta.ws.rs.Path;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OpenApiRoutesTest {
    @Test
    void committedSpecMatchesResourcePaths() throws Exception {
        Set<String> fromCode = new TreeSet<>();
        for (Class<?> resource : java.util.List.of(
                ProbeResource.class, IdentityResource.class, WorkspaceResource.class, BoardResource.class,
                SprintResource.class, NotificationResource.class, DiagramResource.class, FileResource.class, FileContentResource.class)) {
            String root = resource.getAnnotation(Path.class).value();
            if (!root.endsWith("/") && !root.equals("/")) {
                // class-level path is the prefix
            }
            boolean anyMethod = false;
            for (Method method : resource.getDeclaredMethods()) {
                if (method.getAnnotation(Path.class) == null && method.getDeclaredAnnotations().length == 0) {
                    continue;
                }
                boolean http = method.isAnnotationPresent(jakarta.ws.rs.GET.class)
                        || method.isAnnotationPresent(jakarta.ws.rs.POST.class)
                        || method.isAnnotationPresent(jakarta.ws.rs.PATCH.class)
                        || method.isAnnotationPresent(jakarta.ws.rs.PUT.class)
                        || method.isAnnotationPresent(jakarta.ws.rs.DELETE.class);
                if (!http) {
                    continue;
                }
                anyMethod = true;
                String leaf = method.getAnnotation(Path.class) == null ? "" : method.getAnnotation(Path.class).value();
                fromCode.add(join(root, leaf));
            }
            if (!anyMethod) {
                fromCode.add(normalize(root));
            }
        }
        Set<String> fromSpec = new TreeSet<>();
        for (String line : java.nio.file.Files.readAllLines(java.nio.file.Path.of("src", "main", "resources", "META-INF", "openapi.yaml"))) {
            if (line.startsWith("  /")) {
                fromSpec.add(line.substring(2, line.length() - 1));
            }
        }
        assertEquals(fromSpec, fromCode);
    }

    private static String join(String root, String leaf) {
        if (leaf.isEmpty()) {
            return normalize(root);
        }
        if (root.endsWith("/") && leaf.startsWith("/")) {
            return normalize(root.substring(0, root.length() - 1) + leaf);
        }
        if (!root.endsWith("/") && !leaf.startsWith("/")) {
            return normalize(root + "/" + leaf);
        }
        return normalize(root + leaf);
    }

    private static String normalize(String path) {
        if (path.length() > 1 && path.endsWith("/")) {
            return path.substring(0, path.length() - 1);
        }
        return path;
    }
}
