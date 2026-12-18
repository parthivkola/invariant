#!/usr/bin/env bash
set -euo pipefail

region=${1:?Pass the selected AWS Region}
bucket=${2:?Pass the private backup bucket}
instance=${3:?Pass the instance ID}
host=${4:?Pass the HTTPS hostname or IP}
[[ "$region" =~ ^[a-z0-9-]+$ && "$bucket" =~ ^[a-z0-9.-]+$ &&
   "$instance" =~ ^i-[a-f0-9]+$ && "$host" =~ ^[a-zA-Z0-9.-]+$ ]]

cd -- "$(dirname -- "$0")"
install -m 0755 backup-postgres.sh /usr/local/sbin/invariant-backup-postgres
install -m 0755 publish-health.sh /usr/local/sbin/invariant-publish-health
install -m 0755 restore-drill.sh /usr/local/sbin/invariant-restore-drill
install -m 0755 execution-metrics.sh /usr/local/sbin/invariant-execution-metrics
install -m 0644 invariant-{backup,health}.{service,timer} /etc/systemd/system/
install -m 0600 /dev/null /etc/invariant-ops.env
printf 'INVARIANT_OPS_REGION=%s\nINVARIANT_BACKUP_BUCKET=%s\nINVARIANT_OPS_INSTANCE=%s\nINVARIANT_OPS_HOST=%s\n' \
  "$region" "$bucket" "$instance" "$host" > /etc/invariant-ops.env
systemctl daemon-reload
