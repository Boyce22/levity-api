package dev.levity.platform.security;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import dev.levity.core.Actor;
import dev.levity.core.Clock;
import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

@ApplicationScoped
public class AccessTokens {
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final byte[] secret;
    private final Duration ttl;
    private final Duration skew;
    private final Clock clock;
    private final JsonMapper mapper;

    @Inject
    public AccessTokens(
            @ConfigProperty(name = "levity.jwt.secret") String secret,
            @ConfigProperty(name = "levity.jwt.ttl") Duration ttl,
            @ConfigProperty(name = "levity.jwt.skew") Duration skew,
            Clock clock,
            JsonMapper mapper
    ) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.ttl = ttl;
        this.skew = skew;
        this.clock = clock;
        this.mapper = mapper;
    }

    public String sign(Actor actor) {
        Instant issued = clock.now();
        String header = ENCODER.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String payloadJson = "{\"id\":\"" + actor.id() + "\",\"username\":\"" + escape(actor.username())
                + "\",\"iat\":" + issued.getEpochSecond()
                + ",\"exp\":" + issued.plus(ttl).getEpochSecond() + "}";
        String payload = ENCODER.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
        String signingInput = header + "." + payload;
        return signingInput + "." + ENCODER.encodeToString(hmac(signingInput));
    }

    /** Rejects expired, malformed, or badly signed tokens. Clock skew is the configured window, fail closed. */
    public Actor verify(String token) {
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            throw DomainException.of(ErrorCode.UNAUTHORIZED);
        }
        byte[] expected = hmac(parts[0] + "." + parts[1]);
        byte[] actual;
        try {
            actual = DECODER.decode(parts[2]);
        } catch (IllegalArgumentException ex) {
            throw DomainException.of(ErrorCode.UNAUTHORIZED);
        }
        if (!MessageDigestSafe.equal(expected, actual)) {
            throw DomainException.of(ErrorCode.UNAUTHORIZED);
        }
        try {
            JsonNode payload = mapper.readTree(DECODER.decode(parts[1]));
            long expiresAt = payload.path("exp").asLong(0);
            Instant now = clock.now();
            if (expiresAt <= 0 || now.getEpochSecond() > expiresAt + skew.getSeconds()) {
                throw DomainException.of(ErrorCode.UNAUTHORIZED);
            }
            long issuedAt = payload.path("iat").asLong(0);
            if (issuedAt > now.getEpochSecond() + skew.getSeconds()) {
                throw DomainException.of(ErrorCode.UNAUTHORIZED);
            }
            return new Actor(UUID.fromString(payload.path("id").asText()), payload.path("username").asText());
        } catch (DomainException ex) {
            throw ex;
        } catch (Exception ex) {
            throw DomainException.of(ErrorCode.UNAUTHORIZED);
        }
    }

    private byte[] hmac(String signingInput) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw new IllegalStateException("hmac", ex);
        }
    }

    private static String escape(String username) {
        return username.replace("\\", "\\\\").replace("\"", "");
    }
}
