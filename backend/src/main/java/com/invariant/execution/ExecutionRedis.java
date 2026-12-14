package com.invariant.execution;

import static com.invariant.execution.ExecutionStore.JSON;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import com.invariant.api.ApiError;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

@Component
class ExecutionRedis {
    private static final int WINDOW_SECONDS = 10;
    private static final int REDIS_POLLS = 60;
    private static final int SQL_POLLS = 24;
    private static final Duration TERMINAL_TTL = Duration.ofMinutes(5);
    private static final RedisScript<Long> POLL = RedisScript.of("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end
            return count
            """, Long.class);

    private final ExecutionStore store;
    private final StringRedisTemplate redis;
    private final boolean enabled;
    private final AtomicLong lastFailure = new AtomicLong(Long.MIN_VALUE);

    ExecutionRedis(ExecutionStore store, StringRedisTemplate redis,
                   @Value("${invariant.execution.redis-enabled:false}") boolean enabled) {
        this.store = store;
        this.redis = redis;
        this.enabled = enabled;
    }

    JsonNode terminalProgress(UUID project, UUID run, Supplier<JsonNode> fromDatabase) {
        String key = "invariant:execution:v1:progress:" + project + ":" + run;
        String cached = optional(() -> redis.opsForValue().get(key));
        if (cached != null) {
            try {
                JsonNode progress = JSON.readTree(cached);
                if (progress != null && progress.path("cases").has("total") && progress.path("tasks").has("total")) {
                    return progress;
                }
            } catch (JacksonException ignored) {
                // A malformed cache entry is treated as a miss.
            }
        }
        JsonNode progress = fromDatabase.get();
        optional(() -> {
            redis.opsForValue().set(key, JSON.writeValueAsString(progress), TERMINAL_TTL);
            return Boolean.TRUE;
        });
        return progress;
    }

    void claimPoll(UUID project, UUID agent, OffsetDateTime now) {
        long seconds = now.toEpochSecond();
        long window = seconds / WINDOW_SECONDS;
        String key = "invariant:execution:v1:poll:" + project + ":" + agent + ":" + window;
        Long fastCount = optional(() -> redis.execute(POLL, List.of(key), String.valueOf(2 * WINDOW_SECONDS)));
        // Keep the outage limit shared across API instances. One row per agent is reused in each window.
        boolean allowed = fastCount != null ? fastCount <= REDIS_POLLS : store.jdbc.sql("""
                INSERT INTO invariant.agent_claim_windows AS current (project_id,agent_id,window_start,polls)
                VALUES (:project,:agent,:window,1)
                ON CONFLICT (project_id,agent_id) DO UPDATE SET
                  window_start=excluded.window_start,
                  polls=CASE WHEN current.window_start=excluded.window_start THEN current.polls+1 ELSE 1 END
                WHERE current.window_start < excluded.window_start
                   OR (current.window_start=excluded.window_start AND current.polls < :maximum)
                RETURNING polls
                """).param("project",project).param("agent",agent).param("window",window).param("maximum",SQL_POLLS)
                .query(Integer.class).optional().isPresent();
        if (!allowed) {
            throw ApiError.rateLimited((int) (WINDOW_SECONDS - seconds % WINDOW_SECONDS));
        }
    }

    private <T> T optional(Supplier<T> call) {
        long failure = lastFailure.get();
        if (!enabled || failure != Long.MIN_VALUE && System.nanoTime() - failure < Duration.ofSeconds(5).toNanos()) {
            return null;
        }
        try {
            return call.get();
        } catch (DataAccessException unavailable) {
            lastFailure.set(System.nanoTime());
            return null;
        }
    }
}
