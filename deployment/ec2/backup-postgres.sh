#!/usr/bin/env bash
set -euo pipefail
umask 077

region=${INVARIANT_OPS_REGION:?Set INVARIANT_OPS_REGION}
bucket=${INVARIANT_BACKUP_BUCKET:?Set INVARIANT_BACKUP_BUCKET}
state=/var/lib/invariant-ops
container=${INVARIANT_POSTGRES_CONTAINER:-invariant-postgres-1}
work=$(mktemp -d "$state/backup.XXXXXXXX")
trap 'rm -r -- "$work"' EXIT

for attempt in {1..24}; do
  if docker exec "$container" sh -c 'pg_isready -U "$POSTGRES_USER" -d "$POSTGRES_DB"' >/dev/null; then
    break
  fi
  if (( attempt == 24 )); then exit 1; fi
  sleep 5
done

timestamp=$(date -u +%Y%m%dT%H%M%SZ)
snapshot=$(date +%s)
docker exec "$container" sh -c 'exec pg_dump --format=custom --no-owner --no-acl -U "$POSTGRES_USER" -d "$POSTGRES_DB"' > "$work/postgres.dump"
test -s "$work/postgres.dump"
docker exec -i "$container" pg_restore --list < "$work/postgres.dump" > /dev/null
checksum=$(sha256sum "$work/postgres.dump" | cut -d' ' -f1)

upload=(--region "$region" --bucket "$bucket" --body "$work/postgres.dump"
  --server-side-encryption AES256 --metadata "sha256=$checksum,snapshot-epoch=$snapshot")
for key in "recovery/scheduled/$timestamp.dump" recovery/latest-checkpoint.dump; do
  aws s3api put-object "${upload[@]}" --key "$key" >/dev/null
done
printf '%s\n' "$snapshot" > "$work/last-backup"
mv -f "$work/last-backup" "$state/last-backup"
printf 'Saved PostgreSQL checkpoint %s\n' "$timestamp"
