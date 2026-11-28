#!/bin/sh
# API inside Docker, on the compose network: Postgres/Redis over the Linux bridge, not the Windows port forward.
# Extra env (pool sizes) passes through: run-api-docker.sh -e QUARKUS_DATASOURCE_JDBC_MAX_SIZE=20
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")/../.."
docker rm -f levity-load-api >/dev/null 2>&1
docker run -d --name levity-load-api --network levity-load_default -p 127.0.0.1:3001:3001 \
  -v "$(cygpath -w "$PWD/${APP_DIR:-target/quarkus-app}"):/app:ro" \
  -e DB_HOST=postgres -e DB_PORT=5432 -e DB_USER=levity_load -e DB_PASSWORD=levity_load_only -e DB_NAME=levity_load \
  -e REDIS_HOST=redis -e REDIS_PORT=6379 \
  -e JWT_SECRET=load-test-jwt-secret-0123456789abcdef -e STORAGE_SECRET=load-test-storage-secret-0123456789ab \
  -e STORAGE_DIR=/tmp/storage -e PUBLIC_BASE=http://127.0.0.1:3001 "$@" \
  eclipse-temurin:21.0.8_9-jre-alpine java -Xms2g -Xmx2g -XX:+UseG1GC -jar /app/quarkus-run.jar >/dev/null
for i in $(seq 1 90); do curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:3001/ready 2>/dev/null | grep -q 200 && echo api-ready && exit 0; sleep 1; done
docker logs --tail 30 levity-load-api; exit 1
