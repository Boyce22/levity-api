# Segurança: achados e correções (27/11/2026)

Origem: o teste de carga ([docs/load/RESULTS.md](../load/RESULTS.md)), o smoke de todas as rotas e uma leitura dirigida do código de autorização. **Não foi uma auditoria completa**; ver "Fora do escopo" no fim.

Cada correção tem uma tentativa de exploração em [`scripts/load/security.cjs`](../../scripts/load/security.cjs), que roda contra a API real. Resultado depois das correções: **18/18 tentativas recusadas**. Smoke 59/59, 24 testes unitários passando.

| # | Achado | Gravidade | Correção |
|---|---|---|---|
| 11 | **`PATCH /boards/:id/issues/positions` movia issue de qualquer board.** As colunas eram conferidas, as issues não. Um editor do board A puxava uma issue do workspace B para uma coluna sua e lia o conteúdo dela no snapshot. | Crítica | `IssueRepository.move` trava só as issues do board e recusa o lote inteiro (404) se alguma for de fora; o UPDATE repete o filtro. |
| 13 | **Escalada para OWNER.** Um ADMIN criava convite com `workspace_role: OWNER`, aceitava e virava dono. O mesmo upsert rebaixava: um OWNER que aceitasse convite MEMBER perdia o papel. | Crítica | `MembershipRules.ensureCanInvite` (ADMIN só convida MEMBER). O upsert de workspace e de board usa `LEAST(...)` e nunca reduz papel. |
| 1 | **Membro removido continuava lendo e escrevendo no board.** `removeMember` não tocava `board_members`. | Alta | A remoção revoga as memberships de board (`BoardAccess.revokeInWorkspace`), e o papel no board só vale com membership ativa no workspace (JOIN). Isso cobre também as linhas que já estão inconsistentes no banco. |
| 14 | **Workspace apagado continuava acessível** pelos ids (só sumia da listagem). | Alta | `activeRole` e o papel no board ignoram workspace com `deleted_at`. |
| 2 | **`X-Forwarded-For` forjável burlava o rate limit** (bucket = hash do cabeçalho), o que liberava força bruta no login. | Alta | O bucket usa o IP do socket. O XFF só vale via `quarkus.http.proxy.*` com proxy confiável declarado (comentado em `application.properties`). |
| 3 | **Bloqueio global de login:** sem XFF, todos os anônimos dividiam um bucket de 100 req/15 min. | Alta (DoS) | Mesmo da #2: um bucket por IP real. |
| 2b | **Sem freio de tentativas por conta.** | Média | 10 falhas por username em 15 min → 429, checado antes do bcrypt (`levity.rate-limit.login-*`). |
| 12 | **Diretório de membros de qualquer workspace** via `GET /api/users?workspace_id=` para qualquer usuário logado. | Média | Exige membership no workspace. |
| 5 | **Exclusão de tag/prioridade de outro workspace** pela URL do próprio. | Média | DELETE filtra por `workspace_id`. |
| 15 | **Responsável arbitrário:** qualquer user id virava `assignee_id` e recebia notificação. | Média | O responsável precisa ser membro ativo do board (400 `ASSIGNEE`). |
| 4 | **Redis do rate limiter derrubava a API acima de ~24 requisições simultâneas** (pool 8, fila 16, falha fechada → 503 BUSY), e o load shedding nunca disparava (métricas do Agroal desligadas). | Média (DoS) | Pool 32, fila 1024. O limiter usa uma ida ao Redis só (script Lua com INCR + EXPIRE; também elimina chave sem TTL após crash). Métricas do Agroal ligadas; limite de espera configurável, padrão 64. |
| 6 | **`/q/metrics` (e `/q/openapi` em prod) públicos** na porta da API. | Média | Porta de gerenciamento separada (`quarkus.management.port`, 9000) e nome correto da propriedade do OpenAPI. **Não exponha a 9000 no balanceador público.** |
| 7 | **`/ready` público segurava 2 conexões do pool** por chamada. | Média (DoS) | Uma conexão só e veredito em cache por 1 s (`tryLock`, sem prender a thread portadora). |
| 16 | **Enumeração de usernames pelo tempo do login** (inexistente: instantâneo; existente: ~300 ms de bcrypt). | Baixa | Username inexistente também roda bcrypt (contra um hash isca). Medido: 257 ms × 257 ms. |
| 8 | **Upload confiava no Content-Type do cliente.** | Baixa | O tipo vem da assinatura dos bytes (`ImageSignature`) e precisa bater com o declarado. |
| 10 | **Convite ignorava o `:id` da URL.** | Baixa | GET e accept exigem que o token seja do workspace da URL (404). |
| 9 | **Assinatura do download comparada com `String.equals`.** | Baixa | `MessageDigest.isEqual` (tempo constante), e um `exp` malformado dá 403 em vez de 500. |

## Mudanças de comportamento que o deploy precisa saber

- **Métricas e health do Quarkus mudaram para a porta 9000** (`/q/metrics`, `/q/health`). Ajuste o scrape do Prometheus e não publique essa porta.
- **Atrás de proxy:** sem `quarkus.http.proxy.trusted-proxies`, todos os anônimos aparecem com o IP do proxy e voltam a dividir um bucket. Configure o proxy confiável e faça o proxy *sobrescrever* o `X-Forwarded-For`.
- **Sobrecarga agora responde 503 OVERLOADED rápido** em vez de enfileirar por segundos. Na rodada de carga ([ladder-docker-fixed](../load/ladder-docker-fixed.json)), a 2.000/s o p95 caiu de 1,4 s para 65 ms. Sob sobrecarga pesada (3.333/s), porém, a vazão útil caiu de ~1.790 para ~1.370/s, porque cada recusa ainda paga autenticação, Redis e log. Ajuste em `levity.admission.pool-wait-ceiling`.
- `POST /invites/:token/accept` com idempotency key: o hash da requisição agora inclui o workspace da URL.

## Ainda em aberto (não corrigido)

- **O limite de 100 requisições/15 min por usuário autenticado** inviabiliza uma SPA (uma tela de board faz várias chamadas; arrastar cards gera rajadas). Não é falha de segurança, mas vai gerar 429 para uso normal. Decidir o teto (`levity.rate-limit.requests`).
- **O `move` não aplica o limite de WIP**, embora a documentação diga que aplica. As colunas são travadas, mas não contadas.
- **`avatar_url` volta como chave crua** (`avatars/<id>.webp`) e não como URL. Bug funcional.
- **Enumeração de username no `register`** (409 CONFLICT): inerente ao fluxo; mitigar só com verificação por e-mail.

## Fora do escopo desta rodada

Matriz completa de permissões rota × papel (VIEWER/EDITOR/ADMIN/de fora), ataques ao JWT (`alg`, `exp`, troca de `id`), injeção, limites de entrada em todos os campos, revisão de dependências, cabeçalhos/TLS de produção e revisão do frontend.
