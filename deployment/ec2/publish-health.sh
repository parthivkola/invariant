#!/usr/bin/env bash
set -euo pipefail

region=${INVARIANT_OPS_REGION:?Set INVARIANT_OPS_REGION}
host=${INVARIANT_OPS_HOST:?Set INVARIANT_OPS_HOST}
instance=${INVARIANT_OPS_INSTANCE:?Set INVARIANT_OPS_INSTANCE}
ready=0
if curl -fsS --max-time 8 --resolve "$host:443:127.0.0.1" "https://$host/actuator/health/readiness" \
  | python3 -c 'import json,sys; sys.exit(json.load(sys.stdin).get("status") != "UP")' 2>/dev/null; then
  ready=1
fi
disk=$(df --output=pcent /opt/invariant | tail -1 | tr -d ' %')
memory=$(awk '/^MemTotal:/ {total=$2} /^MemAvailable:/ {available=$2} END {if (!total) exit 1; printf "%.2f",100*available/total}' /proc/meminfo)
last_backup=$(cat /var/lib/invariant-ops/last-backup 2>/dev/null || printf 0)
[[ "$last_backup" =~ ^[0-9]+$ ]] || last_backup=0
age=$(( $(date +%s) - last_backup ))
(( age >= 0 )) || age=0

aws cloudwatch put-metric-data --region "$region" --namespace Invariant/Pilot --metric-data \
  "MetricName=Readiness,Dimensions=[{Name=InstanceId,Value=$instance}],Value=$ready,Unit=Count" \
  "MetricName=DiskUsedPercent,Dimensions=[{Name=InstanceId,Value=$instance}],Value=$disk,Unit=Percent" \
  "MetricName=MemoryAvailablePercent,Dimensions=[{Name=InstanceId,Value=$instance}],Value=$memory,Unit=Percent" \
  "MetricName=BackupAgeSeconds,Dimensions=[{Name=InstanceId,Value=$instance}],Value=$age,Unit=Seconds"
