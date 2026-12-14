package com.invariant.agent;

import java.io.IOException;
import java.nio.file.Path;

import com.invariant.fixture.Fixture;

public final class AgentMain {
    private AgentMain() {
    }

    public static void main(String[] args) {
        if (args.length == 0 || (args.length == 1 && "--help".equals(args[0]))) {
            System.out.print("""
                    Invariant Agent
                    Usage: java -jar invariant-agent.jar [--help | --version]
                           java -jar invariant-agent.jar execute <claim.json> <local-config.json>
                           java -jar invariant-agent.jar enroll <https-origin>
                           java -jar invariant-agent.jar work|poll <https-origin> <environment-id> <local-config.json> <result-journal> [run-id]

                      --help     Show usage
                      --version  Show the agent and fixture format versions
                    """);
            return;
        }

        if (args.length == 1 && "--version".equals(args[0])) {
            String version = AgentMain.class.getPackage().getImplementationVersion();
            System.out.printf("Invariant Agent %s (fixture format %d)%n",
                    version == null ? "development" : version, Fixture.FORMAT_VERSION);
            return;
        }

        if (args.length == 3 && "execute".equals(args[0])) {
            try {
                var claim = AgentJson.readFile(Path.of(args[1]));
                var config = AgentJson.readFile(Path.of(args[2]));
                int attempt = LocalTask.number(claim, "attemptNumber", 1, Integer.MAX_VALUE);
                var fence = claim.path("leaseVersion");
                LocalTask.require(fence.isIntegralNumber() && fence.canConvertToLong() && fence.asLong() > 0);
                long lease = fence.asLong();
                var result = new LocalExecutor().execute(claim, config, attempt, lease);
                System.out.println(AgentJson.MAPPER.writeValueAsString(result));
                return;
            } catch (IOException | RuntimeException error) {
                System.err.println("Could not read local execution inputs or attempt identity.");
                System.exit(2);
            }
        }

        boolean enroll = args.length == 2 && "enroll".equals(args[0]);
        boolean work = (args.length == 5 || args.length == 6) && ("work".equals(args[0]) || "poll".equals(args[0]));
        if (enroll || work) {
            String secret = System.getenv(enroll ? "INVARIANT_ENROLLMENT_CREDENTIAL" : "INVARIANT_AGENT_CREDENTIAL");
            try (var cloud = new ControlPlane(args[1],secret)) {
                if (enroll) {
                    var issued = AgentWorker.require(cloud.post("/agents/enroll",AgentWorker.envelope(),null),201);
                    System.out.println(AgentJson.MAPPER.writeValueAsString(issued.body()));
                } else {
                    var config = AgentJson.readFile(Path.of(args[3]));
                    new AgentWorker(cloud,args[2],args.length == 6 ? args[5] : null,config,Path.of(args[4]),secret)
                            .start("poll".equals(args[0]));
                }
                return;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (IOException | RuntimeException error) {
                System.err.println("Agent operation failed. Check HTTPS trust, credentials, scope and local files.");
                System.exit(2);
            }
        }

        // Avoid echoing arguments that could contain credentials.
        System.err.println("Invalid arguments. Run with --help for usage.");
        System.exit(2);
    }
}
