#!/usr/bin/env bash
set -euo pipefail

container=${INVARIANT_POSTGRES_CONTAINER:-invariant-postgres-1}
minutes=${1:-60}
[[ "$minutes" =~ ^[1-9][0-9]{0,3}$ ]] && (( minutes <= 1440 )) || {
  printf 'Pass a window of 1 to 1440 minutes.\n' >&2
  exit 2
}

# Read the same authoritative rows used for reports, including attempts recovered by the reaper.
docker exec -i "$container" sh -c '
  exec psql -XqAt -v ON_ERROR_STOP=1 --set=minutes="$1" -U "$POSTGRES_USER" -d "$POSTGRES_DB"
' postgres "$minutes" <<'SQL'
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL statement_timeout = '5s';
WITH report_period AS (
    SELECT transaction_timestamp() - make_interval(mins => :'minutes'::int) AS since
), durations AS (
    SELECT result.elapsed_ms AS target,
           GREATEST(0, attempt.duration_ms - result.elapsed_ms) AS overhead
    FROM invariant.execution_attempts attempt
    JOIN invariant.task_results result
      ON (result.project_id, result.task_id, result.attempt_number) =
         (attempt.project_id, attempt.task_id, attempt.attempt_number)
    WHERE attempt.completed_at >= (SELECT since FROM report_period)
), buckets AS (
    SELECT upper_ms,
           (SELECT count(*) FROM durations WHERE target <= upper_ms) AS target_count,
           (SELECT count(*) FROM durations WHERE overhead <= upper_ms) AS overhead_count
    FROM unnest(ARRAY[10,25,50,100,250,500,1000,5000]) AS thresholds(upper_ms)
)
SELECT jsonb_build_object(
    'windowStart', (SELECT since FROM report_period),
    'sampledAt', transaction_timestamp(),
    'runsStarted', (SELECT count(*) FROM invariant.runs WHERE created_at >= (SELECT since FROM report_period)),
    'runsFinished', (SELECT count(*) FROM invariant.runs WHERE completed_at >= (SELECT since FROM report_period)),
    'runsErrored', (SELECT count(*) FROM invariant.runs WHERE completed_at >= (SELECT since FROM report_period) AND verdict='ERROR'),
    'retryAttemptsStarted', (SELECT count(*) FROM invariant.execution_attempts
        WHERE started_at >= (SELECT since FROM report_period) AND attempt_number > 1),
    'terminalErrorTasks', (SELECT count(*) FROM invariant.execution_tasks t JOIN invariant.runs r
        ON (r.project_id,r.id)=(t.project_id,t.run_id)
        WHERE r.completed_at >= (SELECT since FROM report_period) AND t.state='TERMINAL_ERROR'),
    'tasksWaiting', (SELECT count(*) FROM invariant.execution_tasks WHERE state IN ('PENDING','RETRY_WAIT')),
    'outboxWaiting', (SELECT count(*) FROM invariant.outbox_events WHERE published_at IS NULL),
    'observationCount', (SELECT count(*) FROM durations),
    'latencyBuckets', (SELECT jsonb_agg(jsonb_build_object('upperMs',upper_ms,
        'targetCount',target_count,'overheadCount',overhead_count) ORDER BY upper_ms) FROM buckets)
);
COMMIT;
SQL
