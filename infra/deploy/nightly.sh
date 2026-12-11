#!/usr/bin/env bash
# The public demo's nightly job: dump the database, then start the demo over with no data. From cron, for example:
#
#   30 3 * * * $HOME/ledgerly/infra/deploy/nightly.sh >> $HOME/ledgerly/nightly.log 2>&1
#
# The dumps go to backups/ in the deploy directory; the newest seven are kept. Restore one into a database with
#   docker compose exec -T postgres pg_restore -U ledgerly -d ledger --clean < backups/<file>.dump
# A failed dump stops the job before the reset, so the data it could not save is still there in the morning.
set -euo pipefail

cd "$(dirname "$0")/../.."
keep=${LEDGERLY_BACKUPS_KEEP:-7}

echo "$(date -u +%FT%TZ) nightly job"
mkdir -p backups
file="backups/ledger-$(date -u +%Y%m%dT%H%M%SZ).dump"
docker compose exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --format=custom' > "$file.part"
mv "$file.part" "$file"
# The names are UTC times, so sorting them by name sorts them by age.
find backups -name 'ledger-*.dump' | sort -r | tail -n +$((keep + 1)) | xargs -r rm --
echo "dumped to $file ($(du -h "$file" | cut -f1))"

# Kafka keeps no volume, so recreating its container empties it as well: the topics, the consumer offsets and the
# outbox all start over together. On the next start Flyway builds the schema again.
docker compose down --volumes --timeout 30
docker compose up -d --wait --wait-timeout 300
echo "$(date -u +%FT%TZ) the demo starts over"
