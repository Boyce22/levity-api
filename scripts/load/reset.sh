#!/bin/sh
# Stops the API, restores the seeded database, empties Redis. Start the API again afterwards.
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")/../.."
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/load/stop-api.ps1
docker rm -f levity-load-api >/dev/null 2>&1
P="docker exec levity-load-postgres-1"
# The dump lives in the container (tmpfs); copy it back after a compose down/up.
$P test -f /tmp/seed.dump || docker cp .load/seed.dump levity-load-postgres-1:/tmp/seed.dump
$P dropdb -U levity_load --force levity_load
$P createdb -U levity_load levity_load
$P pg_restore -U levity_load -d levity_load /tmp/seed.dump
$P psql -U levity_load -d levity_load -q -c "CREATE EXTENSION IF NOT EXISTS pg_stat_statements" -c "VACUUM ANALYZE"
docker exec levity-load-redis-1 redis-cli FLUSHALL >/dev/null
rm -rf .load/storage
echo reset-done
