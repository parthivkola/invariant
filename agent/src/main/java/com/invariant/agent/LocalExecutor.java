package com.invariant.agent;

import static com.invariant.agent.AgentFailure.Code.*;

import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;

import com.invariant.comparison.DeterministicComparator;
import com.invariant.comparison.Finding;
import com.invariant.comparison.Observation;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.DefaultSchemePortResolver;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.ManagedHttpClientConnectionFactory;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.impl.routing.DefaultRoutePlanner;
import org.apache.hc.core5.http.config.Http1Config;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.util.Timeout;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Executes a single claimed request using an operator-provided local target mapping. */
final class LocalExecutor {
    private static final Duration LEASE_MARGIN = Duration.ofMillis(250);
    private final Clock clock = Clock.systemUTC();

    ObjectNode execute(JsonNode claim, JsonNode config, int attempt, long lease) {
        var sent = new AtomicBoolean();
        try {
            LocalTask task;
            try {
                task = LocalTask.read(claim);
            } catch (RuntimeException error) {
                throw new AgentFailure(PINNED_FORMAT_UNSUPPORTED);
            }
            JsonNode mapping = config.path("targets").path(task.environmentId());
            if (!mapping.isObject() || !mapping.path("baseUrl").isTextual()) {
                throw new AgentFailure(LOCAL_MAPPING_MISSING);
            }
            var testbed = LocalTask.testbed(mapping.path("testbed"));
            // Each worker occupies one slot. A supervised pool declares its testbed width in the mapping.
            if (!testbed.has("concurrency")) {
                testbed.put("concurrency", 1);
            }
            boolean equivalent = LocalTask.equivalent(testbed, task.testbed());
            boolean mutation = switch (task.request().method()) {
                case GET, HEAD, OPTIONS -> false;
                case POST, PUT, PATCH, DELETE -> true;
            };
            if (mutation && (!task.mutationAllowed() || !enabled(mapping, "allowMutations") || !equivalent
                    || !LocalTask.isolated(testbed) || !LocalTask.isolated(task.testbed()))) {
                throw new AgentFailure(MUTATION_ISOLATION_MISSING);
            }
            if (task.reference() != null) {
                equivalent = equivalent && LocalTask.equivalent(testbed, task.approvedTestbed())
                        && (!mutation || LocalTask.isolated(task.approvedTestbed()));
            }

            TargetRequest target = TargetRequest.prepare(task, mapping.path("baseUrl").asString(),
                    enabled(mapping, "allowPrivate"));
            Observation observation = observe(task, target, sent);
            var checked = DeterministicComparator.evaluate(task.reference(), observation, task.policy(),
                    task.schema(), task.inferred(), equivalent);
            ObjectNode result = base(attempt, lease);
            result.put("outcome", "OBSERVED");
            result.set("observation", observationJson(observation));
            var findings = result.putArray("findings");
            var issues = result.putArray("evidenceIssues");
            for (Finding finding : checked.findings()) {
                ObjectNode item = findings.addObject()
                        .put("ruleId", finding.ruleId()).put("severity", finding.severity().name())
                        .put("pointer", finding.pointer()).put("reason", finding.reason());
                if (finding.expected() != null) {
                    item.set("expected", finding.expected());
                }
                if (finding.actual() != null) {
                    item.set("actual", finding.actual());
                }
                if (finding.severity() == Finding.Severity.INCONCLUSIVE) {
                    issues.addObject().put("path", finding.pointer()).put("code", finding.ruleId());
                }
            }
            result.set("testbed", testbed);
            result.put("evidenceComplete", checked.evidenceComplete());
            ResponseRedactor.checkEnvelope(result, target.privateValues());
            if (AgentJson.MAPPER.writeValueAsBytes(result).length > 2 * AgentJson.MAX_BODY) {
                throw new AgentFailure(RESULT_VALIDATION_FAILED);
            }
            return result;
        } catch (AgentFailure failure) {
            return error(attempt, lease, failure.code, sent.get());
        } catch (RuntimeException failure) {
            return error(attempt, lease, EXECUTOR_FAILURE, sent.get());
        }
    }

    private static boolean enabled(JsonNode mapping, String flag) {
        return mapping.has(flag) && LocalTask.flag(mapping, flag);
    }

    private Observation observe(LocalTask task, TargetRequest target, AtomicBoolean sent) {
        Duration budget = Duration.ofMillis(task.timeoutMs());
        if (!task.expires().isAfter(clock.instant().plus(budget).plus(LEASE_MARGIN))) {
            throw new AgentFailure(TARGET_TIMEOUT);
        }
        long started = System.nanoTime();
        var completed = new CompletableFuture<Observation>();
        Thread worker = Thread.startVirtualThread(() -> {
            try {
                completed.complete(exchange(task, target, sent, started));
            } catch (SocketTimeoutException error) {
                completed.completeExceptionally(new AgentFailure(TARGET_TIMEOUT));
            } catch (IOException error) {
                completed.completeExceptionally(new AgentFailure(TARGET_UNREACHABLE));
            } catch (RuntimeException error) {
                completed.completeExceptionally(error);
            }
        });
        try {
            return completed.get(budget.toNanos() - (System.nanoTime() - started), TimeUnit.NANOSECONDS);
        } catch (TimeoutException error) {
            throw new AgentFailure(TARGET_TIMEOUT);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AgentFailure(EXECUTOR_FAILURE);
        } catch (ExecutionException error) {
            if (error.getCause() instanceof AgentFailure safe) {
                throw safe;
            }
            throw new AgentFailure(EXECUTOR_FAILURE);
        } finally {
            target.http().cancel();
            worker.interrupt();
        }
    }

    private Observation exchange(LocalTask task, TargetRequest target, AtomicBoolean sent, long started)
            throws IOException {
        InetAddress address = target.address();
        var timeout = Timeout.ofMilliseconds(task.timeoutMs());
        var factory = ManagedHttpClientConnectionFactory.builder().http1Config(Http1Config.custom()
                .setMaxHeaderCount(64).setMaxLineLength(8192).build()).build();
        var connections = PoolingHttpClientConnectionManagerBuilder.create()
                .setConnectionFactory(factory).setDnsResolver(new PinnedAddress(target.host(), address))
                .setMaxConnTotal(1).setMaxConnPerRoute(1)
                .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(timeout)
                        .setSocketTimeout(timeout).build()).build();
        var client = HttpClients.custom().setConnectionManager(connections)
                .setRoutePlanner(new DefaultRoutePlanner(DefaultSchemePortResolver.INSTANCE))
                .disableAutomaticRetries().disableRedirectHandling().disableCookieManagement()
                .disableContentCompression().disableAuthCaching()
                .setDefaultRequestConfig(RequestConfig.custom().setAuthenticationEnabled(false)
                        .setProtocolUpgradeEnabled(false).setHardCancellationEnabled(true)
                        .setResponseTimeout(timeout).setConnectionRequestTimeout(timeout).build()).build();
        GZIPInputStream gzip = null;
        try {
            if (target.http().isCancelled()
                    || System.nanoTime() - started >= TimeUnit.MILLISECONDS.toNanos(task.timeoutMs())
                    || !task.expires().isAfter(clock.instant().plus(LEASE_MARGIN))) {
                throw new AgentFailure(TARGET_TIMEOUT);
            }
            // From this point a failure can leave an uncertain target outcome, especially for mutations.
            sent.set(true);
            var response = client.executeOpen(null, target.http(), null);
            var entity = response.getEntity();
            byte[] bytes = new byte[0];
            boolean unsupportedEncoding = false;
            if (entity != null) {
                String encoding = entity.getContentEncoding();
                var input = entity.getContent();
                if (encoding != null && encoding.strip().equalsIgnoreCase("gzip")) {
                    gzip = new GZIPInputStream(input);
                    input = gzip;
                } else {
                    unsupportedEncoding = encoding != null && !encoding.strip().equalsIgnoreCase("identity");
                }
                // Read one byte to distinguish empty content when the coding cannot be decoded.
                bytes = input.readNBytes(unsupportedEncoding ? 1 : task.responseCap() + 1);
            }
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            return ResponseRedactor.sanitize(task, response.getCode(), response.getHeaders(), bytes,
                    bytes.length > task.responseCap(), unsupportedEncoding, elapsed);
        } finally {
            // Abort before closing the decoder so a capped response cannot drain when the wrapper closes.
            client.close(CloseMode.IMMEDIATE);
            if (gzip != null) {
                try {
                    gzip.close();
                } catch (IOException ignored) {
                    // The connection is already closed.
                }
            }
        }
    }

    private record PinnedAddress(String host, InetAddress address) implements DnsResolver {
        @Override
        public InetAddress[] resolve(String requested) throws UnknownHostException {
            if (!host.equals(TargetRequest.host(requested))) {
                throw new UnknownHostException();
            }
            return new InetAddress[]{address};
        }

        @Override
        public String resolveCanonicalHostname(String requested) throws UnknownHostException {
            resolve(requested);
            return host;
        }
    }

    private static ObjectNode observationJson(Observation observation) {
        ObjectNode json = AgentJson.MAPPER.valueToTree(observation);
        if (observation.bodyState() != Observation.BodyState.JSON) {
            json.remove("body");
        }
        return json;
    }

    private static ObjectNode error(int attempt, long lease, AgentFailure.Code code, boolean sent) {
        return base(attempt, lease).put("outcome", "EXECUTION_ERROR").put("reasonCode", code.name())
                .put("requestState", sent ? "MAY_HAVE_REACHED_TARGET" : "NOT_SENT");
    }

    private static ObjectNode base(int attempt, long lease) {
        return AgentJson.MAPPER.createObjectNode().put("attemptNumber", attempt).put("leaseVersion", lease);
    }
}
