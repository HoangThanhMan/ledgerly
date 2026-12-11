#!/usr/bin/env bash
# Starts a release of the public demo: run on the server, in the deploy directory, by the deploy workflow.
#
#   infra/deploy/release.sh ghcr.io/<owner>/ledgerly:v2.0.0
#
# Records the image in .env, so that later runs of docker compose (the nightly job, a reboot) use the same one,
# pulls the images and replaces the containers whose image or configuration changed. Fails unless every service
# reports healthy within five minutes.
set -euo pipefail

image=${1:?usage: release.sh <image>}
cd "$(dirname "$0")/../.."

[[ -f .env ]] || { echo "no .env in $PWD: copy infra/deploy/env.example and fill it in" >&2; exit 1; }
sed -i '/^LEDGERLY_IMAGE=/d' .env
echo "LEDGERLY_IMAGE=$image" >> .env

docker compose pull --quiet
docker compose up -d --remove-orphans --wait --wait-timeout 300
docker image prune --force > /dev/null
docker compose ps --format '{{.Service}} {{.Status}}'
