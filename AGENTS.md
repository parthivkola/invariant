# Repository Guidelines

## Project Structure

Invariant is an API regression testing platform with a working local workspace. Start with the [implementation plan](docs/implementation-plan.md).

- `docs/api/` contains the REST and agent contracts and OpenAPI schema. `docs/contracts/` defines state transitions and redaction.
- `docs/database/` holds the PostgreSQL DDL and transaction design. `docs/formats/` holds fixture and policy formats and JSON examples.
- `design/stitch_invariant_api_platform_ui/` contains static desktop, tablet, and mobile exports, shared CSS and JavaScript, and the [UI/UX freeze](design/stitch_invariant_api_platform_ui/UI-UX-Freeze.md).

Use `backend/` for Spring Boot, `agent/` for the Java CLI, `comparison/` for shared types, `frontend/src/` for React and TypeScript, and `scripts/` for API smoke checks.

## Local Development

- Run `python3 -m http.server --bind 127.0.0.1 8000` from the root and open the [desktop overview](http://127.0.0.1:8000/design/stitch_invariant_api_platform_ui/01_overview_desktop_1440_1000/code.html).
- Run `python3 -m json.tool docs/api/openapi.json > /dev/null` to check JSON syntax.
- Run `psql -X -v ON_ERROR_STOP=1 -d invariant_scratch -f docs/database/schema.sql` against a fresh scratch PostgreSQL database to validate the draft DDL.
- Run `./mvnw verify` and `npm --prefix frontend run build` after installing dependencies. Use the root README for Compose, local sign-in, and smoke checks.

## Style and Testing

Use two-space indentation in prototype CSS and JavaScript. Keep JSON and REST fields in camelCase and SQL identifiers in snake_case. Preserve the numbered screen folder pattern and reuse shared styles and behavior across viewports.

Keep implementation complexity proportional to the task. Use descriptive names, straightforward control flow, and a structure that lets contributors follow each feature from its entry point to its result. Introduce abstractions where they clarify a concrete responsibility or shared behavior.

When generating code, add short comments where intent needs explanation. Explain why a check, transaction boundary, or edge case matters. Let clear names and structure explain routine operations.

For UI changes, verify the affected workflow at all three sizes, including navigation, keyboard focus, and status feedback. The architecture proposes JUnit and Testcontainers for backend tests, Vitest for React, and Playwright for end-to-end flows. Use `*Test.java` and `*.test.tsx` when those suites land. Prioritize import validation, revision pinning, duplicate submissions, lease fencing, and preventing incomplete runs from passing. Keep target credentials local to the agent and use sanitized evidence in examples and tests.

## Commits and Pull Requests

Git history uses short descriptive subjects. Prefer a focused imperative subject such as `Validate fixture import rows`. Link the relevant PRD requirement, architecture section, UI workflow, or issue. Include verification results and screenshots for visible changes.
