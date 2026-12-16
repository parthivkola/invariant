package com.invariant.agent;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

final class AgentWorker {
    private static final String TASKS = "/agents/tasks";
    private static final int JOURNAL_CAP = 2 * AgentJson.MAX_BODY + 8192;
    private static final java.nio.file.attribute.FileAttribute<java.util.Set<java.nio.file.attribute.PosixFilePermission>>
            PRIVATE = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));

    private final ControlPlane cloud;
    private final String environment;
    private final String run;
    private final JsonNode config;
    private final Path journal;
    private final String binding;
    private long heartbeatDue;
    private long pollDelay = 1000;

    AgentWorker(ControlPlane cloud, String environment, String run, JsonNode config, Path journal, String credential) {
        this.cloud = cloud;
        this.environment = UUID.fromString(environment).toString();
        this.run = run == null ? null : UUID.fromString(run).toString();
        this.config = config;
        this.journal = journal.toAbsolutePath().normalize();
        this.binding = sha(cloud.authority() + "\n" + credential + "\n" + this.environment + "\n" + this.run);
    }

    void start(boolean once) throws IOException, InterruptedException {
        Path lockPath = journal.resolveSibling(journal.getFileName() + ".lock");
        try (var file = FileChannel.open(lockPath,java.util.Set.of(StandardOpenOption.CREATE,StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS),PRIVATE); var lock = file.tryLock()) {
            if (lock == null) {
                throw new IllegalArgumentException();
            }
            long retryDelay = 1000;
            do {
                try {
                    JsonNode receipt = step();
                    retryDelay = 1000;
                    if (once) {
                        System.out.println(AgentJson.MAPPER.writeValueAsString(receipt));
                        return;
                    }
                    // A completed lease is a signal to claim again. Keep the server delay for empty polls.
                    if (receipt.path("claimed").asBoolean(true)) {
                        continue;
                    }
                } catch (IOException unavailable) {
                    if (once) {
                        throw unavailable;
                    }
                    long requested = unavailable instanceof RetryLater later ? later.delay : 0;
                    Thread.sleep(Math.max(retryDelay,requested));
                    retryDelay = Math.min(5000,retryDelay * 2);
                }
                Thread.sleep(pollDelay + ThreadLocalRandom.current().nextInt(200));
            } while (!Thread.currentThread().isInterrupted());
        }
    }

    private JsonNode step() throws IOException, InterruptedException {
        if (Files.exists(journal,LinkOption.NOFOLLOW_LINKS)) {
            return submit(readJournal());
        }
        long tick = System.nanoTime();
        if (heartbeatDue == 0 || tick - heartbeatDue >= 0) {
            var heartbeat = envelope();
            var readiness = heartbeat.putArray("readiness").addObject().put("environmentId",environment);
            JsonNode target = config.path("targets").path(environment);
            if (target.path("baseUrl").isTextual()) {
                readiness.put("state","READY");
            } else {
                readiness.put("state","MISCONFIGURED").put("reasonCode","LOCAL_MAPPING_MISSING");
            }
            var response = require(cloud.post("/agents/heartbeat",heartbeat,null),200);
            heartbeatDue = tick + Duration.ofSeconds(response.body().path("heartbeatIntervalSeconds").asInt(15)).toNanos();
        }
        var poll = AgentJson.MAPPER.createObjectNode().put("environmentId",environment).put("capacity",1);
        if (run != null) {
            poll.put("runId",run);
        }
        JsonNode response = require(cloud.post(TASKS + "/claim",poll,null),200).body();
        pollDelay = Math.max(1000,response.path("pollAfterMs").asLong(1000));
        JsonNode task = response.path("tasks").path(0);
        if (task.isMissingNode()) {
            return AgentJson.MAPPER.createObjectNode().put("claimed",false);
        }

        UUID taskId = UUID.fromString(LocalTask.text(task,"taskId"));
        int attempt = LocalTask.number(task,"attemptNumber",1,3);
        long lease = task.path("leaseVersion").asLong();
        if (lease <= 0) {
            throw new IllegalArgumentException();
        }
        var fence = AgentJson.MAPPER.createObjectNode().put("attemptNumber",attempt).put("leaseVersion",lease);
        // Renew immediately before target execution. The target's five-second cap fits within the renewed lease.
        var renewed = cloud.post(TASKS + "/" + taskId + "/heartbeat",fence,null);
        if (renewed.status() == 409) {
            return AgentJson.MAPPER.createObjectNode().put("claimed",false);
        }
        require(renewed,200);
        ObjectNode local = ((ObjectNode) task).deepCopy();
        Instant server = Instant.parse(LocalTask.text(renewed.body(),"serverTime"));
        for (String field : new String[]{"leaseExpiresAt","deadlineAt"}) {
            JsonNode times = field.equals("leaseExpiresAt") ? renewed.body() : task;
            Duration remaining = Duration.between(server,Instant.parse(LocalTask.text(times,field)));
            // Use the start of the renewal request as a conservative local time reference.
            local.put(field,renewed.started().plus(remaining).toString());
        }
        JsonNode result = new LocalExecutor().execute(local,config,attempt,lease);
        var pending = AgentJson.MAPPER.createObjectNode().put("taskId",taskId.toString())
                .put("key",UUID.randomUUID().toString()).put("scope",binding);
        pending.set("result",result);
        writeJournal(pending);
        return submit(pending);
    }

    private JsonNode submit(JsonNode pending) throws IOException, InterruptedException {
        if (!binding.equals(pending.path("scope").asString())) {
            throw new IllegalArgumentException();
        }
        UUID task = UUID.fromString(LocalTask.text(pending,"taskId"));
        String key = UUID.fromString(LocalTask.text(pending,"key")).toString();
        var received = cloud.post(TASKS + "/" + task + "/result",pending.path("result"),key);
        if (received.status() == 422 && pending.path("result").path("outcome").asString().equals("OBSERVED")) {
            // Replace rejected evidence with a minimal error. A 422 did not commit the initial write.
            var replacement = ((ObjectNode) pending).deepCopy();
            JsonNode original = pending.path("result");
            replacement.putObject("result").put("attemptNumber",original.path("attemptNumber").asInt())
                    .put("leaseVersion",original.path("leaseVersion").asLong()).put("outcome","EXECUTION_ERROR")
                    .put("reasonCode","RESULT_VALIDATION_FAILED").put("requestState","MAY_HAVE_REACHED_TARGET");
            writeJournal(replacement);
            return submit(replacement);
        }
        if (received.status() == 409 && "STALE_LEASE".equals(received.body().path("code").asString())) {
            // The lease is gone. Drop the uncommitted result and let the server decide whether work can be retried.
            Files.deleteIfExists(journal);
            return AgentJson.MAPPER.createObjectNode().put("claimed", false);
        }
        if (received.status() == 404 || received.status() == 409) {
            Files.deleteIfExists(journal);
        }
        require(received,200);
        Files.deleteIfExists(journal);
        return received.body();
    }

    private JsonNode readJournal() throws IOException {
        if (!Files.isRegularFile(journal,LinkOption.NOFOLLOW_LINKS)
                || !Files.getPosixFilePermissions(journal).equals(PRIVATE.value())) {
            throw new IllegalArgumentException();
        }
        try (var input = Files.newInputStream(journal,LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(JOURNAL_CAP + 1);
            if (bytes.length > JOURNAL_CAP) {
                throw new IllegalArgumentException();
            }
            return AgentJson.MAPPER.readTree(bytes);
        }
    }

    private void writeJournal(JsonNode pending) throws IOException {
        Path temporary = Files.createTempFile(journal.getParent(),".invariant-result-",".tmp",PRIVATE);
        try {
            try (var handle = FileChannel.open(temporary,StandardOpenOption.WRITE)) {
                var bytes = java.nio.ByteBuffer.wrap(AgentJson.MAPPER.writeValueAsBytes(pending));
                while (bytes.hasRemaining()) {
                    handle.write(bytes);
                }
                handle.force(true);
            }
            Files.move(temporary,journal,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static ObjectNode envelope() {
        String release = AgentMain.class.getPackage().getImplementationVersion();
        return AgentJson.MAPPER.createObjectNode().put("agentVersion",release == null ? "development" : release)
                .put("protocolVersion",1);
    }

    static ControlPlane.Reply require(ControlPlane.Reply response, int expected) throws IOException {
        if (response.status() != expected) {
            String safe = "Control plane returned HTTP " + response.status() + ".";
            if (response.retryable()) {
                throw new RetryLater(safe,response.retrySeconds() * 1000);
            }
            throw new IllegalStateException(safe);
        }
        return response;
    }

    private static final class RetryLater extends IOException {
        private final long delay;

        RetryLater(String message, long delay) {
            super(message);
            this.delay = delay;
        }
    }

    private static String sha(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException();
        }
    }
}
