# Carga: todas as rotas do levity-api (Quarkus)

27/11/2026. Mesma máquina das cargas do kizuna (Ryzen 5 5600, 12 threads, Windows 11, Docker Desktop), mesmo método de modelo aberto do `load-users` do kizuna. Harness em [`scripts/load`](../../scripts/load/README.md); JSONs brutos nesta pasta.

**Resposta curta:** como está commitado, o levity entrega **o mesmo teto do kizuna nesta máquina (~890 respostas úteis/s)**, e não por causa do Quarkus. Fora do túnel do Docker Desktop e com dois pools ajustados por variável de ambiente, o teto vai a **~2.500 req/s com 0 falhas**, cerca de 3× o kizuna. Os limites são de configuração e de idas-e-voltas ao banco, não de CPU da API.

> **Atualização:** os achados de capacidade nº 1, 2 e 4 e os de segurança foram corrigidos; detalhes, mudanças de deploy e a rodada pós-correção em [docs/security/FINDINGS.md](../security/FINDINGS.md). Os números abaixo são do build **antes** dessas correções.

## Snapshot do board em 4 idas-e-voltas em vez de 6 (28/11)

`GET /api/boards/:id` é 25% do mix da ladder. Antes, cada chamada fazia seis idas-e-voltas ao banco:

1. preparação da transação, junto com o `BEGIN`;
2. papel do usuário no board;
3. `workspaceOf`;
4. colunas;
5. issues;
6. `COMMIT`.

Mudou o seguinte:

- **Papel e workspace numa query.** `BoardRepository.memberWorkspace` aplica a mesma regra de acesso de `role()` e devolve o `workspace_id`. Quem não é membro continua recebendo 403.
- **Colunas e issues num envio só.** `Jdbc.queryTwo` manda os dois SELECTs num único `execute`. O PgJDBC envia Parse/Bind/Execute dos dois antes de um único Sync, então a segunda query não espera a resposta da primeira. Dentro de `REPEATABLE READ` as duas enxergam o mesmo snapshot, como antes.

O `pg_stat_statements` registra 9 → 8 statements por requisição, porque ainda conta as duas queries do envio conjunto separadamente. A comparação é o build anterior contra o novo, mesmo seed, mesmo comando, uma rodada de cada.

**Latência em série** (uma requisição por vez, 1.000 amostras; [statements-snapshot-*.json](.)):

| Rota | Windows antes | Windows depois | Contêiner antes | Contêiner depois |
|---|---|---|---|---|
| `GET /api/boards/:id`, p50 | 6,54 ms | **5,22** (−20%) | 4,37 | **4,16** (−5%) |
| `GET /api/boards/:id`, p95 | 9,04 | **6,84** (−24%) | 6,25 | **5,57** (−11%) |
| `GET /api/users/me`, p50 (controle) | 3,17 | 3,11 | 2,21 | 2,24 |
| `PATCH .../positions`, p50 (controle) | 5,60 | 5,54 | 3,76 | 3,83 |

As rotas de controle não mudaram, então a diferença no snapshot vem do corte e não de variação entre rodadas.

**Carga sustentada, API no contêiner** ([antes](ladder-snapshot-baseline-docker.json), [depois](ladder-snapshot-new-docker.json)):

| Oferecido | Antes: servido, p95, falhas | Depois: servido, p95, falhas |
|---|---|---|
| 1.000/s | 1.000/s, 21,6 ms, 0% (API 1,89 núcleo, PG 0,98) | 1.000/s, 21,0 ms, 0% (**API 1,50, PG 0,88**) |
| 2.000/s | 1.999/s, 17,1 ms, 0,07% | 2.000/s, **13,3 ms**, 0,02% |
| 2.500/s | 2.387/s, 45,8 ms, 4,5% (reprovado) | **2.476/s, 33,0 ms, 0,96% (aprovado)** |
| 3.000/s | 2.420/s (teto) | **2.592/s** (teto, +7%) |

O ganho em carga é menor do que no corte do encanamento, como esperado: atinge uma rota só e tira duas idas-e-voltas, não cinco.

A variação entre rodadas é real: o mesmo build anterior tinha feito ~2.670/s de teto na medição de 27/11 e fez 2.420/s nesta. Por isso a comparação vale entre rodadas seguidas no mesmo estado da máquina, e não contra a tabela de baixo.

Smoke 59/59 e segurança 18/18 no build novo. Foi conferido à parte que o snapshot devolve o `workspace_id` certo, as 4 colunas, as 30 issues e o `comment_count`, e que um não membro recebe 403.

**A contagem de comentários ficou como estava.** A subquery por issue não custa ida-e-volta: roda dentro da mesma query, por índice (`idx_issue_comments_issue_created_at`). Trocá-la por agregação não muda a latência que a rede impõe. O seed não tem comentários, então o custo dela com dados reais não foi medido. Vale um teste com comentários antes de mexer.

**O que ainda dá para cortar no snapshot:** as idas-e-voltas que sobraram são a preparação, a checagem de acesso, os dados e o `COMMIT`. Juntar a checagem com os dados exigiria condicionar as duas queries de dados à regra de acesso, ou executá-las antes de saber se o usuário pode vê-las. Não compensa pela complexidade.

## Encanamento de transação cortado (27/11, depois das correções de segurança)

A mudança está em [JdbcUnitOfWork.java](../../src/main/java/dev/levity/db/JdbcUnitOfWork.java). O código antigo fazia isto antes da primeira query de cada transação, cada passo numa ida-e-volta própria:

- `setTransactionIsolation` (`SET SESSION CHARACTERISTICS`);
- `setReadOnly`;
- três `SET LOCAL` separados;
- e, na devolução da conexão ao pool, o Agroal mandava outro `SET SESSION CHARACTERISTICS` para desfazer o primeiro.

Agora é um único `execute` com `SET TRANSACTION ISOLATION LEVEL ..., READ ONLY|READ WRITE` e os três `SET LOCAL`. O PgJDBC envia tudo num só flush, junto com o `BEGIN`. Continua tudo restrito à transação, então segue seguro com PgBouncer em modo transação.

O `pg_stat_statements` só registra um statement a menos, porque ainda conta cada `SET` separadamente. O que muda é o número de idas-e-voltas, visível na latência em série. A comparação é o build imediatamente anterior contra o novo, mesmo seed, mesmo comando, uma rodada de cada.

**Latência em série** (uma requisição por vez, p50; [statements-*.json](.)):

| Rota | Windows antes | Windows depois | Contêiner antes | Contêiner depois |
|---|---|---|---|---|
| `GET /api/boards/:id` | 9,79 ms | **7,07** (−28%) | 5,61 | 5,36 |
| `GET /api/users/me` | 6,16 | **3,29** (−47%) | 3,06 | 2,49 (−19%) |
| `GET /api/workspaces/:id/tags` | 6,62 | **4,11** (−38%) | 2,97 | 2,79 |
| `PATCH .../issues/positions` | 8,82 | **5,71** (−35%) | 4,74 | 4,34 |

**Carga sustentada** (mesmo método da ladder; pool JDBC 8, config padrão atual):

| | Aprovado antes | Aprovado depois | Teto antes | Teto depois | Núcleos API / PG a 750 ou 1.000/s |
|---|---|---|---|---|---|
| JVM no Windows ([antes](ladder-plumbing-baseline-windows.json), [depois](ladder-plumbing-new-windows.json)) | 750/s, p95 27 ms | **1.500/s, p95 45 ms** | ~940/s | **~1.550/s** (+65%) | a 750/s: 1,06 / 0,92 → **0,76 / 0,63** |
| Contêiner ([antes](ladder-plumbing-baseline-docker.json), [depois](ladder-plumbing-new-docker.json)) | 1.000/s, p95 22 ms | **2.000/s, p95 14 ms** | ~1.750/s | **~2.670/s** (+50%) | a 1.000/s: 1,87 / 1,20 → **1,48 / 0,97** |

No Windows o ganho é maior porque lá cada ida-e-volta custa ~0,6 ms (túnel do Docker Desktop). Num servidor Linux, o ganho esperado se parece mais com a linha do contêiner. Acima do teto, a API recusa com 503 OVERLOADED e mantém o p95 abaixo de 70 ms nos dois ambientes.

O próximo corte, no snapshot do board, está na seção acima.

## Antes de medir: três bugs que impediam o teste

Nenhuma rota de login funcionava no build atual. Corrigido no working tree (não commitado):

1. **Rotas públicas exigiam token.** `getUriInfo().getPath()` no Quarkus REST devolve `/health` com barra, e `EdgeFilters.isPublic/isProbe` comparava com `health`. Login, register, `/health`, `/ready` e o download assinado davam 401. Correção: normalizar a barra ([EdgeFilters.java](../../src/main/java/dev/levity/http/EdgeFilters.java)).
2. **Toda escrita com timestamp dava 500.** O PgJDBC não mapeia `timestamptz` para `Instant` em `getObject(..., Instant.class)`. Criar workspace falhava. Correção: ler `OffsetDateTime` e converter, e fazer o bind de `Instant` como `OffsetDateTime` UTC ([Jdbc.java](../../src/main/java/dev/levity/db/Jdbc.java)).
3. **Uploads e download assinado davam 404.** `FileResource` e `ProbeResource` estavam ambos em `@Path("/")`. O JAX-RS escolhe a classe pelo path antes de olhar os métodos, então a segunda nunca casava. Correção: `FileResource` em `/api/files` e o download em `FileContentResource` (`/files`). `OpenApiRoutesTest` atualizado; os 19 testes unitários passam.

Depois disso, o [smoke](../../scripts/load/smoke.cjs) passa nas 43 rotas de produto (58/59 checks). O único check que falha é o achado de segurança nº 1 abaixo.

## Ambientes medidos

| | API | Pool JDBC | Pool Redis | Caminho API → Postgres/Redis |
|---|---|---|---|---|
| **A** commitado | JVM no Windows | 8 | 8 / fila 16 | túnel do Docker Desktop |
| **B** pools | JVM no Windows | 20 | 32 / fila 1024 | túnel do Docker Desktop |
| **C** commitado | contêiner na rede do compose | 8 | 8 / fila 16 | bridge Linux |
| **D** pools | contêiner na rede do compose | 20 | 32 / fila 1024 | bridge Linux |

B e D mudam só variáveis de ambiente (`QUARKUS_DATASOURCE_JDBC_MAX_SIZE`, `QUARKUS_REDIS_MAX_POOL_SIZE`, `QUARKUS_REDIS_MAX_POOL_WAITING`). Pool 20 é o mesmo do kizuna. Todos usam JVM 21, `-Xms2g -Xmx2g`, G1, perfil prod, log JSON ligado. Postgres 16 em tmpfs e Redis 7, ambos descartáveis.

Seed (feito pela própria API): 7.000 usuários, 1.000 workspaces com 1 board, 4 colunas, 3 tags e 4 membros cada, 30.000 issues, 1.000 sprints, 3.000 diagramas e 5.000 notificações. O banco é restaurado do mesmo dump antes de cada rodada.

## Carga sustentada (modelo aberto, igual ao kizuna)

Chegadas em taxa fixa e latência contada a partir do horário agendado. SLO: p95 ≤ 300 ms, ≤ 1% de falhas, sem descarte e ≥ 95% da taxa atendida. Mix de kanban com leitura pesada (82% leituras: snapshot do board 25%, notificações 10%...; 18% escritas: mover issue, criar issue, diagrama...). 20% dos workspaces geram 80% do tráfego. 4 geradores × 128 sockets × 512 pendências, 30 s por degrau.

| Ambiente | Maior degrau aprovado | Teto (respostas úteis/s) | No teto | JSON |
|---|---|---|---|---|
| **A** commitado | **750/s**, p95 58 ms | **~890** | API 1,3 núcleo, PG 1,0 | [ladder-committed](ladder-committed.json) |
| **B** pools | 500/s, p95 52 ms | ~880 | API 1,3, PG 1,85 | [ladder-pool20](ladder-pool20.json) |
| **C** commitado | 1.000/s, p95 26 ms | ~1.790, com 1–2% de **503 BUSY** | API 4,1, PG 2,2 | [ladder-docker-committed](ladder-docker-committed.json) |
| **D** pools | **1.000/s, p95 22 ms** | **~2.550, 0 falhas** | API 3,8, PG 3,2 | [ladder-docker-pool20](ladder-docker-pool20.json) |

No D, o degrau de 2.000/s atendeu 1.956/s com p50 de 26 ms, mas o p95 foi a 1,2 s e houve descarte: o ponto aprovável fica entre 1.000 e 2.000/s. Não medi degraus intermediários.

### Comparação com o kizuna

| | Aprovado | Teto | Núcleos da API no teto |
|---|---|---|---|
| kizuna, rotas do bot, 1 processo ([LOAD-WSL2-RESULTS](../../../../kizuna/docs/LOAD-WSL2-RESULTS.md)) | 500/s, p95 9 ms | ~830–855/s | 1,07 (event loop) |
| kizuna, jornadas full9 ([LOAD-JOURNEYS-RESULTS](../../../../kizuna/docs/LOAD-JOURNEYS-RESULTS.md)) | 630/s, p95 16 ms | ~1.000–1.400 com falhas | 1,1 |
| levity **A** (como está) | 750/s, p95 58 ms | ~890/s | 1,3 |
| levity **D** (2 variáveis de ambiente, API fora do túnel) | 1.000/s, p95 22 ms | ~2.550/s | 3,8 |

Cuidados na leitura:

- **As cargas não são equivalentes.** O kizuna é um jogo (ledger, cooldowns, sorteio); o levity é CRUD de kanban. Compare as ordens de grandeza, não as casas decimais.
- **As topologias diferem.** O kizuna rodou a API no WSL2. O A e o B rodaram no Windows; o C e o D rodaram dentro da VM do Docker. Os dois primeiros casos atravessam um encaminhamento de portas até o Postgres.
- **O teto do kizuna é a CPU de um event loop. O do levity A é o túnel.** O Quarkus usou de 1,3 a 4 núcleos; o kizuna nunca passou de 1,1.
- Uma rodada por ambiente, sem repetição estatística. Gerador, API e banco dividem a mesma máquina. Duas rodadas acidentais de A deram tetos de ~890 e ~715/s: trate como ±20%.

## Por que o A trava em ~890/s

1. **Cada requisição faz ~10 statements, dos quais 7 são encanamento de transação.** No snapshot do board: `SET SESSION CHARACTERISTICS` duas vezes (isolamento na entrada e reset do Agroal na devolução), `BEGIN READ ONLY`, três `SET LOCAL` (`lock_timeout`, `idle_in_transaction_session_timeout`, `statement_timeout`) e o commit, para 3 queries que somam ~0,3 ms de execução. O `statement_timeout` já é definido por conexão em `new-connection-sql` e é repetido em toda transação ([JdbcUnitOfWork.java](../../src/main/java/dev/levity/db/JdbcUnitOfWork.java)).
2. **O túnel do Docker Desktop no Windows satura em ~15 mil idas-e-voltas/s no total** (medido com PING no Redis: 0,6 ms cada, ~15,5 mil/s com 32 sockets; dentro da VM passa de 60 mil/s). Com ~11 idas-e-voltas ao Postgres mais 1 a 2 ao Redis por requisição, 890 req/s já consome isso.
3. Por isso aumentar o pool não muda nada no Windows (B). Sob carga, o `pg_stat_activity` mostra os backends em `idle in transaction / ClientRead`, isto é, esperando o próximo statement da API. Cerca de 45% das amostras param num dos três `SET LOCAL`. Não houve espera por lock.

Em produção, numa rede Linux com RTT de 0,1 a 0,3 ms, o efeito diminui, mas não some: com pool 8, o teto é `8 / (10 × RTT)`.

## Achados

### Capacidade

1. **Pool do Redis do rate limiter derruba a API acima de ~24 requisições simultâneas.** `RateLimiter` faz `INCR` (e às vezes `EXPIRE`) bloqueante em toda requisição, com `max-pool-size=8` e `max-pool-waiting=16`. Quando a fila estoura, ele falha fechado e responde 503 BUSY. No C foram 1–2% das respostas no teto, e no `GET /` chegou a 19 mil BUSY em 8 s. Logo depois do boot, com a JVM fria, **5% de BUSY a só 300 req/s** (rodada de verificação de 5 s): um deploy sob tráfego já recusa requisições. Correção: pool maior, ou `INCR` + `EXPIRE` num único comando (Lua ou pipeline). Hoje é uma ida-e-volta, ou duas, só para o limiter.
2. **O load shedding (`AdmissionFilter`) nunca dispara.** Ele lê `pool.getMetrics().awaitingCount()`, mas as métricas do Agroal estão desligadas por padrão, então o valor é sempre 0. No thread dump havia **501 threads virtuais esperando conexão**, com o limite em 8, e nenhum 503 OVERLOADED: o cliente esperou 2,5 s. Correção: `quarkus.datasource.metrics.enabled=true` ou contar a espera por conta própria.
3. **Encanamento de transação:** veja acima. É a maior alavanca de código. Juntar os três `SET LOCAL` num statement só, ou movê-los para `new-connection-sql`, e evitar `setTransactionIsolation`/`setReadOnly` quando o valor não muda, deve cortar ~5 das ~10 idas-e-voltas.
4. **`/ready` segura duas conexões do pool ao mesmo tempo** (`getConnection()` + `agroal.isHealthy(false)`). Com sondas concorrentes e pool 8, ele trava até o timeout de 2 s (A: 2 respostas/s, p50 2 s). Em Kubernetes, isso tira a instância do balanceador justamente quando ela está carregada.
5. **Custo fixo por requisição na API é alto.** `/health` (sem log e sem rate limit) faz 13 mil req/s com 3,2 núcleos. `GET /` (só log JSON + `INCR` no Redis) faz 5,6 mil com 4,7 núcleos. O log de acesso em JSON com MDC e o limiter custam ~0,6 ms de CPU por requisição, mais que muitas rotas de banco.
6. `POST /sprints/:id/complete` é a rota mais cara do banco: 960/s com o Postgres em 6 núcleos.
7. Login e register: ~35/s usando os 12 núcleos. É o bcrypt custo 12, por projeto (~300 ms de CPU por hash); a fila pequena do `Passwords` recusa rajadas com BUSY, como pretendido.

### Segurança e contrato (vistos pelo smoke, fora do escopo de carga)

1. **Membro removido do workspace continua lendo o board.** `removeMember` só marca `workspace_members`; as linhas de `board_members` continuam ativas, e o acesso ao board só olha essas linhas. Não corrigi: é decisão de produto (cascatear ou não).
2. **Rate limit anônimo é global ou forjável.** Sem `X-Forwarded-For`, todos os anônimos (login, register, `/`, download assinado) dividem **um** bucket de 100 req/15 min. Com proxy, o cliente escolhe o `X-Forwarded-For` e burla o limite. No A, `GET /` e `/files/content` deram 27 mil e 30 mil respostas 429 por isso. As rodadas C/D usam um XFF distinto por cliente para simular usuários atrás de proxy.
3. **Convite mudou de formato.** `POST/GET /invites` devolve `{ invite: {...}, grants }`, e não o objeto plano documentado em `docs/API.md` (que ainda descreve a API Node, com rotas de comentários e colunas que não existem no port).
4. `quarkus.smallrye-openapi.enable` não é reconhecido (aviso no boot), então o `%prod` não desliga o OpenAPI.

## Todas as rotas (malha fechada)

32 clientes de ponta a ponta, 8 s por rota, descartando o 1º segundo (JIT). Rotas sem estado usam 4 processos geradores. Rotas que consomem uma fila de entidades (deletes, activate...) param quando a fila acaba, e os números delas valem para a janela curta. A = commitado no Windows, D = pools ajustados em contêiner. JSON: [endpoints-committed](endpoints-committed.json), [endpoints-docker-pool20](endpoints-docker-pool20.json).

| Rota | A ok/s | A p95 ms | D ok/s | D p50 ms | D p95 ms | D núcleos API / PG | Erros |
|---|---|---|---|---|---|---|---|
| `GET /` | 186 | 15.01 | 5.598 | 5.1 | 10.72 | 4.69 / 0.03 | A: 503 BUSY 19.405, 429 27.135 (bucket anônimo) |
| `GET /health` | 21.320 | 3.35 | 13.139 | 2.21 | 4.07 | 3.17 / 0.03 | D passa pelo túnel no HTTP |
| `GET /ready` | 2 | 4022.47 | 2.918 | 4.4 | 8.01 | 2.33 / 0.68 | A: 503 BUSY 61; D: 503 BUSY 25 |
| `GET /api/users/me` | 857 | 48.89 | 3.380 | 9.06 | 14.19 | 3.9 / 2.44 |  |
| `GET /api/workspaces` | 891 | 46.52 | 3.194 | 9.5 | 15.38 | 3.86 / 2.57 |  |
| `GET /api/workspaces/:id/boards` | 787 | 50.75 | 3.054 | 9.99 | 15.66 | 3.81 / 2.81 |  |
| `GET /api/workspaces/:id/members` | 738 | 62.67 | 2.863 | 10.56 | 16.67 | 3.67 / 2.87 |  |
| `GET /api/workspaces/:id/tags` | 794 | 48.17 | 3.130 | 9.7 | 15.54 | 3.81 / 2.76 |  |
| `GET /api/workspaces/:id/priorities` | 774 | 50.53 | 3.098 | 9.92 | 15.24 | 3.78 / 2.74 |  |
| `GET /api/workspaces/:id/invites` | 702 | 58.63 | 2.734 | 10.93 | 18.1 | 3.65 / 2.97 |  |
| `GET /api/workspaces/:id/invites/:token` | 796 | 49.33 | 3.073 | 9.91 | 15.84 | 3.78 / 2.67 |  |
| `GET /api/users?workspace_id&search` | 1.045 | 36.94 | 2.923 | 10.4 | 16.33 | 3.71 / 2.93 |  |
| `GET /api/boards/:boardId` | 799 | 48.66 | 1.863 | 16.37 | 24.95 | 3.49 / 3.2 |  |
| `GET /api/boards/:boardId/issues/:issueId/history` | 944 | 41.92 | 2.835 | 10.74 | 16.58 | 3.76 / 3.04 |  |
| `GET /api/boards/:boardId/sprints` | 1.072 | 34.86 | 3.112 | 9.9 | 15.06 | 3.85 / 2.71 |  |
| `GET /api/diagrams/:issueId` | 954 | 39.29 | 2.815 | 10.95 | 16.38 | 3.72 / 3 |  |
| `GET /api/notifications` | 1.173 | 34.86 | 3.318 | 9.02 | 15.15 | 3.85 / 2.45 | A: 503 BUSY 29 |
| `PATCH /api/users/me` | 921 | 42.5 | 2.498 | 11.96 | 20.07 | 4.4 / 2.61 |  |
| `PATCH /api/workspaces/:id` | 1.015 | 43.77 | 2.886 | 10.48 | 16.7 | 4.04 / 2.71 |  |
| `PATCH /api/boards/:boardId/issues/positions` | 792 | 49.26 | 2.152 | 14.13 | 22.14 | 3.97 / 3.3 |  |
| `PUT /api/diagrams` | 927 | 41.94 | 2.726 | 11.21 | 17.03 | 4.24 / 2.95 |  |
| `PATCH /api/notifications/:id/read` | n/m | n/m | 3.820 | 8.21 | 11.57 | 3.45 / 2.36 | A: harness rodou após o read-all, fila vazia |
| `POST /api/notifications/read-all` | 1.040 | 37.65 | 3.179 | 9.49 | 15.63 | 3.82 / 2.52 |  |
| `POST /api/workspaces` | 451 | 84.38 | 1.268 | 24.65 | 33.33 | 3.33 / 4.76 |  |
| `POST /api/workspaces/:id/boards` | 653 | 60.91 | 1.805 | 16.85 | 26.48 | 3.49 / 4 |  |
| `POST /api/workspaces/:id/invites` | 739 | 53.92 | 2.154 | 14.06 | 21.99 | 3.87 / 3.28 |  |
| `POST /api/workspaces/:id/invites/:token/accept` | 565 | 72.62 | 1.559 | 19.44 | 30.88 | 3.33 / 4.3 |  |
| `PATCH /api/workspaces/:id/members/:memberId/role` | 705 | 56.6 | 1.961 | 13.95 | 29.03 | 3.59 / 3.08 |  |
| `DELETE /api/workspaces/:id/members/:memberId` | 846 | 44.67 | 2.611 | 11.37 | 19.47 | 3.62 / 3.16 |  |
| `DELETE /api/workspaces/:id/invites/:inviteId` | 974 | 38.39 | 2.962 | 9.95 | 17.04 | 3.64 / 2.79 |  |
| `POST /api/workspaces/:id/tags` | 808 | 48.07 | 2.450 | 12.41 | 19.06 | 3.82 / 3.41 |  |
| `DELETE /api/workspaces/:id/tags/:tagId` | 932 | 45.9 | 2.911 | 10.31 | 16.88 | 3.7 / 2.85 |  |
| `POST /api/workspaces/:id/priorities` | 797 | 49.55 | 2.211 | 13.87 | 21.23 | 3.75 / 3.38 |  |
| `DELETE /api/workspaces/:id/priorities/:priorityId` | 848 | 46.24 | 2.897 | 10.67 | 15.38 | 3.71 / 3.17 |  |
| `POST /api/boards/:boardId/issues` | 531 | 77.06 | 1.660 | 18.42 | 27.54 | 3.7 / 3.75 |  |
| `DELETE /api/boards/:boardId/issues/:issueId` | 739 | 49.37 | 1.734 | 17.39 | 28.97 | 2.85 / 4.76 |  |
| `POST /api/boards/:boardId/sprints` | 915 | 42.91 | 2.501 | 12.3 | 18.22 | 3.92 / 2.71 |  |
| `POST /api/boards/:boardId/sprints/:sprintId/activate` | 804 | 53.15 | 2.648 | 11.58 | 17.12 | 3.64 / 3.17 |  |
| `POST /api/boards/:boardId/sprints/:sprintId/complete` | 628 | 63.58 | 960 | 32 | 51.32 | 2.21 / 6.09 |  |
| `DELETE /api/boards/:boardId/sprints/:sprintId` | 733 | 50.62 | 1.649 | 18.22 | 29.09 | 2.61 / 4.62 |  |
| `POST /api/boards/:boardId/sprints/:sprintId/issues` | 753 | 52.3 | 2.233 | 13.71 | 20.99 | 3.71 / 3.42 |  |
| `DELETE /api/diagrams/:issueId` | 844 | 49.29 | 1.801 | 11.44 | 115.39 | 2.85 / 2.34 |  |
| `POST /api/files/attachments` | 427 | 138.53 | 2.392 | 12.47 | 20.86 | 5.08 / 1.75 | A: 503 BUSY 21 |
| `GET /files/content` (assinado) | 200 | 15.31 | 4.812 | 6.33 | 9.64 | 4.43 / 0.03 | A: 429 29.795 (bucket anônimo), 503 BUSY 89 |
| `POST /api/files/avatar` | 543 | 74.62 | 2.494 | 12.02 | 20.12 | 4.8 / 2.02 |  |
| `DELETE /api/workspaces/:id` | 945 | 40.54 | 2.706 | 11.34 | 17.54 | 3.58 / 2.66 |  |
| `POST /api/auth/login` | 29 | 931.86 | 35 | 680.66 | 827.3 | 10.79 / 0.09 | bcrypt 12, 24 clientes |
| `POST /api/auth/register` | 27 | 1273.45 | 35 | 662.23 | 843.97 | 11.17 / 0.06 | bcrypt 12, 24 clientes |

## Próximos passos sugeridos, por ganho esperado

1. Corrigir o pool e a fila do Redis do limiter, e fazer o limiter em uma ida-e-volta.
2. Cortar o encanamento de transação: os `SET LOCAL` num statement só (ou por conexão), sem `setTransactionIsolation`/`setReadOnly` redundantes.
3. Ligar as métricas do Agroal para o `AdmissionFilter` funcionar; corrigir o `/ready` para usar uma conexão só.
4. Pool JDBC dimensionado pelo `max_connections` real (o kizuna usa 20).
5. Medir de novo com a API e o banco na mesma rede Linux (WSL2 nativo ou máquina Linux), que é o mais próximo de produção.
