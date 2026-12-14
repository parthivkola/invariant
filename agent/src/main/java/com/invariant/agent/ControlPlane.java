package com.invariant.agent;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import tools.jackson.databind.JsonNode;

final class ControlPlane implements AutoCloseable {
    private final URI api;
    private final String credential;
    private final HttpClient http;

    ControlPlane(String address, String credential) {
        URI base = URI.create(address);
        if (!"https".equals(base.getScheme()) || base.getHost() == null || base.getUserInfo() != null
                || base.getRawQuery() != null || base.getFragment() != null
                || !java.util.Set.of("","/").contains(base.getPath())
                || credential == null || !credential.matches("[A-Za-z0-9_-]{43}")) {
            throw new IllegalArgumentException();
        }
        api = URI.create("https://" + base.getRawAuthority() + "/api/v1");
        this.credential = credential;
        // Use the normal JVM trust store and hostname verification for the credential-bearing connection.
        http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY).connectTimeout(Duration.ofSeconds(5)).build();
    }

    String authority() {
        return api.toString();
    }

    Reply post(String route, JsonNode payload, String key) throws IOException, InterruptedException {
        var builder = HttpRequest.newBuilder(URI.create(api + route))
                .timeout(Duration.ofSeconds(8)).header("Authorization","Bearer " + credential)
                .header("Content-Type","application/json").header("X-Agent-Protocol-Version","1")
                .POST(HttpRequest.BodyPublishers.ofString(AgentJson.MAPPER.writeValueAsString(payload)));
        if (key != null) {
            builder.header("Idempotency-Key",key);
        }
        var buffer = new ByteArrayOutputStream();
        Instant started = Instant.now();
        var pending = http.sendAsync(builder.build(), info -> HttpResponse.BodySubscribers.ofByteArrayConsumer(chunk -> {
            chunk.ifPresent(bytes -> {
                if (buffer.size() + bytes.length > 2 * AgentJson.MAX_BODY + 8192) {
                    throw new IllegalArgumentException();
                }
                buffer.writeBytes(bytes);
            });
        }));
        try {
            var result = pending.get(8, TimeUnit.SECONDS);
            long retrySeconds = result.headers().firstValue("Retry-After")
                    .filter(value -> value.matches("[0-9]{1,5}")).map(Long::parseLong).orElse(0L);
            return new Reply(result.statusCode(),AgentJson.MAPPER.readTree(buffer.toByteArray()),started,retrySeconds);
        } catch (ExecutionException | TimeoutException | RuntimeException error) {
            throw new IOException("Control-plane request failed.");
        } finally {
            pending.cancel(true);
        }
    }

    record Reply(int status, JsonNode body, Instant started, long retrySeconds) {
        boolean retryable() { return status == 429 || status >= 500; }
    }

    @Override
    public void close() {
        http.shutdownNow();
    }
}
