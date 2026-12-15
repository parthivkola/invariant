#!/usr/bin/env bash
# Re-send one already settled event to a disposable broker and wait for the consumer to drain it.
set -euo pipefail
: "${INVARIANT_EVAL_KAFKA_CONTAINER:?Set the disposable Kafka container}"
: "${INVARIANT_EVAL_DB_CONTAINER:?Set the disposable PostgreSQL container}"
: "${INVARIANT_EVAL_TOPIC:?Set the disposable dispatch topic}"
: "${INVARIANT_EVAL_GROUP:?Set the disposable dispatch group}"
: "${INVARIANT_DB_NAME:?Set the disposable database}"

sql() {
  docker exec "$INVARIANT_EVAL_DB_CONTAINER" psql -XAt -v ON_ERROR_STOP=1 \
    -U "${INVARIANT_DB_USER:-invariant}" -d "$INVARIANT_DB_NAME" -c "$1"
}
broker() {
  docker exec -i "$INVARIANT_EVAL_KAFKA_CONTAINER" "/opt/kafka/bin/$1" --bootstrap-server kafka:29092 "${@:2}"
}
read -r event_id task_id < <(sql "
    SELECT o.id||' '||t.id FROM invariant.outbox_events o
    JOIN invariant.execution_tasks t ON (o.project_id,o.task_id)=(t.project_id,t.id)
    WHERE o.kind='TASK_DISPATCH' AND o.published_at IS NOT NULL AND t.state='SUCCEEDED' LIMIT 1")
[[ "$event_id" =~ ^[0-9a-f-]{36}$ && "$task_id" =~ ^[0-9a-f-]{36}$ ]]
counts() {
  sql "SELECT
     (SELECT count(*) FROM invariant.execution_tasks WHERE id='$task_id'),
     (SELECT count(*) FROM invariant.task_results WHERE task_id='$task_id'),
     (SELECT count(*) FROM invariant.execution_attempts WHERE task_id='$task_id'),
     (SELECT count(*) FROM invariant.attempt_receipts WHERE task_id='$task_id')"
}
offsets() {
  broker kafka-consumer-groups.sh --describe --group "$INVARIANT_EVAL_GROUP" |
    awk -v topic="$INVARIANT_EVAL_TOPIC" '$2==topic && $3==0 { print $4, $5, $6 }'
}
before="$(counts)"
read -r prior_offset prior_end prior_lag < <(offsets)
[[ "$prior_lag" == 0 ]]
for ((i=0; i<100; i++)); do printf '%s\n' "$event_id"; done |
  broker kafka-console-producer.sh --topic "$INVARIANT_EVAL_TOPIC"
expected_end=$((prior_end+100))
for ((i=0; i<20; i++)); do
  read -r offset end lag < <(offsets)
  if (( offset >= expected_end && lag == 0 )); then
    after="$(counts)"
    [[ "$before" == "$after" ]]
    printf 'Drained 100 Kafka duplicates. Offset %s to %s. Task|result|attempt|receipt remained %s.\n' "$prior_offset" "$offset" "$after"
    exit 0
  fi
  sleep 1
done
printf 'Consumer did not drain the duplicated events.\n' >&2
exit 1
