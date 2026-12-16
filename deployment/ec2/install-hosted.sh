#!/usr/bin/env bash
# Run as root on a fresh Ubuntu host with read access to the two staging objects.
set -euo pipefail

bucket=${1:?Pass the private staging bucket}
checksum=${2:?Pass the SHA-256 of the release bundle}
region=${3:-ap-southeast-2}
root=/opt/invariant

if [[ ! "$checksum" =~ ^[[:xdigit:]]{64}$ ]]; then
  echo "Pass a 64-character release bundle SHA-256." >&2
  exit 1
fi

if [[ -e "$root/.env" ]]; then
  echo "A deployment already exists. Use the upgrade procedure to preserve its configuration." >&2
  exit 1
fi

export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y docker.io docker-compose-v2 openjdk-21-jre-headless curl unzip
systemctl enable --now docker
id invariant >/dev/null 2>&1 || useradd --system --no-create-home --shell /usr/sbin/nologin invariant

stage=$(mktemp -d)
trap 'rm -r "$stage"' EXIT
if ! command -v aws >/dev/null; then
  curl -fsSL https://awscli.amazonaws.com/awscli-exe-linux-x86_64.zip -o "$stage/aws.zip"
  unzip -q "$stage/aws.zip" -d "$stage"
  "$stage/aws/install"
fi
aws s3 cp --only-show-errors --region "$region" "s3://$bucket/staging/invariant-v14.tar.gz" "$stage/bundle"
printf '%s  %s\n' "$checksum" "$stage/bundle" | sha256sum --check
aws s3 cp --only-show-errors --region "$region" "s3://$bucket/staging/host.env" "$stage/host.env"

install -d -m 0755 "$root"
tar --no-same-owner -xzf "$stage/bundle" -C "$root"
cd "$root"
# Keep the staged environment private and allow a retry if the backing services fail to start.
chmod 0600 "$stage/host.env"
docker compose --env-file "$stage/host.env" --progress plain -f compose.yaml -f deployment/ec2/compose.yaml \
  --profile messaging up -d --wait postgres kafka edge
install -m 0644 deployment/ec2/invariant.service /etc/systemd/system/invariant.service
systemctl daemon-reload
install -m 0600 "$stage/host.env" .env
systemctl enable --now invariant
