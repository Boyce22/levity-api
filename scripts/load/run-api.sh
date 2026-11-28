#!/bin/sh
# Writes the API log to .load/api.log. Extra env (pool sizes) is inherited from the caller.
cd "$(dirname "$0")/../.."
export DB_HOST=127.0.0.1 DB_PORT=55440 DB_USER=levity_load DB_PASSWORD=levity_load_only DB_NAME=levity_load
export REDIS_HOST=127.0.0.1 REDIS_PORT=56390
export JWT_SECRET=load-test-jwt-secret-0123456789abcdef STORAGE_SECRET=load-test-storage-secret-0123456789ab
export STORAGE_DIR=./.load/storage PUBLIC_BASE=http://127.0.0.1:3001
exec java -Xms2g -Xmx2g -XX:+UseG1GC -jar "${APP_DIR:-target/quarkus-app}/quarkus-run.jar" > .load/api.log 2>&1
