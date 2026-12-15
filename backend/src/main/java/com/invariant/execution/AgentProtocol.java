package com.invariant.execution;

import static com.invariant.execution.ExecutionStore.*;

import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import com.invariant.api.EntityTag;
import com.invariant.project.ProjectService;
import com.invariant.project.WorkspaceLimits;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@Service
@ConditionalOnProperty(name="invariant.dispatch.enabled", havingValue="true")
class AgentProtocol {
    private static final Set<String> READINESS_REASONS = Set.of("LOCAL_MAPPING_MISSING","SECRET_REFERENCE_MISSING",
            "TARGET_POLICY_DENIED","MUTATION_ISOLATION_MISSING","PINNED_FORMAT_UNSUPPORTED","EXECUTOR_FAILURE");
    private final SecureRandom random = new SecureRandom();
    private final ExecutionStore store;
    private final ProjectService projects;
    private final ExecutionService execution;
    private final ExecutionRedis redis;
    private final WorkspaceLimits workspaceLimits;

    AgentProtocol(ExecutionStore store, ProjectService projects, ExecutionService execution, ExecutionRedis redis,
                  WorkspaceLimits workspaceLimits) {
        this.store = store;
        this.projects = projects;
        this.execution = execution;
        this.redis = redis;
        this.workspaceLimits = workspaceLimits;
    }

    record Binding(UUID project, UUID id, UUID run, UUID environment, OffsetDateTime expires,
                   OffsetDateTime receiptExpires, OffsetDateTime revoked) {}
    record TaskScope(UUID run, UUID environment) {}

    @Transactional
    public JsonNode issue(UUID addressed, boolean runScoped, String kind, String member, UUID correlation, JsonNode input) {
        UUID project = runScoped ? store.projectOf("run",addressed) : addressed;
        projects.lock(project);
        if (runScoped) {
            ApiInput.object(input,"","name");
        } else {
            ApiInput.object(input,"","name","environmentIds");
        }
        String name = ApiInput.text(input.path("name"),"/name",true).strip();
        if (name.length() > 200) {
            throw ApiError.invalid("/name","AGENT_NAME_TOO_LONG");
        }
        OffsetDateTime now = now();
        OffsetDateTime expires = now.plusMinutes(5);
        UUID run = null;
        UUID environment = null;
        List<UUID> bindings = new ArrayList<>();
        if (runScoped) {
            var chosen = execution.run(project,addressed);
            if (!chosen.replay() || chosen.terminal() || !now.isBefore(chosen.deadline())) {
                throw conflict("RUN_CLOSED","A live replay is required for run-scoped enrollment.");
            }
            run = addressed;
            environment = chosen.environment();
            expires = earlier(expires,chosen.deadline());
            invalidateRunEnrollment(project,run,kind,member,correlation);
            if (execution.run(project,run).terminal()) {
                throw conflict("RUN_CLOSED","Replacing the active agent would close this run.");
            }
        } else {
            for (String id : ApiInput.strings(input.path("environmentIds"),"/environmentIds")) {
                UUID env = ApiInput.id(id);
                if (bindings.contains(env)) {
                    throw ApiError.invalid("/environmentIds","DUPLICATE_ENVIRONMENT");
                }
                boolean retired = store.jdbc.sql("""
                        SELECT retired_at IS NOT NULL FROM invariant.environments WHERE project_id=:project AND id=:id
                        """).param("project",project).param("id",env).query(Boolean.class).optional()
                        .orElseThrow(ApiError::notFound);
                if (retired) {
                    throw conflict("ENVIRONMENT_INELIGIBLE","Choose an active environment.");
                }
                bindings.add(env);
            }
            if (bindings.isEmpty()) {
                throw ApiError.invalid("/environmentIds","ENVIRONMENT_REQUIRED");
            }
        }

        UUID id = UUID.randomUUID();
        String secret = token();
        store.jdbc.sql("""
                INSERT INTO invariant.agent_enrollments
                  (project_id,id,name,credential_digest,scoped_run_id,scoped_environment_id,created_at,expires_at)
                VALUES (:project,:id,:name,:digest,:run,:environment,:now,:expires)
                """).param("project",project).param("id",id).param("name",name).param("digest",digest(secret))
                .param("run",run).param("environment",environment).param("now",now).param("expires",expires).update();
        for (UUID binding : bindings) {
            store.jdbc.sql("""
                    INSERT INTO invariant.agent_enrollment_environments (project_id,enrollment_id,environment_id)
                    VALUES (:project,:id,:environment)
                    """).param("project",project).param("id",id).param("environment",binding).update();
        }
        audit(project,kind,member,"AGENT_ENROLLMENT_ISSUED",id,correlation);
        return JSON.createObjectNode().put("enrollmentId",id.toString()).put("enrollmentCredential",secret)
                .put("expiresAt",timestamp(expires));
    }

    @Transactional
    public JsonNode enroll(String secret, JsonNode input, UUID correlation) {
        ApiInput.object(input,"","agentVersion","protocolVersion");
        protocol(input.path("protocolVersion"));
        String version = version(input);
        byte[] hash = digest(secret);
        UUID project = store.jdbc.sql("SELECT project_id FROM invariant.agent_enrollments WHERE credential_digest=:hash")
                .param("hash",hash).query(UUID.class).optional().orElseThrow(AgentProtocol::invalid);
        projects.lock(project);
        OffsetDateTime now = now();
        record Enrollment(UUID id, String name, UUID run, UUID environment) {}
        Enrollment issued = store.jdbc.sql("""
                SELECT * FROM invariant.agent_enrollments WHERE project_id=:project AND credential_digest=:hash
                    AND consumed_at IS NULL AND invalidated_at IS NULL AND expires_at > :now
                """).param("project",project).param("hash",hash).param("now",now).query((rs,n) ->
                new Enrollment(uuid(rs,"id"),rs.getString("name"),uuid(rs,"scoped_run_id"),uuid(rs,"scoped_environment_id")))
                .optional().orElseThrow(AgentProtocol::invalid);
        OffsetDateTime expires = null;
        if (issued.run() != null) {
            var run = execution.run(project,issued.run());
            if (run.terminal() || !now.isBefore(run.deadline())) {
                throw invalid();
            }
            expires = run.deadline();
        }
        UUID id = UUID.randomUUID();
        String credential = token();
        store.jdbc.sql("""
                INSERT INTO invariant.execution_agents
                  (project_id,id,name,credential_digest,scoped_run_id,scoped_environment_id,protocol_version,
                   agent_version,created_at,expires_at,receipt_expires_at)
                VALUES (:project,:id,:name,:digest,:run,:environment,1,:version,:now,:expires,:receipt)
                """).param("project",project).param("id",id).param("name",issued.name())
                .param("digest",digest(credential)).param("run",issued.run()).param("environment",issued.environment())
                .param("version",version).param("now",now).param("expires",expires)
                .param("receipt",expires == null ? null : expires.plusMinutes(10)).update();
        List<UUID> environments;
        if (issued.environment() == null) {
            environments = store.jdbc.sql("""
                    INSERT INTO invariant.agent_environment_bindings (project_id,agent_id,environment_id)
                    SELECT project_id,:agent,environment_id FROM invariant.agent_enrollment_environments
                    WHERE project_id=:project AND enrollment_id=:enrollment RETURNING environment_id
                    """).param("project",project).param("agent",id).param("enrollment",issued.id()).query(UUID.class).list();
        } else {
            environments = List.of(issued.environment());
        }
        store.jdbc.sql("""
                UPDATE invariant.agent_enrollments SET consumed_at=:now,issued_agent_id=:agent
                WHERE project_id=:project AND id=:id
                """).param("project",project).param("id",issued.id()).param("now",now).param("agent",id).update();
        audit(project,"ENROLLMENT",issued.id().toString(),"AGENT_ENROLLED",id,correlation);
        ObjectNode result = JSON.createObjectNode().put("agentId",id.toString()).put("agentCredential",credential)
                .put("projectId",project.toString()).put("runId",issued.run() == null ? null : issued.run().toString())
                .put("expiresAt",expires == null ? null : timestamp(expires));
        var listed = result.putArray("environmentIds");
        environments.forEach(env -> listed.add(env.toString()));
        return result;
    }

    @Transactional
    public JsonNode heartbeat(String credential, String protocol, JsonNode input) {
        Binding agent = authorize(credential,protocol,false);
        ApiInput.object(input,"","agentVersion","protocolVersion","readiness");
        protocol(input.path("protocolVersion"));
        String version = version(input);
        JsonNode readiness = input.path("readiness");
        if (!readiness.isArray() || readiness.size() > 100) {
            throw ApiError.invalid("/readiness","READINESS_ARRAY_REQUIRED");
        }
        Set<UUID> seen = new HashSet<>();
        OffsetDateTime now = now();
        for (JsonNode entry : readiness) {
            ApiInput.object(entry,"/readiness","environmentId","state","reasonCode");
            UUID env = inputId(entry,"environmentId");
            scope(agent,env,agent.run());
            if (!seen.add(env)) {
                throw ApiError.invalid("/readiness","DUPLICATE_ENVIRONMENT");
            }
            String state = ApiInput.text(entry.path("state"),"/readiness/state",true);
            boolean ready = state.equals("READY");
            String reason = entry.path("reasonCode").asString(null);
            if (ready ? entry.has("reasonCode") : !state.equals("MISCONFIGURED") || reason == null || !READINESS_REASONS.contains(reason)) {
                throw ApiError.invalid("/readiness","INVALID_READINESS");
            }
            store.jdbc.sql("""
                    INSERT INTO invariant.agent_environment_readiness
                       (project_id,agent_id,environment_id,ready,reason_code,reported_at)
                    VALUES (:project,:agent,:environment,:ready,:reason,:now)
                    ON CONFLICT (project_id,agent_id,environment_id) DO UPDATE
                       SET ready=excluded.ready,reason_code=excluded.reason_code,reported_at=excluded.reported_at
                    """).param("project",agent.project()).param("agent",agent.id()).param("environment",env)
                    .param("ready",ready).param("reason",reason).param("now",now).update();
        }
        store.jdbc.sql("""
                UPDATE invariant.execution_agents SET last_seen_at=:now,agent_version=:version
                WHERE project_id=:project AND id=:agent
                """).param("now",now).param("version",version).param("project",agent.project()).param("agent",agent.id()).update();
        return JSON.createObjectNode().put("serverTime",timestamp(now)).put("heartbeatIntervalSeconds",15);
    }

    @Transactional
    public JsonNode claim(String credential, String protocol, JsonNode input, UUID correlation) {
        Binding agent = authorize(credential,protocol,false);
        ApiInput.object(input,"","environmentId","runId","capacity");
        UUID env = inputId(input,"environmentId");
        UUID runId = input.has("runId") ? inputId(input,"runId") : null;
        scope(agent,env,runId);
        if (runId != null) {
            taskScope(agent,runId,env);
        }
        int capacity = ApiInput.number(input.path("capacity"),"/capacity",10);
        OffsetDateTime now = now();
        redis.claimPoll(agent.project(),agent.id(),now);
        var response = JSON.createObjectNode().put("serverTime",timestamp(now)).put("pollAfterMs",1000);
        var claimed = response.putArray("tasks");
        updateSeen(agent,now);
        int occupied = store.jdbc.sql("""
                SELECT count(*) FROM invariant.execution_tasks
                WHERE project_id=:project AND lease_owner_id=:agent AND lease_expires_at > :now
                """).param("project",agent.project()).param("agent",agent.id()).param("now",now).query(Integer.class).single();
        int environmentActive = store.jdbc.sql("""
                SELECT count(*) FROM invariant.execution_tasks t JOIN invariant.runs r
                   ON (r.project_id,r.id)=(t.project_id,t.run_id)
                WHERE t.project_id=:project AND r.environment_id=:environment AND t.lease_expires_at > :now
                """).param("project",agent.project()).param("environment",env).param("now",now).query(Integer.class).single();
        int slots = workspaceLimits.claimCapacity(agent.project(), Math.min(capacity, 10 - occupied));
        if (slots <= 0) {
            return response;
        }
        List<UUID> eligible = store.jdbc.sql("""
                SELECT r.id FROM invariant.runs r WHERE r.project_id=:project AND r.environment_id=:environment
                  AND (CAST(:run AS uuid) IS NULL OR r.id=:run)
                  AND r.completed_at IS NULL AND r.deadline_at > :now AND EXISTS (
                    SELECT 1 FROM invariant.execution_tasks t WHERE (t.project_id,t.run_id)=(r.project_id,r.id)
                    AND t.state='PENDING' AND t.dispatch_ready_at IS NOT NULL)
                ORDER BY r.created_at,r.id LIMIT 64
                """).param("project",agent.project()).param("environment",env).param("run",runId)
                .param("now",now).query(UUID.class).list();
        for (UUID id : eligible) {
            var run = execution.run(agent.project(),id);
            int active = store.jdbc.sql("""
                    SELECT count(*) FROM invariant.execution_tasks WHERE project_id=:project AND run_id=:run
                        AND lease_expires_at > :now
                    """).param("project",agent.project()).param("run",id).param("now",now).query(Integer.class).single();
            int available = Math.min(slots,run.concurrency() - Math.max(active,environmentActive));
            if (available > 0) {
                for (var task : execution.ready(run,available)) {
                    claimed.add(execution.lease(run,task,agent.id(),correlation,30));
                    environmentActive++;
                    slots--;
                }
            }
            if (slots == 0) {
                break;
            }
        }
        return response;
    }

    @Transactional
    public JsonNode renew(String credential, String protocol, UUID taskId, JsonNode fence) {
        Binding agent = authorize(credential,protocol,false);
        TaskScope scope = locate(agent,taskId);
        ApiInput.object(fence,"","attemptNumber","leaseVersion");
        int attempt = ApiInput.number(fence.path("attemptNumber"),"/attemptNumber",3);
        long version = ExecutionService.fence(fence);
        OffsetDateTime now = now();
        OffsetDateTime expiry = store.jdbc.sql("""
                UPDATE invariant.execution_tasks t SET lease_expires_at=GREATEST(t.lease_expires_at,
                    LEAST(r.deadline_at,CAST(:now AS timestamptz)+interval '30 seconds'))
                FROM invariant.runs r WHERE (r.project_id,r.id)=(t.project_id,t.run_id)
                  AND t.project_id=:project AND t.run_id=:run AND t.id=:task
                  AND t.state='RUNNING' AND t.lease_owner_id=:agent AND t.attempt_count=:attempt
                  AND t.lease_version=:version AND t.lease_expires_at > :now AND r.deadline_at > :now
                RETURNING t.lease_expires_at
                """).param("project",agent.project()).param("run",scope.run()).param("task",taskId).param("agent",agent.id())
                .param("attempt",attempt).param("version",version).param("now",now)
                .query(OffsetDateTime.class).optional().orElseThrow(ExecutionService::staleLease);
        updateSeen(agent,now);
        return JSON.createObjectNode().put("serverTime",timestamp(now)).put("leaseExpiresAt",timestamp(expiry));
    }

    @Transactional
    public JsonNode result(String credential, String protocol, UUID taskId, String key, JsonNode input) {
        Binding agent = authorize(credential,protocol,true);
        TaskScope scope = locate(agent,taskId);
        var run = execution.run(agent.project(),scope.run());
        OffsetDateTime now = now();
        boolean receiptOnly = agent.expires() != null && !now.isBefore(agent.expires());
        JsonNode result = execution.commit(run,execution.task(run,taskId),agent.id(),receiptOnly,true,key,input);
        if (!receiptOnly) {
            updateSeen(agent,now);
        }
        return result;
    }

    record Bindings(JsonNode body, String etag, UUID scopedEnvironment, boolean revoked) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Bindings bindings(UUID agent) {
        return readBindings(agentProject(agent),agent);
    }

    @Transactional
    public Bindings replaceBindings(UUID agent, String etag, String member, UUID correlation, JsonNode input) {
        UUID project = agentProject(agent);
        projects.lock(project);
        Bindings current = readBindings(project,agent);
        EntityTag.require(etag,current.etag());
        if (current.scopedEnvironment() != null || current.revoked()) {
            throw conflict("AGENT_BINDINGS_UNAVAILABLE","Only an active project agent has editable bindings.");
        }
        ApiInput.object(input,"","environmentIds");
        Set<UUID> selected = new java.util.TreeSet<>();
        for (String id : ApiInput.strings(input.path("environmentIds"),"/environmentIds")) {
            UUID environment = ApiInput.id(id);
            if (!selected.add(environment)) {
                throw ApiError.invalid("/environmentIds","DUPLICATE_ENVIRONMENT");
            }
            boolean retired = store.jdbc.sql("""
                    SELECT retired_at IS NOT NULL FROM invariant.environments
                    WHERE project_id=:project AND id=:id
                    """).param("project",project).param("id",environment).query(Boolean.class).optional()
                    .orElseThrow(ApiError::notFound);
            if (retired) {
                throw conflict("ENVIRONMENT_INELIGIBLE","Choose an active environment.");
            }
        }
        Set<UUID> previous = new HashSet<>();
        current.body().path("environmentIds").forEach(id -> previous.add(UUID.fromString(id.asString())));
        if (previous.equals(selected)) {
            return current;
        }
        for (UUID environment : previous) {
            if (!selected.contains(environment)) {
                store.jdbc.sql("""
                        DELETE FROM invariant.agent_environment_bindings
                        WHERE project_id=:project AND agent_id=:agent AND environment_id=:environment
                        """).param("project",project).param("agent",agent).param("environment",environment).update();
                store.jdbc.sql("""
                        DELETE FROM invariant.agent_environment_readiness
                        WHERE project_id=:project AND agent_id=:agent AND environment_id=:environment
                        """).param("project",project).param("agent",agent).param("environment",environment).update();
            }
        }
        for (UUID environment : selected) {
            if (!previous.contains(environment)) {
                store.jdbc.sql("""
                        INSERT INTO invariant.agent_environment_bindings (project_id,agent_id,environment_id)
                        VALUES (:project,:agent,:environment)
                        """).param("project",project).param("agent",agent).param("environment",environment).update();
            }
        }
        store.jdbc.sql("""
                UPDATE invariant.execution_agents SET bindings_version=bindings_version+1 WHERE project_id=:project AND id=:agent
                """).param("project",project).param("agent",agent).update();
        audit(project,"MEMBER",member,"AGENT_BINDINGS_REPLACED",agent,correlation);
        // Fence removed scopes in the same transaction as the binding update.
        reconcileOwnedRuns(project,agent);
        return readBindings(project,agent);
    }

    private Bindings readBindings(UUID project, UUID id) {
        record Agent(UUID scoped, boolean revoked, long version) {}
        var agent = store.jdbc.sql("""
                SELECT scoped_environment_id,revoked_at IS NOT NULL AS revoked,bindings_version
                FROM invariant.execution_agents WHERE project_id=:project AND id=:id
                """).param("project",project).param("id",id)
                .query((rs,n) -> new Agent(uuid(rs,"scoped_environment_id"),rs.getBoolean("revoked"),rs.getLong("bindings_version")))
                .optional().orElseThrow(ApiError::notFound);
        List<UUID> environments = agent.scoped() != null ? List.of(agent.scoped()) : store.jdbc.sql("""
                SELECT environment_id FROM invariant.agent_environment_bindings
                WHERE project_id=:project AND agent_id=:id ORDER BY environment_id
                """).param("project",project).param("id",id).query(UUID.class).list();
        var body = JSON.createObjectNode().put("agentId",id.toString());
        var list = body.putArray("environmentIds");
        environments.forEach(value -> list.add(value.toString()));
        return new Bindings(body,EntityTag.of(id,agent.version()),agent.scoped(),agent.revoked());
    }

    private UUID agentProject(UUID id) {
        return store.jdbc.sql("SELECT project_id FROM invariant.execution_agents WHERE id=:id")
                .param("id",id).query(UUID.class).optional().orElseThrow(ApiError::notFound);
    }

    @Transactional
    public void invalidate(UUID id, String member, UUID correlation) {
        UUID project = store.jdbc.sql("SELECT project_id FROM invariant.agent_enrollments WHERE id=:id")
                .param("id",id).query(UUID.class).optional().orElseThrow(ApiError::notFound);
        projects.lock(project);
        int updated = store.jdbc.sql("""
                UPDATE invariant.agent_enrollments SET invalidated_at=clock_timestamp()
                WHERE project_id=:project AND id=:id AND scoped_run_id IS NULL AND consumed_at IS NULL AND invalidated_at IS NULL
                """).param("project",project).param("id",id).update();
        boolean eligible = store.jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM invariant.agent_enrollments WHERE project_id=:project AND id=:id
                    AND scoped_run_id IS NULL AND consumed_at IS NULL)
                """).param("project",project).param("id",id).query(Boolean.class).single();
        if (!eligible) {
            throw conflict("ENROLLMENT_UNAVAILABLE","Only an unused project enrollment can be invalidated.");
        }
        if (updated != 0) {
            audit(project,"MEMBER",member,"AGENT_ENROLLMENT_INVALIDATED",id,correlation);
        }
    }

    @Transactional
    public void revoke(UUID agent, String kind, String member, UUID correlation) {
        UUID project = agentProject(agent);
        projects.lock(project);
        revokeLocked(project,agent,kind,member,correlation);
    }

    private void revokeLocked(UUID project, UUID agent, String kind, String member, UUID correlation) {
        int changed = store.jdbc.sql("""
                UPDATE invariant.execution_agents SET revoked_at=clock_timestamp()
                WHERE project_id=:project AND id=:id AND revoked_at IS NULL
                """).param("project",project).param("id",agent).update();
        if (changed != 0) {
            audit(project,kind,member,"AGENT_REVOKED",agent,correlation);
            reconcileOwnedRuns(project,agent);
        }
    }

    private void reconcileOwnedRuns(UUID project, UUID agent) {
        var runs = store.jdbc.sql("""
                SELECT DISTINCT run_id FROM invariant.execution_tasks WHERE project_id=:project AND lease_owner_id=:agent
                """).param("project",project).param("agent",agent).query(UUID.class).list();
        for (UUID id : runs) {
            var run = execution.run(project,id);
            if (!run.terminal()) {
                execution.reconcile(run,true);
                execution.finish(run);
            }
        }
    }

    private void invalidateRunEnrollment(UUID project, UUID run, String kind, String member, UUID correlation) {
        record Previous(UUID id, UUID agent) {}
        var previous = store.jdbc.sql("""
                UPDATE invariant.agent_enrollments SET invalidated_at=clock_timestamp()
                WHERE project_id=:project AND scoped_run_id=:run AND invalidated_at IS NULL
                RETURNING id,issued_agent_id
                """).param("project",project).param("run",run)
                .query((rs,n) -> new Previous(uuid(rs,"id"),uuid(rs,"issued_agent_id"))).optional().orElse(null);
        if (previous != null) {
            audit(project,kind,member,"AGENT_ENROLLMENT_INVALIDATED",previous.id(),correlation);
            if (previous.agent() != null) {
                revokeLocked(project,previous.agent(),kind,member,correlation);
            }
        }
    }

    private Binding authorize(String credential, String protocol, boolean receipt) {
        byte[] hash = digest(credential);
        UUID project = store.jdbc.sql("SELECT project_id FROM invariant.execution_agents WHERE credential_digest=:hash")
                .param("hash",hash).query(UUID.class).optional().orElseThrow(AgentProtocol::invalid);
        // Recheck credentials after acquiring the same lock used by assignment and revocation.
        projects.lock(project);
        Binding agent = store.jdbc.sql("""
                SELECT * FROM invariant.execution_agents WHERE project_id=:project AND credential_digest=:hash
                """).param("project",project).param("hash",hash).query((rs,n) -> new Binding(project,uuid(rs,"id"),
                uuid(rs,"scoped_run_id"),uuid(rs,"scoped_environment_id"),rs.getObject("expires_at",OffsetDateTime.class),
                rs.getObject("receipt_expires_at",OffsetDateTime.class),rs.getObject("revoked_at",OffsetDateTime.class)))
                .optional().orElseThrow(AgentProtocol::invalid);
        OffsetDateTime limit = receipt ? agent.receiptExpires() : agent.expires();
        if (agent.revoked() != null || limit != null && !now().isBefore(limit)) {
            throw invalid();
        }
        protocol(protocol);
        return agent;
    }

    private TaskScope locate(Binding agent, UUID task) {
        TaskScope found = store.jdbc.sql("""
                SELECT t.run_id,r.environment_id FROM invariant.execution_tasks t JOIN invariant.runs r
                  ON (r.project_id,r.id)=(t.project_id,t.run_id) WHERE t.project_id=:project AND t.id=:task
                """).param("project",agent.project()).param("task",task)
                .query((rs,n) -> new TaskScope(uuid(rs,"run_id"),uuid(rs,"environment_id")))
                .optional().orElseThrow(ApiError::notFound);
        scope(agent,found.environment(),found.run());
        return found;
    }

    private void taskScope(Binding agent, UUID run, UUID environment) {
        if (!store.jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM invariant.runs WHERE project_id=:project AND id=:run AND environment_id=:environment)
                """).param("project",agent.project()).param("run",run).param("environment",environment).query(Boolean.class).single()) {
            throw ApiError.notFound();
        }
    }

    private void scope(Binding agent, UUID environment, UUID run) {
        if (agent.run() != null) {
            if (!agent.run().equals(run) || !agent.environment().equals(environment)) {
                throw ApiError.notFound();
            }
        } else if (!store.jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM invariant.agent_environment_bindings
                    WHERE project_id=:project AND agent_id=:agent AND environment_id=:environment)
                """).param("project",agent.project()).param("agent",agent.id()).param("environment",environment)
                .query(Boolean.class).single()) {
            throw ApiError.notFound();
        }
    }

    private void updateSeen(Binding agent, OffsetDateTime now) {
        store.jdbc.sql("""
                UPDATE invariant.execution_agents SET last_seen_at=:now WHERE project_id=:project AND id=:agent
                """).param("now",now).param("project",agent.project()).param("agent",agent.id()).update();
    }

    private void audit(UUID project, String actor, String key, String event, UUID subject, UUID correlation) {
        store.jdbc.sql("""
                INSERT INTO invariant.credential_audit_events
                    (project_id,id,actor_type,actor_key,event_type,subject_id,correlation_id)
                VALUES (:project,:id,:actor,:key,:event,:subject,:correlation)
                """).param("project",project).param("id",UUID.randomUUID()).param("actor",actor).param("key",key)
                .param("event",event).param("subject",subject).param("correlation",correlation).update();
    }

    private OffsetDateTime now() {
        return store.jdbc.sql("SELECT clock_timestamp()").query(OffsetDateTime.class).single();
    }

    private String token() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String version(JsonNode input) {
        String version = ApiInput.text(input.path("agentVersion"),"/agentVersion",true);
        if (!version.matches("[A-Za-z0-9][A-Za-z0-9._+-]{0,79}")) {
            throw ApiError.invalid("/agentVersion","INVALID_AGENT_VERSION");
        }
        return version;
    }

    private static void protocol(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw ApiError.invalid("/protocolVersion","INTEGER_REQUIRED");
        }
        protocol(value.asString());
    }

    private static void protocol(String value) {
        if (!"1".equals(value)) {
            throw conflict("AGENT_PROTOCOL_UNSUPPORTED","Supported agent protocol versions: 1.");
        }
    }

    static ApiError invalid() {
        return new ApiError(401,"INVALID_CREDENTIAL","A valid agent or enrollment bearer credential is required.");
    }

    private static OffsetDateTime earlier(OffsetDateTime a, OffsetDateTime b) {
        return a.isBefore(b) ? a : b;
    }

    private static String timestamp(OffsetDateTime value) {
        return value.toInstant().toString();
    }
}
