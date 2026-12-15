# 7. File-by-file technical reference

Each entry identifies what loads the file, the main code or configuration, and the effect of a missing or incorrect implementation. Start at the entry point for the feature you are debugging, then follow the relationships. Source headings link to the audited files. For earlier authorship, use `git log --follow -- <path>`. The archived commits establish when files entered the tree. They do not establish which scaffold tool or editor originally produced manually maintained source.

## Build files and workspace configuration

### [.env.example](../../.env.example)

**File classification.** Configuration template.
**Purpose.** Sample local service and proxy settings.
**Creation.** Checked in with milestone commit `98c1856`. Stored at the project or module entry point used by its configuration loader.
**Code explanation.** Includes local defaults and optional flags for messaging. Compose expands variables and application processes read exported settings independently.
**Relationships.** compose.yaml, Spring YAML and vite.config.ts use the documented variable names.
**Execution.** Copy to .env and source a trusted copy.
**Impact.** Changing the sample file alone has no effect on a running process.

### [.gitignore](../../.gitignore)

**File classification.** Configuration.
**Purpose.** Keep local build and machine state untracked.
**Creation.** Checked in with milestone commit `98c1856`. Stored at the project or module entry point used by its configuration loader.
**Code explanation.** Ignore patterns exclude outputs, local .env files, node dependencies and TypeScript incremental build info.
**Relationships.** Git evaluates these rules in status/add. Generated artifacts can still be used locally.
**Execution.** Use git check-ignore -v to diagnose.
**Impact.** Ignore rules do not remove files already tracked.

### [.mvn/wrapper/maven-wrapper.properties](../../.mvn/wrapper/maven-wrapper.properties)

**File classification.** Configuration, wrapper scaffold.
**Purpose.** Pin wrapper and Maven distribution.
**Creation.** Checked in with milestone commit `98c1856`. Maven Wrapper only-script layout places launchers at root and distribution metadata under `.mvn/wrapper/`.
**Code explanation.** Records wrapper 3.3.4, only-script mode and Maven 3.9.11 distribution URL.
**Relationships.** mvnw and mvnw.cmd use it before running any project goal.
**Execution.** Loaded from the root.
**Impact.** Bad archive URL or missing internet/cache stops bootstrap.

### [agent/pom.xml](../../agent/pom.xml)

**File classification.** Configuration.
**Purpose.** Package standalone agent JAR.
**Creation.** Checked in with milestone commit `98c1856`. Stored at the project or module entry point used by its configuration loader.
**Code explanation.** Adds comparison, HttpClient 5 and SLF4J no-op logger. Shade plugin sets AgentMain, implementation version and merges service files.
**Relationships.** Loaded by Maven; packaged main is run by CLI tests and users.
**Execution.** Build with -pl agent -am.
**Impact.** Inspect manifest/resource merge if java -jar cannot start.

### [backend/pom.xml](../../backend/pom.xml)

**File classification.** Configuration.
**Purpose.** Package control-plane JAR.
**Creation.** Checked in with milestone commit `98c1856`. Stored at the project or module entry point used by its configuration loader.
**Code explanation.** Declares Spring MVC/Security/Actuator/JDBC/Flyway/Redis, PostgreSQL driver, Kafka client and shared comparison. Boot plugin repackages dependencies.
**Relationships.** Loaded by Maven; produces executable JAR and original archive.
**Execution.** Build root reactor.
**Impact.** Missing dependency can disable auto-configuration or break compilation.

### [comparison/pom.xml](../../comparison/pom.xml)

**File classification.** Configuration.
**Purpose.** Build shared library and validator stack.
**Creation.** Checked in with milestone commit `98c1856`. Stored at the project or module entry point used by its configuration loader.
**Code explanation.** Declares Jackson, networknt and RE2/J. No Spring Boot launch configuration.
**Relationships.** Both Java applications consume its reactor artifact.
**Execution.** Library consumed at compile/runtime.
**Impact.** Changing schema validator versions can affect errors and accepted schemas.

### [compose.yaml](../../compose.yaml)

**File classification.** Configuration.
**Purpose.** Provision local infrastructure and persistence.
**Creation.** Checked in with milestone commit `98c1856`. Stored at the project or module entry point used by its configuration loader.
**Code explanation.** Declares PostgreSQL named volume, bound ports and health check; messaging profile adds Kafka and Redis with separate checks and advertised listeners.
**Relationships.** Docker Compose parses it; Spring reaches published ports and does not start containers itself.
**Execution.** From root docker compose up -d --wait.
**Impact.** Inspect compose ps/logs if readiness fails.

### [mvnw](../../mvnw)

**File classification.** Generated wrapper launcher.
**Purpose.** POSIX JVM build bootstrap.
**Creation.** Checked in with milestone commit `98c1856`. Maven Wrapper only-script layout places launchers at root and distribution metadata under `.mvn/wrapper/`.
**Code explanation.** Finds Maven distribution settings, fetches/caches distribution when needed, then invokes Maven with supplied goals.
**Relationships.** Reads .mvn/wrapper/maven-wrapper.properties. Foundation includes the script and no wrapper JAR.
**Execution.** Execute ./mvnw -version under a POSIX-compatible shell.
**Impact.** File mode, JAVA_HOME and download tooling are common causes of failure.

### [mvnw.cmd](../../mvnw.cmd)

**File classification.** Generated wrapper launcher.
**Purpose.** Windows build bootstrap.
**Creation.** Checked in with milestone commit `98c1856`. Maven Wrapper only-script layout places launchers at root and distribution metadata under `.mvn/wrapper/`.
**Code explanation.** Batch counterpart uses distribution settings and launches Maven on Windows.
**Relationships.** Uses same wrapper properties and reactor.
**Execution.** Run mvnw.cmd verify from Windows shell.
**Impact.** Bash smoke scripts need an appropriate Bash environment.

### [pom.xml](../../pom.xml)

**File classification.** Configuration.
**Purpose.** Maven parent and reactor.
**Creation.** Checked in with milestone commit `98c1856`. Stored at the project or module entry point used by its configuration loader.
**Code explanation.** Boot parent resolves managed dependencies/plugins. Java 21 property and comparison/backend/agent modules establish topological build order.
**Relationships.** Read by Maven wrapper-selected Maven. Child POMs inherit it.
**Execution.** Run ./mvnw verify.
**Impact.** Bad Java version or unmanaged dependencies affect multiple modules.

## Backend API and persistence

### [backend/src/main/java/com/invariant/InvariantApplication.java](../../backend/src/main/java/com/invariant/InvariantApplication.java)

**File classification.** Source, Java.
**Purpose.** Boot launcher.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** main passes arguments to SpringApplication.run under @SpringBootApplication. The package root determines component scanning.
**Relationships.** The Boot JAR launcher calls main, which discovers controllers, services, security and the execution components.
**Execution.** Run the backend JAR.
**Impact.** Moving this class below the feature packages can silently exclude them from scanning.

### [backend/src/main/java/com/invariant/api/ApiError.java](../../backend/src/main/java/com/invariant/api/ApiError.java)

**File classification.** Source, Java.
**Purpose.** Stable error envelope.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** ApiError carries status, code, safe message, issues and optional Retry-After. The advice handler and write method share the public Body shape.
**Relationships.** Services throw it. Spring MVC and WorkspaceSecurity serialize it, using CorrelationFilter's request ID.
**Execution.** Loaded on an MVC or security failure.
**Impact.** Inspect code and details before adding internal messages to the response.

### [backend/src/main/java/com/invariant/api/ApiInput.java](../../backend/src/main/java/com/invariant/api/ApiInput.java)

**File classification.** Source, Java.
**Purpose.** Bound and validate JSON request input.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** body reads a capped stream with configured Jackson constraints. object checks fields, typed accessors validate text, numbers, arrays and flags, and id parses a UUID.
**Relationships.** All configuration and execution controllers call this parser before service writes.
**Execution.** Called for incoming data.
**Impact.** A too-small cap rejects valid batch requests, and an overly broad object contract accepts drift.

### [backend/src/main/java/com/invariant/api/CorrelationFilter.java](../../backend/src/main/java/com/invariant/api/CorrelationFilter.java)

**File classification.** Source, Java.
**Purpose.** Connect HTTP requests and safe diagnostics.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** doFilterInternal reuses a valid UUID header or generates one, sets a request attribute and adds the response header.
**Relationships.** ApiError and agent claim use the request correlation ID. Servlet filter chain invokes it before handling.
**Execution.** Automatically invoked by the servlet stack.
**Impact.** Compare response ID, attempt history and local logs when diagnosing a failure.

### [backend/src/main/java/com/invariant/api/EntityTag.java](../../backend/src/main/java/com/invariant/api/EntityTag.java)

**File classification.** Source, Java.
**Purpose.** Concurrency guard for editable records.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** of derives a quoted tag from ID and row version. require checks a supplied If-Match and raises missing or stale errors.
**Relationships.** Controllers read/write ETag and services check it within the project transaction.
**Execution.** Used on guarded writes.
**Impact.** Incorrectly comparing after a write loses optimistic concurrency.

### [backend/src/main/java/com/invariant/api/Pagination.java](../../backend/src/main/java/com/invariant/api/Pagination.java)

**File classification.** Source, Java.
**Purpose.** Signed keyset page state.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** limit bounds results. decode verifies the signature and scope. page creates a high-water/after cursor from sorted rows. conditions and bind add the query predicates.
**Relationships.** List services order by timestamp and ID. Scope includes relevant session and filter data.
**Execution.** Used during read requests.
**Impact.** Reusing a cursor after filter or session change yields a mismatch. A server restart can invalidate in-process signing state.

### [backend/src/main/java/com/invariant/environment/EnvironmentController.java](../../backend/src/main/java/com/invariant/environment/EnvironmentController.java)

**File classification.** Source, Java.
**Purpose.** REST adapter for environment configuration.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** GET collection, POST creation, ID reads, PATCH and DELETE map to EnvironmentService. response includes ETag. DELETE invokes retirement.
**Relationships.** API parser and service supply validated views. EnvironmentPanel calls these routes.
**Execution.** Runs on browser/API requests.
**Impact.** Wrong method confusion is common because REST DELETE is a soft retirement here.

### [backend/src/main/java/com/invariant/environment/EnvironmentService.java](../../backend/src/main/java/com/invariant/environment/EnvironmentService.java)

**File classification.** Source, Java.
**Purpose.** Immutable environment configuration snapshots.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** create inserts identity and revision 1. update locks the project, requires ETag and appends. settings normalizes alias, role, URL, allowlist, secret refs and effective limits. retire preserves revisions.
**Relationships.** Called by EnvironmentController, uses ProjectService.lock and JDBC. BaselineService pins the selected environment revision.
**Execution.** Transactional on writes.
**Impact.** Check both environments and environment_revisions for alias, version and scope failures.

### [backend/src/main/java/com/invariant/execution/AgentController.java](../../backend/src/main/java/com/invariant/execution/AgentController.java)

**File classification.** Source, Java.
**Purpose.** HTTP boundary for agent enrollment and execution.
**Creation.** Checked in with milestone commit `2bb32c6`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** Conditional controller maps issue, exchange, readiness, binding, revoke, claim, renew and result. Helpers enforce HTTPS, parse bearer and add no-store to secrets.
**Relationships.** AgentProtocol owns transaction/scope. ControlPlane calls machine routes; AgentPanel calls member routes.
**Execution.** Only loaded when dispatch is enabled.
**Impact.** Check secure request and protocol version before inspecting DB state.

### [backend/src/main/java/com/invariant/execution/AgentProtocol.java](../../backend/src/main/java/com/invariant/execution/AgentProtocol.java)

**File classification.** Source, Java.
**Purpose.** Durable enrollment, authority and leasing.
**Creation.** Checked in with milestone commit `2bb32c6`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** issue/enroll manage one-use digests and audit. authorize, scope and taskScope recheck active binding. claim caps available leases. renew validates attempt/fence. replaceBindings/revoke reconcile affected work.
**Relationships.** Invokes ProjectService lock, ExecutionService state writes and ExecutionRedis quota. AgentController calls public operations.
**Execution.** Transactional.
**Impact.** An enrollment digest and an agent bearer digest are different. Investigate expired or replaced bindings for cross-scope 404/409.

### [backend/src/main/java/com/invariant/execution/AgentReadService.java](../../backend/src/main/java/com/invariant/execution/AgentReadService.java)

**File classification.** Source, Java.
**Purpose.** Read safe inventory and live readiness.
**Creation.** Checked in with milestone commit `2bb32c6`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** list/read map credential-free SQL rows. routing attaches environment and reported readiness. Presence cases include pending, online/offline, expiry and revocation.
**Relationships.** ExecutionController exposes member views to AgentPanel and schedules. PostgreSQL owns the state.
**Execution.** On reads.
**Impact.** Readiness advises the UI; claim eligibility is separately checked in AgentProtocol.

### [backend/src/main/java/com/invariant/execution/BaselineService.java](../../backend/src/main/java/com/invariant/execution/BaselineService.java)

**File classification.** Source, Java.
**Purpose.** Plan execution and preserve approved reference.
**Creation.** Checked in with milestone commit `2bb32c6`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** schedule resolves roles, testbed limits and source. pinCases selects current eligible revisions for capture or immutable capture manifest for replay. approve copies evidence and checks state/tag. retire limits future eligibility.
**Relationships.** Uses ExecutionStore, ProjectService, DB constraints, ExecutionController and downstream worker planning.
**Execution.** Writes in transactions.
**Impact.** A completed capture can still lack mandatory evidence. Inspect observations and cutoff before approval.

### [backend/src/main/java/com/invariant/execution/DispatchWorker.java](../../backend/src/main/java/com/invariant/execution/DispatchWorker.java)

**File classification.** Source, Java.
**Purpose.** Publish outbox, consume readiness and reconcile.
**Creation.** Checked in with milestone commit `2bb32c6`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** Conditional scheduler runs publish, dispatch and reconcile. A database publisher claim precedes Kafka send; acknowledgement follows ready write. close releases producer/consumer.
**Relationships.** Uses kafka-clients, TransactionTemplate, ExecutionService and PostgreSQL outbox.
**Execution.** Schedules with dispatch enabled.
**Impact.** Check broker bootstrap/advertised listeners and durable readiness on queued runs.

### [backend/src/main/java/com/invariant/execution/ExecutionController.java](../../backend/src/main/java/com/invariant/execution/ExecutionController.java)

**File classification.** Source, Java.
**Purpose.** Member-facing execution API and report adapter.
**Creation.** Checked in with milestone commit `2bb32c6`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** Maps baselines, approval/retirement, run submission/location, history/result reads, agent inventory, reviews and json/junit reports.
**Relationships.** Delegates to BaselineService, RunReadService, RunReport, ReviewService and AgentReadService. React uses these routes.
**Execution.** MVC only.
**Impact.** Preserve safe download types and 202 vs terminal verdict distinction.

### [backend/src/main/java/com/invariant/execution/ExecutionRedis.java](../../backend/src/main/java/com/invariant/execution/ExecutionRedis.java)

**File classification.** Source, Java.
**Purpose.** Derived progress caching and poll quota.
**Creation.** Checked in with milestone commit `2bb32c6`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** terminalProgress uses a bounded cache and DB fallback supplier. claimPoll uses Lua atomically for 60 polls per ten seconds or an SQL counter for 24. optional swallows supported cache failures.
**Relationships.** Called by RunReadService and AgentProtocol. V2 creates the database counter.
**Execution.** Only remote Redis work when enabled.
**Impact.** Redis outages must preserve DB results. Look for RATE_LIMITED and Retry-After.

### [backend/src/main/java/com/invariant/execution/ExecutionService.java](../../backend/src/main/java/com/invariant/execution/ExecutionService.java)

**File classification.** Source, Java.
**Purpose.** Transactional task and attempt state machine.
**Creation.** Checked in with milestone commit `2bb32c6`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** lease increments fence and inserts attempt. commit checks receipts and live lease, validates outcome, recomputes findings, records result and settles task/run. reconcile handles lost leases/deadline. finish computes canonical verdict.
**Relationships.** AgentProtocol and direct controller feed it. DispatchWorker reconciles; shared comparator and RunEvidence supply trusted evidence model.
**Execution.** Runs under project coordination.
**Impact.** Distinguish task SUCCEEDED from replay PASS. Compare attempt, owner and lease expiry on stale commits.

### [backend/src/main/java/com/invariant/execution/ExecutionStore.java](../../backend/src/main/java/com/invariant/execution/ExecutionStore.java)

**File classification.** Source, Java.
**Purpose.** Shared execution SQL and value helpers.
**Creation.** Checked in with milestone commit `2bb32c6`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** receipt/save store normalized request digest and response. projectOf resolves owning project. testbed/comparable/isolated validate safe condition fields and matching attestations.
**Relationships.** Used by baseline, review, execution, protocol and read services. JDBC parameters and JSON mapper support transaction code.
**Execution.** Calls are part of service operations.
**Impact.** Incorrect canonicalization can turn an exact retry into an idempotency conflict.

### [backend/src/main/java/com/invariant/execution/LocalExecutionController.java](../../backend/src/main/java/com/invariant/execution/LocalExecutionController.java)

**File classification.** Source, Java.
**Purpose.** Loopback direct-execution harness.
**Creation.** Checked in with milestone commit `2bb32c6`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** Conditional local-workspace controller exposes claim and result routes when dispatch is off. Session-based requests invoke ExecutionService.
**Relationships.** smoke-capture-review.py uses it. Kafka/HTTPS worker mode uses AgentController instead.
**Execution.** MVC only in direct profile.
**Impact.** Missing routes with dispatch on are intentional.

### [backend/src/main/java/com/invariant/execution/ReviewService.java](../../backend/src/main/java/com/invariant/execution/ReviewService.java)

**File classification.** Source, Java.
**Purpose.** Audited human review decisions.
**Creation.** Checked in with milestone commit `2bb32c6`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** append validates disposition, rationale and subject, resolves affected revisions and persists with a receipt. list returns paginated history.
**Relationships.** ExecutionController calls it; CasePanels renders reviews and follow-up links. SQL review table ties records to baseline/case/finding.
**Execution.** Transactional append.
**Impact.** A review creates neither an approval nor a retrospective verdict edit.

### [backend/src/main/java/com/invariant/execution/RunEvidence.java](../../backend/src/main/java/com/invariant/execution/RunEvidence.java)

**File classification.** Source, Java.
**Purpose.** Validate and rehydrate sanitized observations.
**Creation.** Checked in with milestone commit `2bb32c6`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** read validates allowed shape, header policy, bounded tree, body state and redaction metadata. observation reconstructs typed payload from result/observation database rows.
**Relationships.** ExecutionService validates inbound data and RunReadService/claim paths expose safe evidence.
**Execution.** Called during result commit and reads.
**Impact.** Inspect expected header/body state and version when evidence is rejected.

### [backend/src/main/java/com/invariant/execution/RunReadService.java](../../backend/src/main/java/com/invariant/execution/RunReadService.java)

**File classification.** Source, Java.
**Purpose.** Read durable runs, case results, snapshots and reports.
**Creation.** Checked in with milestone commit `2bb32c6`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** run/progress separate case and task counts; list filters and paginates. evidence combines attempts, findings, pins, observations and cutoff behavior. baselineResult reads independent snapshot. latency returns basic timing comparisons.
**Relationships.** ExecutionController serves UI and report. ExecutionRedis can cache terminal progress. PostgreSQL determines verdict.
**Execution.** Mostly Repeatable Read transactions.
**Impact.** Check expiry state and snapshot context if no ordinary payload is returned.

### [backend/src/main/java/com/invariant/execution/RunReport.java](../../backend/src/main/java/com/invariant/execution/RunReport.java)

**File classification.** Source, Java.
**Purpose.** JUnit-compatible report projection.
**Creation.** Checked in with milestone commit `2bb32c6`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** junit builds escaped XML from safe report/read data, counts fixture failures/errors and emits synthetic gate fault when needed.
**Relationships.** ExecutionController returns it as downloadable bytes. JSON uses RunReadService's projection.
**Execution.** Called only for export.
**Impact.** XML generation must escape user labels and preserve run-level failure even when no case entry represents it.

### [backend/src/main/java/com/invariant/fixture/FixtureController.java](../../backend/src/main/java/com/invariant/fixture/FixtureController.java)

**File classification.** Source, Java.
**Purpose.** Fixture and revision HTTP surface.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** List, read, validate, revision list/read/append and retire are separate mappings. write results expose status and ETag.
**Relationships.** FixtureService and ApiInput implement the calls used by FixturePanel and fixture smoke.
**Execution.** MVC only.
**Impact.** To update a fixture, post a revision with the current tag and a new key.

### [backend/src/main/java/com/invariant/fixture/FixtureImportController.java](../../backend/src/main/java/com/invariant/fixture/FixtureImportController.java)

**File classification.** Source, Java.
**Purpose.** Import preview and confirmation HTTP adapter.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** Preview reads a larger bounded JSON request with principal. Commit sends preview ID, project, principal and key to the service.
**Relationships.** ImportPanel and smoke-fixture-import.py call it. FixtureImportService keeps workflow consistency.
**Execution.** MVC only.
**Impact.** Commit uses the stored preview and its route; inspect preview IDs after replacing the file.

### [backend/src/main/java/com/invariant/fixture/FixtureImportService.java](../../backend/src/main/java/com/invariant/fixture/FixtureImportService.java)

**File classification.** Source, Java.
**Purpose.** Stage row classification and commit atomically.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** preview runs shared normalization and detects reserved or in-file names and stores dispositions. commit checks receipt, owner, time and scope, then revalidates the ready rows and current uniqueness under a project lock before inserting the ready rows.
**Relationships.** Uses FixtureService and FixtureValidator with PostgreSQL preview and idempotency tables.
**Execution.** Transactional.
**Impact.** Failed revalidation should leave no ready fixture inserts. Inspect the row's issue path and retry intent.

### [backend/src/main/java/com/invariant/fixture/FixtureSchema.java](../../backend/src/main/java/com/invariant/fixture/FixtureSchema.java)

**File classification.** Source, Java.
**Purpose.** Translate schema errors for authoring.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** validate delegates to comparison.ResponseSchema.compile and translates bounded compiler failures into authoring issues.
**Relationships.** FixtureValidator calls it for optional schema. Agent and backend use the same comparison compiler at execution.
**Execution.** Called by validation/authoring flow.
**Impact.** A valid JSON document can still use unsupported schema features.

### [backend/src/main/java/com/invariant/fixture/FixtureService.java](../../backend/src/main/java/com/invariant/fixture/FixtureService.java)

**File classification.** Source, Java.
**Purpose.** Own fixture identity, immutable history and write receipts.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** validate returns normalized content/issues. write checks canonical retry, locks and appends with new comparison policy ID. insertFixture/insertRevision serve direct creation and import. retire updates the identity.
**Relationships.** Controllers and import use it. BaselineService reads its tables to create the frozen manifest.
**Execution.** Transactional on writes.
**Impact.** Check current tag, original request and key before interpreting 409 or 412.

### [backend/src/main/java/com/invariant/fixture/FixtureValidator.java](../../backend/src/main/java/com/invariant/fixture/FixtureValidator.java)

**File classification.** Source, Java.
**Purpose.** Canonical request, policy and schema validation.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** normalize supplies defaults, validates method/path, preserves ordered query pairs, distinguishes literal from secret headers and canonicalizes JSON. validateForProject applies mutation and compared/redacted header constraints.
**Relationships.** FixtureService and import share it. FixtureSchema compiles explicit schema.
**Execution.** Used for each authored row.
**Impact.** Invalid percent encodings, malformed pointers and unsafe headers produce stable path-level issues.

### [backend/src/main/java/com/invariant/project/ProjectController.java](../../backend/src/main/java/com/invariant/project/ProjectController.java)

**File classification.** Source, Java.
**Purpose.** REST project entry point.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** Maps list, read, create and patch. Packages service results with ETag and returns appropriate status.
**Relationships.** ProjectPanel and CLI smoke use this adapter. ProjectService owns validation and persistence.
**Execution.** Runs in the MVC process.
**Impact.** A wrong ETag belongs to the version from GET for that project.

### [backend/src/main/java/com/invariant/project/ProjectService.java](../../backend/src/main/java/com/invariant/project/ProjectService.java)

**File classification.** Source, Java.
**Purpose.** Workspace projects and lock ownership.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** read/list build project views. create inserts defaults and a redaction policy revision. update merges managed settings and checks version. lock uses the project row to serialize short writes.
**Relationships.** Project, environment, fixture and execution writers depend on the lock. Settings supply budgets and pinned redaction.
**Execution.** Called inside transactional writes.
**Impact.** Holding its lock during network work would delay unrelated writes for the same project.

### [backend/src/main/java/com/invariant/security/LocalWorkspaceSession.java](../../backend/src/main/java/com/invariant/security/LocalWorkspaceSession.java)

**File classification.** Source, Java.
**Purpose.** Create a local workspace login.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** Profile-gated login validates loopback and configured key, rotates/creates session context and returns a token stored by the CSRF repository.
**Relationships.** App.SignIn and API smoke call it; WorkspaceSecurity reads the context.
**Execution.** Runs on local-session POST; absent outside the local profile.
**Impact.** Check key length, binding and same-origin cookie on 401.

### [backend/src/main/java/com/invariant/security/WorkspaceSecurity.java](../../backend/src/main/java/com/invariant/security/WorkspaceSecurity.java)

**File classification.** Source, Java.
**Purpose.** Separate local member and stateless agent security.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** workspaceRoutes wires session, CSRF and member role. agentRoutes has separate route matching and no session/CSRF. AgentController and AgentProtocol enforce secure transport and authorization for those routes.
**Relationships.** Uses HttpSession context and CSRF repositories and ApiError. Spring filter chain runs before MVC.
**Execution.** On every matched request.
**Impact.** A security chain permit rule alone does not establish bearer authorization.

### [backend/src/main/resources/application-local-workspace.yml](../../backend/src/main/resources/application-local-workspace.yml)

**File classification.** Configuration.
**Purpose.** Local browser profile override.
**Creation.** Checked in with milestone commit `98c1856`. Stored at the project or module entry point used by its configuration loader.
**Code explanation.** Overrides secure cookie flag for loopback HTTP. The local profile also activates LocalWorkspaceSession and gates direct execution.
**Relationships.** Spring loads the overlay when profile is active, alongside default config.
**Execution.** Local development startup only.
**Impact.** Verify profile and stable cookie host when login fails.

### [backend/src/main/resources/application.yml](../../backend/src/main/resources/application.yml)

**File classification.** Configuration.
**Purpose.** Default control-plane runtime settings.
**Creation.** Checked in with milestone commit `98c1856`. Stored at the project or module entry point used by its configuration loader.
**Code explanation.** Resolves datasource/Redis URLs and timeouts, Flyway history schema, loopback server and secure session flags, public health.
**Relationships.** Spring loads it from backend JAR at startup. Process property/environment overrides select ports and TLS.
**Execution.** Wrong DB/port can prevent startup.
**Impact.** Inspect actual startup command and effective environment.

### [backend/src/main/resources/db/migration/V1__initial_schema.sql](../../backend/src/main/resources/db/migration/V1__initial_schema.sql)

**File classification.** Versioned SQL migration.
**Purpose.** Create application schema and base integrity rules.
**Creation.** Checked in with milestone commit `98c1856`. The migration was adapted from the reviewed SQL draft into Flyway’s classpath directory.
**Code explanation.** Creates enums, tables, indexes/triggers and composite foreign keys spanning configuration, credentials, runs, attempts/receipts, observations, audit, retention and planned P1 records.
**Relationships.** Derived from the physical schema draft and loaded by Flyway under public history schema.
**Execution.** Applied on first startup.
**Impact.** Do not modify after application; use a new migration. Check history and failed statement.

### [backend/src/main/resources/db/migration/V2__agent_claim_windows.sql](../../backend/src/main/resources/db/migration/V2__agent_claim_windows.sql)

**File classification.** Versioned SQL migration.
**Purpose.** Add fallback quota counters.
**Creation.** Checked in with milestone commit `2bb32c6`. Stored at the project or module entry point used by its configuration loader.
**Code explanation.** Creates per-project/agent window counter with foreign key and range checks.
**Relationships.** ExecutionRedis upserts it when using PostgreSQL fallback. Flyway applies after V1.
**Execution.** Automatic on startup.
**Impact.** Missing V2 makes fallback polling fail at SQL time.

## Agent CLI and HTTP execution

### [agent/src/main/java/com/invariant/agent/AgentFailure.java](../../agent/src/main/java/com/invariant/agent/AgentFailure.java)

**File classification.** Source, Java.
**Purpose.** Safe typed execution failure.
**Creation.** Checked in with milestone commit `5c43410`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** Internal failure type carries an allowed Code rather than raw exception text.
**Relationships.** LocalTask, TargetRequest and LocalExecutor use it for errors mapped to ResultWrite.
**Execution.** Thrown during preparation and bounded execution.
**Impact.** New codes must agree with the control-plane allowlist.

### [agent/src/main/java/com/invariant/agent/AgentJson.java](../../agent/src/main/java/com/invariant/agent/AgentJson.java)

**File classification.** Source, Java.
**Purpose.** Bounded JSON ingestion for agent files and payloads.
**Creation.** Checked in with milestone commit `5c43410`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** readFile caps bytes. read uses mapper stream constraints and check enforces a node budget.
**Relationships.** AgentMain, worker and helpers consume JSON through it.
**Execution.** Used for local config, claim, journal and response parsing.
**Impact.** Excessively large input can fail before target execution starts.

### [agent/src/main/java/com/invariant/agent/AgentMain.java](../../agent/src/main/java/com/invariant/agent/AgentMain.java)

**File classification.** Source, Java.
**Purpose.** Agent command-line entry point.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** main parses help/version, execute, enroll and work/poll. Reads local files with AgentJson, takes credential from environment and returns JSON or a safe diagnostic.
**Relationships.** Shade manifest locates this class. Launches LocalExecutor or ControlPlane with AgentWorker.
**Execution.** Executable through agent JAR.
**Impact.** Exit 2 means arguments/input or operation could not be handled as requested.

### [agent/src/main/java/com/invariant/agent/AgentWorker.java](../../agent/src/main/java/com/invariant/agent/AgentWorker.java)

**File classification.** Source, Java.
**Purpose.** One-slot claim, heartbeat and journal loop.
**Creation.** Checked in with milestone commit `5c43410`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** start handles backoff. step reports readiness, claims, renews, executes and writes result to a journal. submit handles retries and acknowledgement. Journal uses safe local writes and associates work with scope.
**Relationships.** AgentMain instantiates it with ControlPlane and private file path; LocalExecutor produces result payload.
**Execution.** Run via work or poll.
**Impact.** Keep scope and journal path stable on restart and avoid sharing one journal across workers.

### [agent/src/main/java/com/invariant/agent/ControlPlane.java](../../agent/src/main/java/com/invariant/agent/ControlPlane.java)

**File classification.** Source, Java.
**Purpose.** Remote HTTPS client for machine routes.
**Creation.** Checked in with milestone commit `5c43410`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** Validates HTTPS origin, attaches bearer/protocol and idempotency headers, bounds response handling, captures Retry-After and closes HTTP client.
**Relationships.** AgentMain and AgentWorker call it. Endpoint returns responses from AgentController.
**Execution.** Runs with enrollment/work commands.
**Impact.** Confirm JVM trust and hostname when connection fails with safe generic error.

### [agent/src/main/java/com/invariant/agent/LocalExecutor.java](../../agent/src/main/java/com/invariant/agent/LocalExecutor.java)

**File classification.** Source, Java.
**Purpose.** Perform one bounded target attempt.
**Creation.** Checked in with milestone commit `5c43410`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** execute checks configuration and lease margin. observe/exchange use bounded execution, Apache HTTP client, DNS pinning and response limits. Maps outcome and request certainty.
**Relationships.** Receives LocalTask and TargetRequest, redacts via ResponseRedactor and evaluates deterministic differences.
**Execution.** Called by both execute and worker.
**Impact.** Distinguish deadline/budget failure before send from uncertain target execution.

### [agent/src/main/java/com/invariant/agent/LocalTask.java](../../agent/src/main/java/com/invariant/agent/LocalTask.java)

**File classification.** Source, Java.
**Purpose.** Parse the pinned task envelope.
**Creation.** Checked in with milestone commit `5c43410`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** read checks format/versions, bounds, environment, policy, explicit schema and approved reference. Helpers parse testbed and observation and compare attestations.
**Relationships.** LocalExecutor consumes it. ComparisonPolicy, Observation, Pointers and ResponseSchema underpin parsing.
**Execution.** Loaded per attempt.
**Impact.** Contract version mismatch should stop execution before any target request.

### [agent/src/main/java/com/invariant/agent/ResponseRedactor.java](../../agent/src/main/java/com/invariant/agent/ResponseRedactor.java)

**File classification.** Source, Java.
**Purpose.** Remove sensitive target content.
**Creation.** Checked in with milestone commit `5c43410`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** sanitize classifies body, selects headers and redacts configured pointers. checkEnvelope searches known credential material/encodings before JSON leaves the agent.
**Relationships.** LocalExecutor calls it before comparison/submission. Pointers and Observation describe its result.
**Execution.** Runs after target exchange.
**Impact.** Adding a comparison input that is removed can affect evidence completeness.

### [agent/src/main/java/com/invariant/agent/TargetRequest.java](../../agent/src/main/java/com/invariant/agent/TargetRequest.java)

**File classification.** Source, Java.
**Purpose.** Construct a target request with a validated destination and local auth.
**Creation.** Checked in with milestone commit `5c43410`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** prepare builds path, query and headers from validated input. address/disallowed enforce destination constraints. Credentials come from allowed environment refs and are tracked for echo suppression.
**Relationships.** LocalExecutor uses it and passes known secrets to ResponseRedactor.
**Execution.** Per attempt before network exchange.
**Impact.** Check base URL, allowedHosts, allowPrivate and secret names.

## Shared comparison and fixture library

### [comparison/src/main/java/com/invariant/comparison/ComparisonPolicy.java](../../comparison/src/main/java/com/invariant/comparison/ComparisonPolicy.java)

**File classification.** Source, Java.
**Purpose.** Declare comparison knobs.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** Record holds expected status, compared headers, ignored paths, tolerance, value severity and array overrides, with nested array policy/order types and defaults where normalized upstream.
**Relationships.** Parsed from fixture revision by agent and backend; comparator consumes it.
**Execution.** Library type.
**Impact.** Change format/version deliberately when making incompatible policy changes.

### [comparison/src/main/java/com/invariant/comparison/DeterministicComparator.java](../../comparison/src/main/java/com/invariant/comparison/DeterministicComparator.java)

**File classification.** Source, Java.
**Purpose.** Produce canonical findings and evidence completeness.
**Creation.** Checked in with milestone commit `5c43410`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** evaluate composes status/header/schema/body/testbed checks. Recursion handles object changes, types, tolerance and array order. Keyed and multiset helpers make policy treatment explicit.
**Relationships.** LocalExecutor and ExecutionService run it with sanitized Observation and optional compiled schema.
**Execution.** Library call.
**Impact.** Reproduce with a fixed pair and pinned policy before changing recursion or pointer order.

### [comparison/src/main/java/com/invariant/comparison/Finding.java](../../comparison/src/main/java/com/invariant/comparison/Finding.java)

**File classification.** Source, Java.
**Purpose.** Wire and model a comparison finding.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** Record stores rule ID, severity, pointer, message and optional expected/actual content. Severity enum defines blocking and evidence categories.
**Relationships.** Comparator returns findings, ExecutionService writes and RunReadService/CasePanels expose them.
**Execution.** Data loaded per result.
**Impact.** Keep pointer/rule stable or explicitly version behavior when changing it.

### [comparison/src/main/java/com/invariant/comparison/Observation.java](../../comparison/src/main/java/com/invariant/comparison/Observation.java)

**File classification.** Source, Java.
**Purpose.** Represent a sanitized HTTP observation.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** Record expresses status, selected headers, body state, normalized body, elapsed milliseconds and redacted paths/headers. Typed states distinguish missing, unsupported and malformed evidence.
**Relationships.** ResponseRedactor creates it, comparator and RunEvidence consume it.
**Execution.** Library type.
**Impact.** Incorrectly supplying raw bytes or using JSON null for missing can invalidate safety or comparison.

### [comparison/src/main/java/com/invariant/comparison/Pointers.java](../../comparison/src/main/java/com/invariant/comparison/Pointers.java)

**File classification.** Source, Java.
**Purpose.** JSON Pointer utilities.
**Creation.** Checked in with milestone commit `5c43410`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** valid accepts root/escaped paths, token escapes a key, child appends a segment, covers checks ancestry for redaction or matching.
**Relationships.** Comparator, redactor and schema parsing build stable field locations.
**Execution.** Library call.
**Impact.** Preserve tilde-before-slash escape ordering and segment boundaries.

### [comparison/src/main/java/com/invariant/comparison/ResponseSchema.java](../../comparison/src/main/java/com/invariant/comparison/ResponseSchema.java)

**File classification.** Source, Java.
**Purpose.** Compile a safe subset of Draft 2020-12 evaluation.
**Creation.** Checked in with milestone commit `5c43410`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** compile validates authored schema, visits permitted child positions, constructs local reference edges and computes budget. RE2/J handles allowed regex patterns.
**Relationships.** FixtureSchema, LocalTask and ExecutionService use the same compiler and networknt validator.
**Execution.** Library call.
**Impact.** Unsupported external references, cycles or costly shapes are authoring errors.

### [comparison/src/main/java/com/invariant/fixture/Fixture.java](../../comparison/src/main/java/com/invariant/fixture/Fixture.java)

**File classification.** Source, Java.
**Purpose.** Shared fixture format model.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** Record collects name, request, policy, schema and mandatory status. The separate FORMAT_VERSION constant is used by the CLI.
**Relationships.** Depends on FixtureRequest, JSON schema representation and ComparisonPolicy.
**Execution.** Data type.
**Impact.** Changes affect wire compatibility, authoring examples and agent claims.

### [comparison/src/main/java/com/invariant/fixture/FixtureRequest.java](../../comparison/src/main/java/com/invariant/fixture/FixtureRequest.java)

**File classification.** Source, Java.
**Purpose.** Shared HTTP request model.
**Creation.** Checked in with milestone commit `98c1856`. The production source path follows its Java package. Maven compiles it into the owning module.
**Code explanation.** Record uses method, path, ordered query, typed literal/secret headers and optional JSON body. Nested records preserve query order and declare value kinds.
**Relationships.** Fixture and LocalTask use it; TargetRequest turns it into a bounded HTTP request.
**Execution.** Data type.
**Impact.** Preserve duplicate query names and distinguish explicit JSON null from absence.

## Frontend workspace

### [frontend/index.html](../../frontend/index.html)

**File classification.** Configuration and page entry.
**Purpose.** HTML host page.
**Creation.** Checked in with milestone commit `98c1856`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** Defines metadata, the root mount point and a module script for src/main.tsx.
**Relationships.** Vite uses it in development and rewrites asset references in production.
**Execution.** Browser loads it.
**Impact.** Opening the file directly omits Vite transformation and proxy support.

### [frontend/package-lock.json](../../frontend/package-lock.json)

**File classification.** Generated dependency metadata.
**Purpose.** Reproducible frontend dependency graph.
**Creation.** Checked in with milestone commit `98c1856`. npm generated it alongside the dependency manifest.
**Code explanation.** Records npm's exact resolved versions, URLs, platforms and integrity values for direct and transitive dependencies.
**Relationships.** npm ci reads it alongside package.json; the npm resolver generates/updates it.
**Execution.** Consumed during dependency install.
**Impact.** Do not hand-edit integrity fields; compare manifest and lockfile when npm ci fails.

### [frontend/package.json](../../frontend/package.json)

**File classification.** Configuration.
**Purpose.** Declare npm dependencies and scripts.
**Creation.** Checked in with milestone commit `98c1856`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** Lists runtime React/font deps, type declarations, Vite/TS and browser automation, plus node engine and dev/build/preview/smoke scripts.
**Relationships.** npm reads it to install packages and launches Vite or the browser script.
**Execution.** Run npm commands from root with --prefix frontend or inside frontend.
**Impact.** Check Node compatibility after dependency changes.

### [frontend/src/AgentPanel.tsx](../../frontend/src/AgentPanel.tsx)

**File classification.** Source, React.
**Purpose.** Agent inventory and member management.
**Creation.** Checked in with milestone commit `488078b`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** Displays scoped agent status, one-time enrollment display, selected environment bindings and confirmed revocation. Loads results and status with the shared resource hooks.
**Relationships.** Calls ExecutionController inventory and AgentController's conditional management routes.
**Execution.** Browser panel.
**Impact.** Missing dispatcher or stale ETag can affect binding controls; never expose the issued credential in a screenshot.

### [frontend/src/App.tsx](../../frontend/src/App.tsx)

**File classification.** Source, React.
**Purpose.** Workspace shell and sign-in.
**Creation.** Checked in with milestone commit `98c1856`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** App restores tab CSRF state, SignIn creates the local session, Workspace selects the project and panel and observes heading replacement for focus.
**Relationships.** Imports navigation, Api, shared hooks and panel components. main.tsx mounts it after browser launch.
**Execution.** Loaded in the browser.
**Impact.** Blank pages or unexpected landing views warrant inspecting URL query state and project availability.

### [frontend/src/BaselinePanels.tsx](../../frontend/src/BaselinePanels.tsx)

**File classification.** Source, React.
**Purpose.** Baseline list, review, approval and retirement.
**Creation.** Checked in with milestone commit `488078b`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** Baselines renders a paginated list, ApprovalChanges compares available prior snapshots, and BaselineDetail gates the approval form on readiness and explicit confirmation.
**Relationships.** Uses CaseList/TestbedDetails and baseline API results; schedule routes come from RunPanels.
**Execution.** Browser panel.
**Impact.** A completed run alone cannot enable approval; check evidenceComplete and approval state.

### [frontend/src/CasePanels.tsx](../../frontend/src/CasePanels.tsx)

**File classification.** Source, React.
**Purpose.** Case list, findings, attempts and evidence.
**Creation.** Checked in with milestone commit `488078b`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** CaseList paginates and filters. Reviews submits dispositions. compareJson uses escaped pointer paths and mask context. CaseDetail opens EvidenceDrawer for a specific finding.
**Relationships.** Uses run and baseline APIs and the shared Modal and navigation. Drawer uses browser focus semantics.
**Execution.** Browser panel.
**Impact.** Distinguish a presentation diff from canonical findings; inspect finding ID, URL and status if detail fails.

### [frontend/src/EnvironmentPanel.tsx](../../frontend/src/EnvironmentPanel.tsx)

**File classification.** Source, React.
**Purpose.** Create, edit and retire environments.
**Creation.** Checked in with milestone commit `98c1856`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** Tracks a draft with string input for allowlisted hosts/secret names, serializes settings and retains ETag for edits and retirement.
**Relationships.** Uses Api and EnvironmentController. App opens it in selected project context.
**Execution.** Browser panel.
**Impact.** Environment alias and role are routing settings; actual private target mapping and secrets belong on the agent.

### [frontend/src/FixturePanel.tsx](../../frontend/src/FixturePanel.tsx)

**File classification.** Source, React.
**Purpose.** Fixture collection, edit and history.
**Creation.** Checked in with milestone commit `98c1856`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** Editor offers structured fields and raw JSON. FixturePanel maintains draft, revision/history and filter state; useWrite and pendingFocus sequence validation and focus after the disabled fieldset re-enables.
**Relationships.** Uses validation, create, revisions and retire endpoints. Opens ImportPanel via App.
**Execution.** Browser panel.
**Impact.** Unsaved data can exist only in the current form. Test focus after real server validation.

### [frontend/src/HealthPanel.tsx](../../frontend/src/HealthPanel.tsx)

**File classification.** Source, React.
**Purpose.** Live upstream health display.
**Creation.** Checked in with milestone commit `98c1856`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** Fetches the proxied actuator health endpoint and maps checking, healthy, unhealthy and unavailable as distinct states.
**Relationships.** Mounted in Settings by App. Vite proxy forwards it to Actuator.
**Execution.** Browser panel.
**Impact.** An upstream proxy failure and unhealthy API should lead to separate debugging.

### [frontend/src/ImportPanel.tsx](../../frontend/src/ImportPanel.tsx)

**File classification.** Source, React.
**Purpose.** Human confirmation of ready import rows.
**Creation.** Checked in with milestone commit `98c1856`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** Reads a file, pasted text or sample. Creates a preview, shows row issues/counts, retains commit key on stable retry and reports imported/skipped counts.
**Relationships.** FixtureImportController implements both calls. App refreshes fixtures after success.
**Execution.** Browser panel.
**Impact.** New input needs a new preview. Expired/stale preview requires explicit re-preview.

### [frontend/src/ProjectPanel.tsx](../../frontend/src/ProjectPanel.tsx)

**File classification.** Source, React.
**Purpose.** Project setup and edit form.
**Creation.** Checked in with milestone commit `98c1856`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** New/edit populate draft defaults, save through POST/PATCH, display issues, and confirm mutation opt-in. Environments button routes into a project's setup.
**Relationships.** App owns project selection. ProjectController persists changes.
**Execution.** Browser panel.
**Impact.** Project settings govern ceilings; inspect current ETag before submitting a fresh edit.

### [frontend/src/RunPanels.tsx](../../frontend/src/RunPanels.tsx)

**File classification.** Source, React.
**Purpose.** Dashboard, scheduling, live progress and history.
**Creation.** Checked in with milestone commit `488078b`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** OverviewPanel and RunHistory render summaries/filters. RunDetail polls and offers sanitized exports. SchedulePanel collects environment, approved baseline, commit and testbed. ReplayAgain loads and prefills the source metadata.
**Relationships.** Uses ExecutionController run, overview, baseline and report endpoints and CaseList for results.
**Execution.** Browser panel.
**Impact.** Distinguish queued, terminal and current polling error. Exact retry uses stable intent keys.

### [frontend/src/api.ts](../../frontend/src/api.ts)

**File classification.** Source, TypeScript.
**Purpose.** HTTP adapter and authoring wire types.
**Creation.** Checked in with milestone commit `98c1856`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** Api.request sets Content-Type, CSRF, If-Match and key; fetchWorkspace distinguishes offline, cancellation and transport errors; download saves bytes via an object URL.
**Relationships.** All member panels share same-origin proxy and ApiError. Types mirror the authoring JSON shapes.
**Execution.** Called by views in the browser.
**Impact.** Use network inspector to compare cookie, path, status and response shape.

### [frontend/src/execution.ts](../../frontend/src/execution.ts)

**File classification.** Source, TypeScript.
**Purpose.** Execution wire model.
**Creation.** Checked in with milestone commit `488078b`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** Declares types for testbed, agent, baseline, run, observation, finding, result, review and overview. activeRun classifies QUEUED/RUNNING.
**Relationships.** Consumed by run, baseline, agent and case panels. Fields follow backend JSON projections.
**Execution.** Types are erased by the build.
**Impact.** A server shape mismatch can compile; inspect runtime response.

### [frontend/src/main.tsx](../../frontend/src/main.tsx)

**File classification.** Source, React.
**Purpose.** Frontend entry point.
**Creation.** Checked in with milestone commit `98c1856`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** Imports React DOM and local fonts/styles, then mounts App with the root element.
**Relationships.** index.html loads it, Vite transforms it and bundles CSS and fonts.
**Execution.** Loaded once by the site entry.
**Impact.** Root ID or asset import errors can blank every route.

### [frontend/src/navigation.ts](../../frontend/src/navigation.ts)

**File classification.** Source, TypeScript.
**Purpose.** URL-driven app navigation.
**Creation.** Checked in with milestone commit `488078b`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** useNavigation reads query state, merges/pushes browser history, listens to popstate and dispatches a cancelable navigation event. changePage clears prior detail keys.
**Relationships.** App and panels share Navigation; FixturePanel can prevent discard.
**Execution.** Runs with click/back events; filter and finding state should survive intended navigation.
**Impact.** Check query/cursor pairing on surprises.

### [frontend/src/styles.css](../../frontend/src/styles.css)

**File classification.** Source, CSS.
**Purpose.** Shared tokens and responsive UI.
**Creation.** Checked in with milestone commit `98c1856`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** Custom properties set dark palette, type and spacing. Grid/nav, table and dialog rules adapt layout to smaller viewports; status and focus styles expose feedback.
**Relationships.** main.tsx imports it and components attach semantic classes.
**Execution.** Bundled by Vite.
**Impact.** Test viewport overflow and keyboard focus before changing layout or clip behavior.

### [frontend/src/ui.tsx](../../frontend/src/ui.tsx)

**File classification.** Source, React.
**Purpose.** Common async and accessibility behavior.
**Creation.** Checked in with milestone commit `98c1856`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** useResource handles AbortController, deferred refresh and stale errors. usePage integrates opaque cursors into URLs. useWrite tracks retries. Modal, Link and focus helpers coordinate accessibility.
**Relationships.** Imported across panels and App. Native dialog and fetch/browser focus complete the behavior.
**Execution.** Browser-only hooks.
**Impact.** Conditional hook order, stale fetches or focusing a disabled element can break state transitions.

### [frontend/tsconfig.json](../../frontend/tsconfig.json)

**File classification.** Configuration.
**Purpose.** Define TypeScript type and module constraints.
**Creation.** Checked in with milestone commit `98c1856`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** ES2022/DOM, ES modules, Bundler resolution, strict typing and noEmit separate type-check from Vite output.
**Relationships.** tsc reads it for build, and editor tooling uses project settings.
**Execution.** Loaded by compiler.
**Impact.** Target or module changes may break browser or Vite interpretation.

### [frontend/vite.config.ts](../../frontend/vite.config.ts)

**File classification.** Configuration, TypeScript.
**Purpose.** Host/proxy/bundle configuration.
**Creation.** Checked in with milestone commit `98c1856`. The frontend directory groups npm/Vite configuration and browser sources by their build scope.
**Code explanation.** React plugin enables JSX and refresh. INVARIANT_BACKEND_URL selects upstream for API and health. Server and preview bind to loopback and require a free port.
**Relationships.** Vite loads it in npm dev/build/preview; Node supplies CA configuration.
**Execution.** Validate backend origin and trust if UI serves but sign-in fails.
**Impact.** Check the owning component and inputs described above if the file is missing or misconfigured.

## Smoke checks

### [scripts/smoke-agent.py](../../scripts/smoke-agent.py)

**File classification.** Test, Python.
**Purpose.** Standalone target execution smoke.
**Creation.** Checked in with milestone commit `5c43410`. Hand-maintained smoke entry point in the root script directory for cross-component access.
**Code explanation.** Starts loopback HTTP server, constructs claim/mapping files, launches JAR and inspects typed observations and failures.
**Relationships.** Needs packaged agent and JDK, with no backend required.
**Execution.** Run python3 scripts/smoke-agent.py after packaging.
**Impact.** Compare typed body state, pointers and mock request count.

### [scripts/smoke-browser.mjs](../../scripts/smoke-browser.mjs)

**File classification.** Test, Node ES module.
**Purpose.** Browser acceptance.
**Creation.** Checked in with milestone commit `488078b`. Hand-maintained smoke entry point in the root script directory for cross-component access.
**Code explanation.** Playwright Core creates records, mocks controlled target, drives Java CLI, checks states, responsive actions, exact diff, downloads and focus interactions.
**Relationships.** Needs frontend dependencies, Vite, local HTTPS backend, Kafka and fresh DB. Java trust store is used by child processes.
**Execution.** Run npm --prefix frontend run smoke:browser.
**Impact.** Read printed stage and screenshot directory when a locator or API fails.

### [scripts/smoke-capture-review.py](../../scripts/smoke-capture-review.py)

**File classification.** Test, Python.
**Purpose.** Local controller capture and replay smoke.
**Creation.** Checked in with milestone commit `2bb32c6`. Hand-maintained smoke entry point in the root script directory for cross-component access.
**Code explanation.** Creates a controlled setup, approves with competing attempts, asserts immutable replay, disposition audit and missing-evidence guards.
**Relationships.** Needs local direct mode PostgreSQL backend and packaged agent. Starts a temporary target.
**Execution.** Run python3 scripts/smoke-capture-review.py.
**Impact.** Verify dispatch is disabled before diagnosing missing claim route.

### [scripts/smoke-fixture-import.py](../../scripts/smoke-fixture-import.py)

**File classification.** Test, Python.
**Purpose.** Preview/confirmation smoke.
**Creation.** Checked in with milestone commit `98c1856`. Hand-maintained smoke entry point in the root script directory for cross-component access.
**Code explanation.** Reads committed JSON fixture example and checks six ready, two duplicates, two invalid, concurrent exact commit and rollback on stale preview.
**Relationships.** Requires local session and running backend. Calls FixtureImportController.
**Execution.** From root run python3 scripts/smoke-fixture-import.py against disposable data.
**Impact.** Check the owning component and inputs described above if the file is missing or misconfigured.

### [scripts/smoke-fixtures.py](../../scripts/smoke-fixtures.py)

**File classification.** Test, Python.
**Purpose.** Fixture API and history smoke.
**Creation.** Checked in with milestone commit `98c1856`. Hand-maintained smoke entry point in the root script directory for cross-component access.
**Code explanation.** Uses urllib and cookie jar. Asserts policy/path errors, canonical retries, concurrency, history pages, retirement and mutation normalization.
**Relationships.** Calls FixtureController against PostgreSQL-backed API.
**Execution.** Run python3 scripts/smoke-fixtures.py.
**Impact.** Timeout before fixture stage can be wrong backend or failed login.

### [scripts/smoke-hybrid.py](../../scripts/smoke-hybrid.py)

**File classification.** Test, Python.
**Purpose.** Durable remote workflow smoke.
**Creation.** Checked in with milestone commit `2bb32c6`. Hand-maintained smoke entry point in the root script directory for cross-component access.
**Code explanation.** Issues scoped agents, works through HTTPS and starts mock target. Asserts lease recovery, conflict/retry/deadline behavior and optional outage markers.
**Relationships.** Requires HTTPS backend, Compose broker/data and JAR. Can coordinate late Kafka and Redis outage.
**Execution.** Run python3 scripts/smoke-hybrid.py.
**Impact.** Output distinguishes routing, stale ownership and uncertain mutation.

### [scripts/smoke-projects.sh](../../scripts/smoke-projects.sh)

**File classification.** Test, Bash.
**Purpose.** Config API smoke.
**Creation.** Checked in with milestone commit `98c1856`. Hand-maintained smoke entry point in the root script directory for cross-component access.
**Code explanation.** Prompts for or consumes the local key, signs in and checks requests using curl/jq, including stale environment tag and retirement.
**Relationships.** Requires real local backend and PostgreSQL; reads exported backend URL and key.
**Execution.** Run bash scripts/smoke-projects.sh.
**Impact.** Inspect first nonmatching status and correlation ID.

## Project and contract documentation

### [AGENTS.md](../../AGENTS.md)

**File classification.** Documentation.
**Purpose.** Contributor instructions.
**Creation.** Checked in with milestone commit `98c1856`. Maintained as a repository reference alongside its corresponding feature or contract.
**Code explanation.** Sets scope, style, verification and diagram/prototype references for the repository.
**Relationships.** Read by collaborators before making changes.
**Execution.** Contributor workflow, independent of application startup.
**Impact.** Check the owning component and inputs described above if the file is missing or misconfigured.

### [README.md](../../README.md)

**File classification.** Documentation.
**Purpose.** Operational landing page.
**Creation.** Checked in with milestone commit `98c1856`. Maintained as a repository reference alongside its corresponding feature or contract.
**Code explanation.** Links current status, study guide, direct and HTTPS commands and smoke instructions.
**Relationships.** Read from clone before running the workspace.
**Execution.** Incorrect ports or mismatched keys cause startup/smoke problems.
**Impact.** Check the owning component and inputs described above if the file is missing or misconfigured.

### [docs/api/agent-contract.md](../../docs/api/agent-contract.md)

**File classification.** Documentation.
**Purpose.** Agent protocol and local mapping instructions.
**Creation.** Checked in with milestone commit `98c1856`. Maintained as a repository reference alongside its corresponding feature or contract.
**Code explanation.** Describes credential types, claim lease, attempt writes, worker commands and recovery boundaries.
**Relationships.** Compare with AgentController, AgentProtocol and Java agent.
**Execution.** Referenced while configuring workers.
**Impact.** Wrong mode or certificate trust can block enrollment.

### [docs/api/openapi.json](../../docs/api/openapi.json)

**File classification.** Documentation, machine-readable contract.
**Purpose.** OpenAPI route and schema definitions.
**Creation.** Checked in with milestone commit `98c1856`. Maintained as a repository reference alongside its corresponding feature or contract.
**Code explanation.** Contains paths, parameters, required headers, error responses, data shapes and security schemes, including planned operations.
**Relationships.** Used for design and JSON checks. No runtime framework generates routes from it.
**Execution.** Run python3 -m json.tool to check syntax.
**Impact.** Compare actual controller and response shapes for compatibility.

### [docs/api/rest-contract.md](../../docs/api/rest-contract.md)

**File classification.** Documentation.
**Purpose.** REST contract.
**Creation.** Checked in with milestone commit `98c1856`. Maintained as a repository reference alongside its corresponding feature or contract.
**Code explanation.** Documents paths, auth, statuses, tags, idempotency, filters, evidence and future routes. Runtime availability notes clarify profiles.
**Relationships.** Compare with OpenAPI and owning Java controllers.
**Execution.** Use for API implementation/clients.
**Impact.** Profiling and prospective routes matter when interpreting route availability.

### [docs/contracts/redaction-rules.md](../../docs/contracts/redaction-rules.md)

**File classification.** Documentation.
**Purpose.** Sanitized evidence contract.
**Creation.** Checked in with milestone commit `98c1856`. Maintained as a repository reference alongside its corresponding feature or contract.
**Code explanation.** Defines target header/body handling, typed evidence states and future diagnostic safety requirements.
**Relationships.** ResponseRedactor and RunEvidence are the code entry points.
**Execution.** Read before altering evidence.
**Impact.** Test credential canaries and mandatory-case completeness.

### [docs/contracts/state-transitions.md](../../docs/contracts/state-transitions.md)

**File classification.** Documentation.
**Purpose.** Lifecycle contract.
**Creation.** Checked in with milestone commit `98c1856`. Maintained as a repository reference alongside its corresponding feature or contract.
**Code explanation.** Records draft/approved/retired states, task attempts, review and verdict precedence across milestones.
**Relationships.** ExecutionService, AgentProtocol and BaselineService implement the functional subset.
**Execution.** Follow runtime audit for P1/production state boundaries.
**Impact.** Check the owning component and inputs described above if the file is missing or misconfigured.

### [docs/database/README.md](../../docs/database/README.md)

**File classification.** Documentation.
**Purpose.** Explain relational relationships and write boundaries.
**Creation.** Checked in with milestone commit `98c1856`. Maintained as a repository reference alongside its corresponding feature or contract.
**Code explanation.** Documents DDL, active schema groups, PostgreSQL locks and planned retention.
**Relationships.** Companion to migrations, schema.sql and architecture walkthrough.
**Execution.** Read when changing a transaction.
**Impact.** Code and Flyway determine actual behavior.

### [docs/database/schema.sql](../../docs/database/schema.sql)

**File classification.** Documentation, executable scratch SQL.
**Purpose.** Combined physical model for scratch review.
**Creation.** Checked in with milestone commit `98c1856`. Maintained as a repository reference alongside its corresponding feature or contract.
**Code explanation.** Runs in one transaction, creates the schema, tables, foreign keys, indexes and triggers including V2's counter.
**Relationships.** Flyway migrations provide live versioning. Scratch psql can validate the model independently.
**Execution.** Execute only in a fresh scratch database.
**Impact.** Re-running against populated app tables will hit existing objects.

### [docs/formats/README.md](../../docs/formats/README.md)

**File classification.** Documentation.
**Purpose.** Fixture and policy input authoring.
**Creation.** Checked in with milestone commit `98c1856`. Maintained as a repository reference alongside its corresponding feature or contract.
**Code explanation.** Defines supported relative paths, ordered query, header refs, schema and comparison/redaction rules.
**Relationships.** FixtureValidator, shared models and local agent parse these shapes.
**Execution.** Use samples then validate through the project API.
**Impact.** Rules may have both format and project-level constraints.

### [docs/formats/fixtures.example.json](../../docs/formats/fixtures.example.json)

**File classification.** Documentation, sample JSON.
**Purpose.** Reference fixture suite.
**Creation.** Checked in with milestone commit `98c1856`. Maintained as a repository reference alongside its corresponding feature or contract.
**Code explanation.** Demonstrates representative requests/schema/policy data for learning and import.
**Relationships.** Documented by formats README and can feed fixture authoring.
**Execution.** Use as input data.
**Impact.** Validate project-level mutation or redaction settings before interpreting rejected rows.

### [docs/formats/fixtures.import-example.json](../../docs/formats/fixtures.import-example.json)

**File classification.** Documentation, sample JSON.
**Purpose.** Ten-row preview exercise.
**Creation.** Checked in with milestone commit `98c1856`. Maintained as a repository reference alongside its corresponding feature or contract.
**Code explanation.** Contains six distinct valid entries, two duplicates, an absolute/invalid path and an invalid pointer row.
**Relationships.** ImportPanel and smoke-fixture-import.py use this input.
**Execution.** Preview before committing.
**Impact.** In a populated project preexisting names can change duplicate counts.

### [docs/formats/redaction-policy.example.json](../../docs/formats/redaction-policy.example.json)

**File classification.** Documentation, sample JSON.
**Purpose.** Example removal policy.
**Creation.** Checked in with milestone commit `98c1856`. Maintained as a repository reference alongside its corresponding feature or contract.
**Code explanation.** Shows header and body removal lists for authored policy structure.
**Relationships.** Format doc and redaction contract describe value semantics.
**Execution.** Reference input.
**Impact.** Compare rules against mandatory comparison fields before capture.

### [docs/implementation-plan.md](../../docs/implementation-plan.md)

**File classification.** Documentation.
**Purpose.** Original phase requirements and exit checks.
**Creation.** Checked in with milestone commit `98c1856`. Maintained as a repository reference alongside its corresponding feature or contract.
**Code explanation.** Maps PRD functional requirements, dependencies and exit checks to Parts 1 through 7; current status links to the audit.
**Relationships.** Used for sequencing and scope decisions.
**Execution.** Review before taking on the next part.
**Impact.** Use audit evidence when declaring completion.

### [docs/implementation-status.md](../../docs/implementation-status.md)

**File classification.** Documentation.
**Purpose.** Current audit and known gaps.
**Creation.** Written during the documentation audit. Maintained as a repository reference alongside its corresponding feature or contract.
**Code explanation.** Owns status vocabulary, requirement traceability, debt and actual test observations at the audited commit.
**Relationships.** Linked from README and plan.
**Execution.** Update after retesting significant changes.
**Impact.** Status distinguishes proven entry-point behavior from planned architecture.

### [docs/prototype-browser-review.md](../../docs/prototype-browser-review.md)

**File classification.** Documentation.
**Purpose.** Historical design preview audit.
**Creation.** Checked in with milestone commit `98c1856`. Maintained as a repository reference alongside its corresponding feature or contract.
**Code explanation.** Records interactions exercised in the static desktop/tablet/mobile exports and preview-specific gaps.
**Relationships.** Read with freeze and implementation plan when comparing UI intent.
**Execution.** Historical document, with separate verification for the real React app.
**Impact.** Check the owning component and inputs described above if the file is missing or misconfigured.

## Product and design references

| File | Classification, purpose and lifecycle |
| --- | --- |
| [docs/Invariant — Architecture Design Document (ADD v1.0).md](../../docs/Invariant%20%E2%80%94%20Architecture%20Design%20Document%20%28ADD%20v1.0%29.md) | Documentation, Markdown source. Architecture design and future deployment blueprint. First tracked in `98c1856`. Read it during planning; application processes do not load it. Keep the printable copy and the design baseline distinct from the current runtime companion. |
| [docs/Invariant — Architecture Design Document (ADD v1.0).pdf](../../docs/Invariant%20%E2%80%94%20Architecture%20Design%20Document%20%28ADD%20v1.0%29.pdf) | Documentation, PDF distribution copy. Architecture design and future deployment blueprint. First tracked in `98c1856`. Read it during planning; application processes do not load it. Keep the printable copy and the design baseline distinct from the current runtime companion. |
| [docs/Invariant — Product Requirements Document (MVP).md](../../docs/Invariant%20%E2%80%94%20Product%20Requirements%20Document%20%28MVP%29.md) | Documentation, Markdown source. Product acceptance and priority baseline. First tracked in `98c1856`. Read it during planning; application processes do not load it. Keep the printable copy and the design baseline distinct from the current runtime companion. |
| [docs/Invariant — Product Requirements Document (MVP).pdf](../../docs/Invariant%20%E2%80%94%20Product%20Requirements%20Document%20%28MVP%29.pdf) | Documentation, PDF distribution copy. Product acceptance and priority baseline. First tracked in `98c1856`. Read it during planning; application processes do not load it. Keep the printable copy and the design baseline distinct from the current runtime companion. |
| [design/stitch_invariant_api_platform_ui/UI-UX-Freeze.md](../../design/stitch_invariant_api_platform_ui/UI-UX-Freeze.md) | Prototype reference, first tracked at this path in `98c1856`. Defines flow, accessibility, responsive states and approval/recovery interactions. Serve the prototype tree for inspection and use frontend/src for live UI behavior. |
| [design/stitch_invariant_api_platform_ui/invariant_design_system.md](../../design/stitch_invariant_api_platform_ui/invariant_design_system.md) | Prototype reference, first tracked at this path in `98c1856`. Defines visual tokens and component intent used as reference for React. Serve the prototype tree for inspection and use frontend/src for live UI behavior. |
| [design/stitch_invariant_api_platform_ui/invariant.css](../../design/stitch_invariant_api_platform_ui/invariant.css) | Prototype reference, first tracked at this path in `98c1856`. Shared prototype layout, tokens and responsive styling, loaded by static screen HTML. Serve the prototype tree for inspection and use frontend/src for live UI behavior. |
| [design/stitch_invariant_api_platform_ui/invariant.js](../../design/stitch_invariant_api_platform_ui/invariant.js) | Prototype reference, first tracked at this path in `98c1856`. Shared preview behavior loaded by static HTML, including simulated state transitions. Serve the prototype tree for inspection and use frontend/src for live UI behavior. |

The 54 tracked `code.html` exports are parallel desktop, tablet and mobile prototype inputs. Each entry below loads prototype CSS and JavaScript when opened from a root static server. Select a screen family and compare its browser behavior with the corresponding React panel. Removing an export breaks design reference links for that size. The checkout does not maintain the original generation commands for these exports.

| Screen family | Static files |
| --- | --- |
| 01 overview | [01_overview_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/01_overview_desktop_1440_1000/code.html), [01_overview_mobile_390_844](../../design/stitch_invariant_api_platform_ui/01_overview_mobile_390_844/code.html), [01_overview_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/01_overview_tablet_834_1194/code.html) |
| 02 projects | [02_projects_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/02_projects_desktop_1440_1000/code.html), [02_projects_mobile_390_844](../../design/stitch_invariant_api_platform_ui/02_projects_mobile_390_844/code.html), [02_projects_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/02_projects_tablet_834_1194/code.html) |
| 03 project config | [03_project_config_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/03_project_config_desktop_1440_1000/code.html), [03_project_config_mobile_390_844](../../design/stitch_invariant_api_platform_ui/03_project_config_mobile_390_844/code.html), [03_project_config_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/03_project_config_tablet_834_1194/code.html) |
| 04 test cases | [04_test_cases_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/04_test_cases_desktop_1440_1000/code.html), [04_test_cases_mobile_390_844](../../design/stitch_invariant_api_platform_ui/04_test_cases_mobile_390_844/code.html), [04_test_cases_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/04_test_cases_tablet_834_1194/code.html) |
| 05 request editor | [05_request_editor_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/05_request_editor_desktop_1440_1000/code.html), [05_request_editor_mobile_390_844](../../design/stitch_invariant_api_platform_ui/05_request_editor_mobile_390_844/code.html), [05_request_editor_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/05_request_editor_tablet_834_1194/code.html) |
| 06 baselines | [06_baselines_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/06_baselines_desktop_1440_1000/code.html), [06_baselines_mobile_390_844](../../design/stitch_invariant_api_platform_ui/06_baselines_mobile_390_844/code.html), [06_baselines_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/06_baselines_tablet_834_1194/code.html) |
| 07 baseline review | [07_baseline_review_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/07_baseline_review_desktop_1440_1000/code.html), [07_baseline_review_mobile_390_844](../../design/stitch_invariant_api_platform_ui/07_baseline_review_mobile_390_844/code.html), [07_baseline_review_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/07_baseline_review_tablet_834_1194/code.html) |
| 08 run history | [08_run_history_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/08_run_history_desktop_1440_1000/code.html), [08_run_history_mobile_390_844](../../design/stitch_invariant_api_platform_ui/08_run_history_mobile_390_844/code.html), [08_run_history_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/08_run_history_tablet_834_1194/code.html) |
| 09 new replay | [09_new_replay_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/09_new_replay_desktop_1440_1000/code.html), [09_new_replay_mobile_390_844](../../design/stitch_invariant_api_platform_ui/09_new_replay_mobile_390_844/code.html), [09_new_replay_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/09_new_replay_tablet_834_1194/code.html) |
| 10 run details | [10_run_details_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/10_run_details_desktop_1440_1000/code.html), [10_run_details_mobile_390_844](../../design/stitch_invariant_api_platform_ui/10_run_details_mobile_390_844/code.html), [10_run_details_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/10_run_details_tablet_834_1194/code.html) |
| 11 regression analysis | [11_regression_analysis_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/11_regression_analysis_desktop_1440_1000/code.html), [11_regression_analysis_mobile_390_844](../../design/stitch_invariant_api_platform_ui/11_regression_analysis_mobile_390_844/code.html), [11_regression_analysis_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/11_regression_analysis_tablet_834_1194/code.html) |
| 12 settings ci cd | [12_settings_ci_cd_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/12_settings_ci_cd_desktop_1440_1000/code.html), [12_settings_ci_cd_mobile_390_844](../../design/stitch_invariant_api_platform_ui/12_settings_ci_cd_mobile_390_844/code.html), [12_settings_ci_cd_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/12_settings_ci_cd_tablet_834_1194/code.html) |
| 13 live execution | [13_live_execution_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/13_live_execution_desktop_1440_1000/code.html), [13_live_execution_mobile_390_844](../../design/stitch_invariant_api_platform_ui/13_live_execution_mobile_390_844/code.html), [13_live_execution_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/13_live_execution_tablet_834_1194/code.html) |
| 14 interface states | [14_interface_states_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/14_interface_states_desktop_1440_1000/code.html), [14_interface_states_mobile_390_844](../../design/stitch_invariant_api_platform_ui/14_interface_states_mobile_390_844/code.html), [14_interface_states_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/14_interface_states_tablet_834_1194/code.html) |
| 15 json import | [15_json_import_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/15_json_import_desktop_1440_1000/code.html), [15_json_import_mobile_390_844](../../design/stitch_invariant_api_platform_ui/15_json_import_mobile_390_844/code.html), [15_json_import_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/15_json_import_tablet_834_1194/code.html) |
| 16 baseline approval | [16_baseline_approval_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/16_baseline_approval_desktop_1440_1000/code.html), [16_baseline_approval_mobile_390_844](../../design/stitch_invariant_api_platform_ui/16_baseline_approval_mobile_390_844/code.html), [16_baseline_approval_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/16_baseline_approval_tablet_834_1194/code.html) |
| 17 latency comparison | [17_latency_comparison_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/17_latency_comparison_desktop_1440_1000/code.html), [17_latency_comparison_mobile_390_844](../../design/stitch_invariant_api_platform_ui/17_latency_comparison_mobile_390_844/code.html), [17_latency_comparison_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/17_latency_comparison_tablet_834_1194/code.html) |
| 18 ai diagnosis evidence | [18_ai_diagnosis_evidence_desktop_1440_1000](../../design/stitch_invariant_api_platform_ui/18_ai_diagnosis_evidence_desktop_1440_1000/code.html), [18_ai_diagnosis_evidence_mobile_390_844](../../design/stitch_invariant_api_platform_ui/18_ai_diagnosis_evidence_mobile_390_844/code.html), [18_ai_diagnosis_evidence_tablet_834_1194](../../design/stitch_invariant_api_platform_ui/18_ai_diagnosis_evidence_tablet_834_1194/code.html) |

## Generated outputs and local state

| Location | Generator and lifecycle | Impact and debugging |
| --- | --- | --- |
| `backend/target/` | Maven resource/compiler outputs include `classes/` with compiled Java/YAML/SQL, build plugin metadata and `invariant-backend-0.1.0-SNAPSHOT.jar`. Boot repackaging retains an original archive when present. | Launch the Boot executable JAR. Run `./mvnw clean verify` for stale bytecode or migrations. |
| `agent/target/` | Maven compiles classes and Shade packages `invariant-agent-0.1.0-SNAPSHOT.jar` plus the original thin archive. Includes manifest and service resources. | Run the shaded JAR. Missing dependency or wrong main can indicate running the thin original. |
| `comparison/target/` | Maven compiles bytecode and creates `invariant-comparison-0.1.0-SNAPSHOT.jar`. The sibling modules consume it during reactor build. | Library without executable main. Build dependencies with reactor or `-am`. |
| Java `target/maven-status` and `target/maven-archiver` | Maven compiler bookkeeping and archive properties. Test reports would appear when Java test suites are added. | Generated per build. Use source and effective POM when reproducing package contents. |
| `frontend/node_modules/` | npm ci places exact lockfile packages, command shims in `.bin` and local npm metadata. It can be regenerated with the same lockfile. | Missing commands or wrong dependency versions warrant another npm ci and a Node engine check. |
| `frontend/dist/` | Vite build emits index.html, hashed JS/CSS and font assets. TypeScript performs a check without writing JS separately. | Preview serves this tree. Rebuild when code or configuration changes. |
| PostgreSQL named `postgres_data` volume | Docker provisions DB storage. Flyway history and user rows survive ordinary Compose down/up. | Remove only a confirmed disposable volume. Backup and restore are separate from application execution. |
| `.env`, local target mappings and result journals | Developer copies/creates local settings. Agent generates pending result journal for acknowledgement recovery. Its sanitized payload and scope are operational state. | Keep local files under safe permissions and out of Git. A shared, stale or removed journal can break exact receipt recovery. |
| Temporary TLS, mock files and browser screenshots | OpenSSL, keytool and smoke scripts create these in temporary or user-chosen paths. Browser test prints its screenshot directory. | Java/Node/Python trust settings must refer to the matching certificate. Preserve requested screenshots when investigating failures. |

## Annotated source excerpts

### [EntityTag.java](../../backend/src/main/java/com/invariant/api/EntityTag.java)

```java
    public static void require(String supplied, String current) {
        if (supplied == null || supplied.isBlank()) {
            throw new ApiError(428, "PRECONDITION_REQUIRED", "Supply the current ETag in If-Match.");
        }
        // Require a concrete strong tag so a wildcard cannot bypass the version check.
        if (Arrays.stream(supplied.split(",")).map(String::strip).noneMatch(current::equals)) {
            throw new ApiError(412, "STALE_RESOURCE", "Reload the resource and retry with its current ETag.");
        }
    }
```

- The first guard catches a missing or blank conditional header before any update.
- The second guard strips list members and needs one tag matching the current strong tag. A wildcard fails this comparison.
- Obtain the current resource and reconcile the edit when a stale response arrives.

### [ExecutionService.java](../../backend/src/main/java/com/invariant/execution/ExecutionService.java)

```java
        String status = counts[1] > 0 ? "ERROR" : "COMPLETED";
        String verdict = !run.replay() ? null : counts[3] > 0 ? "FAIL" : counts[1] > 0 ? "ERROR"
                : counts[2] > 0 ? "INCONCLUSIVE" : "PASS";
```

- The query above this block counts unsettled tasks, mandatory task errors, mandatory non-PASS cases and blocking case outcomes.
- Status records mandatory execution errors. Capture receives no verdict. For replay the blocker check leads the other verdict conditions.

### [DispatchWorker.java](../../backend/src/main/java/com/invariant/execution/DispatchWorker.java)

```sql
                                UPDATE invariant.execution_tasks t SET dispatch_ready_at=clock_timestamp()
                                FROM invariant.outbox_events o JOIN invariant.runs r
                                  ON (r.project_id,r.id)=(o.project_id,o.run_id)
                                WHERE o.id=:event AND o.project_id=:project AND o.kind='TASK_DISPATCH'
                                  AND (t.project_id,t.id,t.run_id)=(o.project_id,o.task_id,o.run_id)
                                  AND r.completed_at IS NULL AND r.deadline_at > clock_timestamp()
                                  AND t.state='PENDING' AND t.dispatch_ready_at IS NULL
```

- The UPDATE joins the outbox notification to the same project, run and task, restricts delivery to dispatch events and checks the deadline.
- A task already marked ready is outside the predicate. The consumer acknowledges after the transaction completes.

### [V2__agent_claim_windows.sql](../../backend/src/main/resources/db/migration/V2__agent_claim_windows.sql)

```sql
CREATE TABLE invariant.agent_claim_windows (
    project_id uuid NOT NULL,
    agent_id uuid NOT NULL,
    window_start bigint NOT NULL CHECK (window_start >= 0),
    polls integer NOT NULL CHECK (polls > 0),
    PRIMARY KEY (project_id, agent_id),
    FOREIGN KEY (project_id, agent_id) REFERENCES invariant.execution_agents (project_id, id)
);
```

- The composite key makes one counter row per project and agent.
- The foreign key checks that the agent belongs to the same project. A count and window are persisted here only for the database quota path.

### [api.ts](../../frontend/src/api.ts)

```typescript
    if (this.csrf && options.method && options.method !== 'GET') headers.set('X-CSRF-Token', this.csrf);
    if (options.etag) headers.set('If-Match', options.etag);
    if (options.key) headers.set('Idempotency-Key', options.key);
    const response = await this.fetchWorkspace(path, {
      method: options.method ?? 'GET', body, headers, signal: options.signal, credentials: 'same-origin',
    });
    if (!response.ok) {
```

- A member write includes the matching CSRF token, and a versioned edit or retry sends its corresponding conditional headers.
- Same-origin credential handling sends the session cookie through the local Vite proxy.

### [ui.tsx](../../frontend/src/ui.tsx)

```tsx
    const trigger = document.activeElement;
    dialog?.showModal();
    return () => {
      dialog?.close();
      if (trigger instanceof HTMLElement && trigger.isConnected) trigger.focus();
    };
```

- The effect captures the trigger before opening a native modal.
- On unmount, the cleanup closes the dialog and restores focus only if the trigger still belongs to the page.
