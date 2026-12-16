"""Enroll and run one demo worker, without copying credentials into commands."""
import argparse
from getpass import getpass
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from uuid import UUID


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("role", choices=["reference", "candidate"])
    parser.add_argument("--jar", type=Path, default=Path(__file__).with_name("invariant-agent.jar"))
    parser.add_argument("--origin", required=True, help="HTTPS origin of the running Invariant control plane")
    args = parser.parse_args()
    if not args.jar.is_file():
        parser.error("Download the agent JAR first. See demo/README.md.")

    port = 8090 if args.role == "reference" else 8091
    enrollment = getpass(f"Paste the one-time {args.role} enrollment code: ").strip()
    command = ["java", "-jar", str(args.jar)]
    # Capture the issued credential in memory and pass it only to the agent process.
    env = {key: value for key, value in os.environ.items()
           if key not in {"INVARIANT_ENROLLMENT_CREDENTIAL", "INVARIANT_AGENT_CREDENTIAL"}}
    try:
        result = subprocess.run(
            command + ["enroll", args.origin],
            env={**env, "INVARIANT_ENROLLMENT_CREDENTIAL": enrollment},
            capture_output=True, text=True, check=True, timeout=30,
        )
        issued = json.loads(result.stdout)
        environment, = issued["environmentIds"]
        environment = str(UUID(environment))
        credential = issued["agentCredential"]
    except (OSError, subprocess.SubprocessError, ValueError, KeyError):
        parser.exit(1, "Enrollment failed. Use a fresh code bound to exactly one environment and check Java 21 and HTTPS.\n")

    with TemporaryDirectory(prefix="invariant-shop-") as directory:
        mapping = Path(directory) / "targets.json"
        mapping.write_text(json.dumps({"targets": {environment: {
            "baseUrl": f"http://127.0.0.1:{port}",
            "allowPrivate": True,
            "testbed": {"seedVersion": "shop-1", "dependencyVersion": "stdlib-1", "settingsVersion": "demo-1"}
        }}}))
        journal = Path(directory) / "pending.json"
        print(f"Worker bound to {args.role} at 127.0.0.1:{port}. Leave it running during the demo.", flush=True)
        try:
            return subprocess.run(
                command + ["work", args.origin, environment, str(mapping), str(journal)],
                env={**env, "INVARIANT_AGENT_CREDENTIAL": credential},
            ).returncode
        except KeyboardInterrupt:
            return 0


if __name__ == "__main__":
    raise SystemExit(main())
