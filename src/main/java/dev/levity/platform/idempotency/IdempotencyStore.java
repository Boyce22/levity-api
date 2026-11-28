package dev.levity.platform.idempotency;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Tx;
import dev.levity.db.Jdbc;
import jakarta.enterprise.context.ApplicationScoped;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class IdempotencyStore {
    /** Header value ceiling. Longer keys are rejected so the receipt index stays bounded. */
    public static final int MAX_KEY_LENGTH = 128;
    /** Receipts outlive a client retry storm and are then deleted by the leader job. */
    public static final Duration RETENTION = Duration.ofHours(24);
    /** One batch leaves pool connections for HTTP. The job does not scan the whole table. */
    public static final int PURGE_BATCH = 200;

    public Optional<Receipt> find(Tx tx, UUID actorId, String key) {
        return Jdbc.queryOne(tx, """
                SELECT request_hash, status_code, response_body
                FROM idempotency_receipts
                WHERE actor_id = ? AND idempotency_key = ?
                """, (rows) -> new Receipt(
                rows.getString(1),
                rows.getInt(2),
                rows.getString(3)
        ), actorId, key);
    }

    public void save(Tx tx, UUID actorId, String key, String requestHash, int statusCode, String responseBody, Instant now) {
        if (key.length() > MAX_KEY_LENGTH) {
            throw DomainException.reason(ErrorCode.BAD_REQUEST, "IDEMPOTENCY_KEY");
        }
        Instant expiresAt = now.plus(RETENTION);
        Jdbc.update(tx, """
                INSERT INTO idempotency_receipts
                  (actor_id, idempotency_key, request_hash, status_code, response_body, expires_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, actorId, key, requestHash, statusCode, responseBody, OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC));
    }

    /**
     * Keyset delete. Cursor is (expires_at, actor_id, key). SKIP LOCKED so a request holding the receipt
     * is left for the next tick instead of blocking the job.
     */
    public int purge(Tx tx, Instant now, String cursorExpires, UUID cursorActor, String cursorKey) {
        String expires = cursorExpires == null ? "1970-01-01T00:00:00Z" : cursorExpires;
        UUID actor = cursorActor == null ? new UUID(0L, 0L) : cursorActor;
        String key = cursorKey == null ? "" : cursorKey;
        List<Integer> deleted = Jdbc.updateReturning(tx, """
                DELETE FROM idempotency_receipts
                WHERE (actor_id, idempotency_key) IN (
                  SELECT actor_id, idempotency_key
                  FROM idempotency_receipts
                  WHERE expires_at <= ?
                    AND (expires_at, actor_id, idempotency_key) > (?::timestamptz, ?, ?)
                  ORDER BY expires_at, actor_id, idempotency_key
                  LIMIT ?
                  FOR UPDATE SKIP LOCKED
                )
                RETURNING 1
                """, (rows) -> 1, OffsetDateTime.ofInstant(now, ZoneOffset.UTC), OffsetDateTime.parse(expires), actor, key, PURGE_BATCH);
        return deleted.size();
    }

    public static String hash(String canonical) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public record Receipt(String requestHash, int statusCode, String responseBody) {
    }
}
