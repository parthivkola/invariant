package com.invariant.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.simple.JdbcClient;

@Component
public class Pagination {
    private final byte[] secret = new SecureRandom().generateSeed(32);

    public record Position(OffsetDateTime createdAt, UUID id) {}
    public record Window(Position highWater, Position after) {}
    public record Page<T>(List<T> items, String nextCursor) {}

    public int limit(String value) {
        if (value == null) {
            return 25;
        }
        try {
            int limit = Integer.parseInt(value);
            if (limit >= 1 && limit <= 100) {
                return limit;
            }
        } catch (NumberFormatException ignored) {
            // The same response covers malformed and out-of-range limits.
        }
        throw new ApiError(400, "MALFORMED_REQUEST", "Limit must be an integer from 1 to 100.");
    }

    public Window decode(String cursor, String scope) {
        if (cursor == null) {
            return null;
        }
        try {
            if (cursor.length() > 512) {
                throw new IllegalArgumentException();
            }
            String[] pieces = cursor.split("\\.", -1);
            if (pieces.length != 2 || !MessageDigest.isEqual(
                    Base64.getUrlDecoder().decode(pieces[1]), signature(scope, pieces[0]))) {
                throw new IllegalArgumentException();
            }
            String[] tuple = new String(Base64.getUrlDecoder().decode(pieces[0]), StandardCharsets.UTF_8).split("/");
            return new Window(new Position(OffsetDateTime.parse(tuple[0]), UUID.fromString(tuple[1])),
                    new Position(OffsetDateTime.parse(tuple[2]), UUID.fromString(tuple[3])));
        } catch (IllegalArgumentException | DateTimeParseException error) {
            throw new ApiError(400, "INVALID_CURSOR", "Start pagination again with the first page.");
        }
    }

    public <T> Page<T> page(List<T> rows, int limit, Window window, String scope, Function<T, Position> position) {
        if (rows.size() <= limit) {
            return new Page<>(rows, null);
        }
        List<T> visible = rows.subList(0, limit);
        Position first = window == null ? position.apply(visible.getFirst()) : window.highWater();
        Position last = position.apply(visible.getLast());
        String tuple = first.createdAt() + "/" + first.id() + "/" + last.createdAt() + "/" + last.id();
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String payload = encoder.encodeToString(tuple.getBytes(StandardCharsets.UTF_8));
        return new Page<>(visible, payload + "." + encoder.encodeToString(signature(scope, payload)));
    }

    public static String conditions(Window window, String alias, String prefix) {
        if (window == null) {
            return "";
        }
        String tuple = "(" + alias + ".created_at, " + alias + ".id)";
        return prefix + tuple + " <= (:highTime, :highId) AND " + tuple + " < (:afterTime, :afterId) ";
    }

    public static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec query, Window window) {
        if (window != null) {
            query.param("highTime", window.highWater().createdAt()).param("highId", window.highWater().id())
                    .param("afterTime", window.after().createdAt()).param("afterId", window.after().id());
        }
        return query;
    }

    private byte[] signature(String scope, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            // Bind the cursor to this session and collection without exposing the session identifier.
            return mac.doFinal((scope + "\n" + payload).getBytes(StandardCharsets.UTF_8));
        } catch (java.security.GeneralSecurityException error) {
            throw new IllegalStateException(error);
        }
    }
}
