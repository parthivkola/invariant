package com.invariant.agent;

import com.invariant.fixture.Fixture;

public final class AgentMain {
    private AgentMain() {
    }

    public static void main(String[] args) {
        if (args.length == 0 || (args.length == 1 && "--help".equals(args[0]))) {
            System.out.print("""
                    Invariant Agent
                    Usage: java -jar invariant-agent.jar [--help | --version]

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

        // Avoid echoing arguments that could contain credentials.
        System.err.println("Invalid arguments. Run with --help for usage.");
        System.exit(2);
    }
}
