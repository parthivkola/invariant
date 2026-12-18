#!/usr/bin/env bash
set -euo pipefail
umask 077

dump=${1:?Pass the downloaded backup path}
checksum=${2:?Pass the backup object SHA-256 metadata}
[[ "$checksum" =~ ^[a-f0-9]{64}$ ]]
[[ $(sha256sum -- "$dump" | cut -d' ' -f1) == "$checksum" ]]

container=${INVARIANT_POSTGRES_CONTAINER:-invariant-postgres-1}
scratch=invariant_ops_restore_$(date +%s)_$$
as_postgres() {
  docker exec -i "$container" sh -c 'export PGUSER="$POSTGRES_USER"; exec "$@"' postgres "$@"
}

started=$(date +%s%N)
as_postgres createdb -- "$scratch"
trap 'as_postgres dropdb -- "$scratch"' EXIT
as_postgres pg_restore --exit-on-error --no-owner --no-acl --dbname "$scratch" < "$dump"
as_postgres psql -XqAt -v ON_ERROR_STOP=1 --dbname "$scratch" <<'SQL'
SELECT json_build_object(
  'runs', (SELECT count(*) FROM invariant.runs),
  'workspaces', (SELECT count(*) FROM invariant.workspaces),
  'approvedBaselines', (SELECT count(*) FROM invariant.baseline_revisions WHERE approved_at IS NOT NULL),
  'baselineObservations', (SELECT count(*) FROM invariant.baseline_observations),
  'orphanBaselines', (SELECT count(*) FROM invariant.baseline_observations o
    WHERE NOT EXISTS (SELECT 1 FROM invariant.baseline_revisions b
      WHERE b.project_id=o.project_id AND b.id=o.baseline_id)));
SQL
printf 'Scratch database restore and validation: %d ms\n' "$(( ($(date +%s%N) - started) / 1000000 ))"
