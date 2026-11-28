# Harness de carga

Node 24, só módulos nativos (`node:http`, como no kizuna). Usa apenas o Postgres e o Redis descartáveis deste compose (portas 55440 e 56390); não toca em nenhum outro banco. Resultados em [docs/load/RESULTS.md](../../docs/load/RESULTS.md).

| Arquivo | Para quê |
|---|---|
| `docker-compose.load.yml` | Postgres 16 (tmpfs, `pg_stat_statements`) e Redis 7 descartáveis |
| `run-api.sh` | JVM no Windows apontando para o compose; log em `.load/api.log` |
| `run-api-docker.sh` | API num contêiner na rede do compose (sem o túnel do Docker Desktop) |
| `reset.sh` | para a API, restaura o dump do seed, esvazia o Redis |
| `smoke.cjs` | passa uma vez por cada rota e confere o status |
| `seed.cjs` | cria usuários por SQL e o resto pela API; grava `.load/seed.json` |
| `endpoints.cjs` | saturação em malha fechada, uma rota por vez |
| `ladder.cjs` | carga sustentada em modelo aberto, por degraus, com SLO |
| `rtt.cjs` | idas-e-voltas/s pelo encaminhamento de portas (PING no Redis) |
| `statements.cjs` | statements, transações e latência em série por rota (isola custo por requisição) |
| `security.cjs` | tenta explorar cada achado de `docs/security/FINDINGS.md`; todas as tentativas devem ser recusadas |

O rate limiter da API (100 req/15 min por usuário) fica ligado: o `INCR` dele é custo real. Os scripts apagam as chaves `rl:*` a cada 250–500 ms para nenhum bucket chegar ao teto. Desde a correção nº 2 de [FINDINGS.md](../../docs/security/FINDINGS.md), a API ignora o `X-Forwarded-For` (que os scripts ainda enviam). Todo o tráfego anônimo do gerador cai num bucket só, e é a limpeza periódica que evita os 429. Medições em série com um único usuário podem ver alguns 429 entre duas limpezas.

## Reprodução (Git Bash)

```sh
./mvnw -B -q package quarkus:build -DskipTests   # o pom não amarra quarkus:build ao package
docker compose -p levity-load -f scripts/load/docker-compose.load.yml up -d --wait

./scripts/load/run-api.sh &                       # espera /ready
node scripts/load/smoke.cjs
node scripts/load/seed.cjs --concurrency=12       # 1.000 workspaces, ~90 s
MSYS_NO_PATHCONV=1 docker exec levity-load-postgres-1 pg_dump -U levity_load -d levity_load -Fc -f /tmp/seed.dump
MSYS_NO_PATHCONV=1 docker cp levity-load-postgres-1:/tmp/seed.dump .load/seed.dump

# Uma rodada = reset + API + medição
./scripts/load/reset.sh && ./scripts/load/run-api.sh &
node scripts/load/ladder.cjs --stages=250:30,500:30,750:30,1000:30,1500:30 --warmup=15 --label=x --out=docs/load/ladder-x.json
node scripts/load/endpoints.cjs --c=32 --dur=8 --label=x --out=docs/load/endpoints-x.json

# Comparar dois builds: copie target/quarkus-app para outra pasta e aponte APP_DIR (vale para os dois run-api)
APP_DIR=.load/app-baseline ./scripts/load/run-api.sh &
node scripts/load/statements.cjs --n=500 --label=x --out=docs/load/statements-x.json

# API dentro do Docker (passe -e para mudar pools)
./scripts/load/reset.sh && ./scripts/load/run-api-docker.sh -e QUARKUS_DATASOURCE_JDBC_MAX_SIZE=20
LEVITY_API_CONTAINER=levity-load-api node scripts/load/ladder.cjs ...

docker rm -f levity-load-api; docker compose -p levity-load -f scripts/load/docker-compose.load.yml down
```

Ao rodar a API no Windows, confira que só existe uma JVM (`stop-api.ps1` imprime quantas sobraram). Uma JVM antiga segura a porta 3001, e a nova sai sem aviso. Foi o que invalidou a primeira tentativa da rodada B.
