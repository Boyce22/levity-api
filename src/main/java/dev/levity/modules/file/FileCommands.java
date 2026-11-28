package dev.levity.modules.file;

import dev.levity.core.Clock;
import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Isolation;
import dev.levity.core.UnitOfWork;
import dev.levity.core.access.ProfileAccess;
import dev.levity.core.access.WorkspaceAccess;
import dev.levity.modules.file.domain.ImageSignature;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;

@ApplicationScoped
public class FileCommands {
    /** Product upload ceiling carried from the previous API. JSON bodies are capped separately at 64 KiB. */
    public static final int MAX_BYTES = 10 * 1024 * 1024;
    public static final Set<String> ALLOWED = Set.of("image/jpeg", "image/png", "image/webp", "image/gif");
    private static final long SIGNED_SECONDS = 900;

    private final UnitOfWork unitOfWork;
    private final WorkspaceAccess workspaces;
    private final ProfileAccess profiles;
    private final Clock clock;
    private final Path root;
    private final byte[] secret;
    private final String publicBase;

    @Inject
    public FileCommands(
            UnitOfWork unitOfWork,
            WorkspaceAccess workspaces,
            ProfileAccess profiles,
            Clock clock,
            @ConfigProperty(name = "levity.storage.dir") String directory,
            @ConfigProperty(name = "levity.storage.secret") String secret,
            @ConfigProperty(name = "levity.http.public-base") String publicBase
    ) {
        this.unitOfWork = unitOfWork;
        this.workspaces = workspaces;
        this.profiles = profiles;
        this.clock = clock;
        this.root = Path.of(directory);
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.publicBase = publicBase;
    }

    public Stored uploadAttachment(UUID userId, UUID workspaceId, String declaredMime, byte[] bytes) {
        String mime = ensureImage(declaredMime, bytes);
        String key = workspaceId + "/attachments/" + userId + "_" + UUID.randomUUID() + extension(mime);
        unitOfWork.run(tx -> {
            workspaces.assertMember(tx, userId, workspaceId);
            return null;
        }, Isolation.READ_COMMITTED);
        write(key, bytes);
        return new Stored(sign(key), key);
    }

    public Stored uploadAvatar(UUID userId, String declaredMime, byte[] bytes) {
        String mime = ensureImage(declaredMime, bytes);
        String key = "avatars/" + userId + extension(mime);
        write(key, bytes);
        unitOfWork.run(tx -> {
            profiles.setAvatarKey(tx, userId, key);
            return null;
        }, Isolation.READ_COMMITTED);
        return new Stored(sign(key), key);
    }

    public byte[] readSigned(String key, String expires, String signature) {
        if (!safeKey(key) || expires == null || signature == null) {
            throw DomainException.of(ErrorCode.FORBIDDEN);
        }
        // Constant time: String.equals stops at the first different char and leaks how much of a guess was right.
        byte[] expected = sign(key, expires).getBytes(StandardCharsets.US_ASCII);
        if (!java.security.MessageDigest.isEqual(expected, signature.getBytes(StandardCharsets.US_ASCII))) {
            throw DomainException.of(ErrorCode.FORBIDDEN);
        }
        try {
            Instant.parse(expires);
        } catch (java.time.format.DateTimeParseException ex) {
            throw DomainException.of(ErrorCode.FORBIDDEN);
        }
        if (Instant.parse(expires).isBefore(clock.now())) {
            throw DomainException.of(ErrorCode.FORBIDDEN);
        }
        try {
            return Files.readAllBytes(resolve(key));
        } catch (java.io.IOException ex) {
            throw DomainException.of(ErrorCode.NOT_FOUND);
        }
    }

    /**
     * Returns the type read from the bytes. The declared Content-Type must be an allowed image and match it,
     * so a script or HTML page renamed to image/png is refused instead of stored.
     */
    private String ensureImage(String declaredMime, byte[] bytes) {
        if (!ALLOWED.contains(declaredMime) || bytes.length == 0 || bytes.length > MAX_BYTES) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "FILE");
        }
        String detected = ImageSignature.detect(bytes).orElseThrow(() -> DomainException.reason(ErrorCode.BAD_REQUEST, "FILE_TYPE"));
        if (!detected.equals(declaredMime)) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "FILE_TYPE");
        }
        return detected;
    }

    private void write(String key, byte[] bytes) {
        try {
            Path target = resolve(key);
            Files.createDirectories(target.getParent());
            Files.write(target, bytes);
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private Path resolve(String key) {
        if (!safeKey(key)) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "FILE_KEY");
        }
        Path target = root.resolve(key).normalize();
        if (!target.startsWith(root.normalize())) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "FILE_KEY");
        }
        return target;
    }

    private String sign(String key) {
        String expires = clock.now().plusSeconds(SIGNED_SECONDS).toString();
        return publicBase + "/files/content?key=" + key + "&exp=" + expires + "&sig=" + sign(key, expires);
    }

    private String sign(String key, String expires) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] digest = mac.doFinal((key + "." + expires).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static boolean safeKey(String key) {
        return key != null && key.matches("[A-Za-z0-9_./-]+") && !key.contains("..");
    }

    private static String extension(String mime) {
        return switch (mime) {
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            case "image/gif" -> ".gif";
            default -> ".bin";
        };
    }

    public record Stored(String url, String publicId) {
    }
}
