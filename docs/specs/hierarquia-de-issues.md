# Spec: tipos de issue, hierarquia, labels, backlog e sprints

Status: **proposta para revisão** · 27/11/2026 · levity-api (Quarkus)

Decisões já tomadas: hierarquia de 3 níveis com épico como issue (modelo Jira); **épico por board**; **várias labels por issue**; **subtarefa aparece dentro do card do pai**, não como card. Sem workflows configuráveis, campos customizados ou tipos criados pelo usuário.

## 1. Objetivo

Dar ao levity o modelo de planejamento que o mercado consolidou:

- **tipos:** Épico, História, Tarefa, Bug e Subtarefa;
- **hierarquia:** Épico → História/Tarefa/Bug → Subtarefa;
- **categorização:** labels (várias por issue, aproveitando as tags atuais);
- **planejamento:** backlog ordenável e controle completo de sprints;
- **identidade:** chave legível por workspace (`LEV-123`).

**Fora de escopo:**
- workflows e status configuráveis;
- campos customizados;
- mais de 3 níveis de hierarquia;
- épico que atravessa boards;
- issue movida entre boards;
- releases/versões;
- links genéricos entre issues ("bloqueia", "duplica"). Fica para uma v2, numa tabela `issue_links`.

## 2. Modelo

### 2.1 Tipos

| Tipo | Pode ter pai | Pode ter filhos | Entra em sprint | Story points | Aparece no board |
|---|---|---|---|---|---|
| `EPIC` | não | História, Tarefa, Bug | **não** (atravessa sprints) | derivados (soma dos filhos) | não; lista/filtro de épicos |
| `STORY` | Épico (opcional) | Subtarefa | sim | sim | sim |
| `TASK` | Épico (opcional) | Subtarefa | sim | sim | sim |
| `BUG` | Épico (opcional) | Subtarefa | sim | sim | sim |
| `SUBTASK` | **obrigatório**: História, Tarefa ou Bug | não | segue o pai, não tem linha própria | **não** (só `estimated_hours`) | dentro do card do pai |

Issues existentes viram `TASK`. Como a matriz fixa os tipos de pai e filho, ciclo é impossível: não é preciso percorrer a árvore.

### 2.2 Campos novos em `issues`

| Campo | Tipo | Regra |
|---|---|---|
| `issue_type` | `issue_type_enum` | obrigatório, default `TASK` |
| `parent_id` | uuid, opcional | mesmo board (garantido por FK composta) e tipo conforme 2.1 |
| `board_id` | uuid | **desnormalizado e imutável** (a coluna já define o board). Ver 3.1 |
| `workspace_id` | uuid | **desnormalizado e imutável**, pelo mesmo motivo |
| `number` | int | sequencial por workspace, nunca reutilizado. Chave exibida: `{issue_key_prefix}-{number}` |
| `severity` | `bug_severity_enum`, opcional | só em `BUG`: `CRITICAL`, `MAJOR`, `MINOR`, `TRIVIAL` |
| `steps_to_reproduce` | text, opcional (≤ 10.000) | só em `BUG` |
| `backlog_position` | float8 | ordem no backlog (mesma técnica de `position`: valor entre os vizinhos) |
| `updated_at` | timestamptz | atualizado em todo PATCH |

Em `workspaces`: `issue_key_prefix` (2 a 10 caracteres, `[A-Z][A-Z0-9]*`) e `next_issue_number`.

### 2.3 Labels

As tags de workspace (`workspace_tags`) passam a ser **labels**. A nova tabela `issue_labels` liga N labels a uma issue, com no máximo 10 por issue. `issues.tag_id` fica **depreciado por uma versão**: é migrado para `issue_labels`, continua aceito na entrada e volta na resposta como a primeira label. A V5 remove a coluna depois que o frontend migrar.

### 2.4 Quando uma issue está "concluída"

**Proposta: está concluída a issue numa coluna com `column_type = 'DONE'`** (equivalente à "categoria de status" do Jira). Hoje a conclusão de sprint usa `progress = 100`, e isso muda. O `progress` continua existindo como campo manual. Ver ponto em aberto 1.

### 2.5 Regras de negócio (`modules/board/domain/IssueRules`, puro e testado em unidade)

1. **Pai:** a matriz da seção 2.1. Pai de outro board responde 404 (não confirma que o id existe). Pai do tipo errado responde 400 `PARENT_TYPE`.
2. **Subtarefa sem pai:** 400 `PARENT_REQUIRED`.
3. **Pontos:**
   - `story_points` em `EPIC` ou `SUBTASK`: 400 `POINTS_NOT_ALLOWED`.
   - O épico exibe a soma dos pontos dos filhos e a soma dos concluídos.
4. **Campos de bug** (`severity`, `steps_to_reproduce`) fora de `BUG`: 400 `BUG_FIELDS`. Ao mudar de `BUG` para outro tipo, esses campos são limpos.
5. **Troca de tipo:**
   - Para `EPIC`: exige sem pai, sem subtarefas e fora de sprint aberta (400 `TYPE_CHANGE` ou 409 `ISSUE_IN_OPEN_SPRINT`).
   - Para `SUBTASK`: exige pai válido, sem filhos e fora de sprint.
   - De `EPIC` para outro tipo: exige sem filhos.
   - Entre `STORY`, `TASK` e `BUG`: livre.
6. **Exclusão:**
   - Apagar `EPIC` desvincula os filhos (`parent_id = NULL`).
   - Apagar `STORY`, `TASK` ou `BUG` apaga as subtarefas na mesma transação (comportamento do Jira).
   - Apagar `SUBTASK` não afeta nada além dela.
7. **Sprint:**
   - Só `STORY`, `TASK` e `BUG` entram (400 `SPRINT_TYPE`).
   - Uma issue está em **no máximo uma sprint aberta** (`PLANNING` ou `ACTIVE`).
   - A subtarefa pertence à sprint do pai.
   - O carry-over da conclusão leva o pai, e com ele as subtarefas.
   - A velocidade conta só issues de sprint concluídas (2.4).
8. **Labels:** todas do mesmo workspace (FK composta; uma de fora responde 404), no máximo 10 (400 `LABEL_LIMIT`), sem repetição.
9. **Escopo:** todo id recebido do cliente (pai, labels, responsável, sprint, coluna) é validado contra o board ou workspace da URL. O que é de fora responde **404**. Isso aplica, de saída, a lição dos achados nº 5, 11 e 15 de [FINDINGS.md](../security/FINDINGS.md).

## 3. Banco: migration V4

### 3.1 Por que desnormalizar `board_id` e `workspace_id`

Hoje o board de uma issue só se descobre via `board_columns`, e foi assim que o `move` deixou passar issue de outro workspace (achado nº 11). Com `board_id` e `workspace_id` na própria linha, imutáveis, **o banco passa a garantir o escopo** por FKs compostas:

- coluna e issue são do mesmo board;
- pai e filho são do mesmo board;
- label e issue são do mesmo workspace.

Uma regra esquecida na aplicação deixa de virar vazamento. O snapshot e o backlog também deixam de precisar do JOIN com colunas.

### 3.2 `V4__issue_hierarchy.sql`

```sql
CREATE TYPE issue_type_enum AS ENUM ('EPIC', 'STORY', 'TASK', 'BUG', 'SUBTASK');
CREATE TYPE bug_severity_enum AS ENUM ('CRITICAL', 'MAJOR', 'MINOR', 'TRIVIAL');

-- Chave por workspace
ALTER TABLE workspaces
  ADD COLUMN issue_key_prefix varchar(10),
  ADD COLUMN next_issue_number int NOT NULL DEFAULT 1;
UPDATE workspaces
SET issue_key_prefix = COALESCE(NULLIF(upper(left(regexp_replace(name, '[^A-Za-z0-9]', '', 'g'), 3)), ''), 'LEV');
UPDATE workspaces SET issue_key_prefix = 'W' || issue_key_prefix WHERE issue_key_prefix !~ '^[A-Z]';
ALTER TABLE workspaces ALTER COLUMN issue_key_prefix SET NOT NULL,
  ADD CONSTRAINT ck_workspaces_issue_key_prefix CHECK (issue_key_prefix ~ '^[A-Z][A-Z0-9]{1,9}$');

-- Alvos das FKs compostas
ALTER TABLE boards ADD CONSTRAINT uq_boards_id_workspace UNIQUE (id, workspace_id);
ALTER TABLE board_columns ADD CONSTRAINT uq_board_columns_id_board UNIQUE (id, board_id);
ALTER TABLE workspace_tags ADD CONSTRAINT uq_workspace_tags_id_workspace UNIQUE (id, workspace_id);

ALTER TABLE issues
  ADD COLUMN board_id uuid,
  ADD COLUMN workspace_id uuid,
  ADD COLUMN issue_type issue_type_enum NOT NULL DEFAULT 'TASK',
  ADD COLUMN parent_id uuid,
  ADD COLUMN number int,
  ADD COLUMN severity bug_severity_enum,
  ADD COLUMN steps_to_reproduce text,
  ADD COLUMN backlog_position float8 NOT NULL DEFAULT 0,
  ADD COLUMN updated_at timestamptz NOT NULL DEFAULT now();

UPDATE issues i SET board_id = c.board_id, workspace_id = b.workspace_id
FROM board_columns c JOIN boards b ON b.id = c.board_id
WHERE c.id = i.column_id;

WITH numbered AS (
  SELECT id, row_number() OVER (PARTITION BY workspace_id ORDER BY created_at, id) AS n FROM issues
)
UPDATE issues i SET number = numbered.n, backlog_position = numbered.n FROM numbered WHERE numbered.id = i.id;

UPDATE workspaces w
SET next_issue_number = COALESCE((SELECT max(number) FROM issues i WHERE i.workspace_id = w.id), 0) + 1;

ALTER TABLE issues
  ALTER COLUMN board_id SET NOT NULL,
  ALTER COLUMN workspace_id SET NOT NULL,
  ALTER COLUMN number SET NOT NULL,
  DROP CONSTRAINT fk_issues_column,
  ADD CONSTRAINT uq_issues_id_board UNIQUE (id, board_id),
  ADD CONSTRAINT uq_issues_id_workspace UNIQUE (id, workspace_id),
  ADD CONSTRAINT uq_issues_workspace_number UNIQUE (workspace_id, number),
  -- coluna e issue no mesmo board; apagar a coluna apaga as issues (comportamento atual)
  ADD CONSTRAINT fk_issues_column_board FOREIGN KEY (column_id, board_id)
      REFERENCES board_columns (id, board_id) ON DELETE CASCADE,
  ADD CONSTRAINT fk_issues_board_workspace FOREIGN KEY (board_id, workspace_id)
      REFERENCES boards (id, workspace_id) ON DELETE CASCADE,
  -- pai no mesmo board; apagar o pai só desvincula (a aplicação apaga subtarefas antes, regra 6)
  ADD CONSTRAINT fk_issues_parent_same_board FOREIGN KEY (parent_id, board_id)
      REFERENCES issues (id, board_id) ON DELETE SET NULL (parent_id),
  ADD CONSTRAINT ck_issues_not_own_parent CHECK (parent_id IS NULL OR parent_id <> id),
  ADD CONSTRAINT ck_issues_epic_root CHECK (issue_type <> 'EPIC' OR parent_id IS NULL),
  ADD CONSTRAINT ck_issues_bug_fields CHECK (issue_type = 'BUG' OR (severity IS NULL AND steps_to_reproduce IS NULL)),
  ADD CONSTRAINT ck_issues_points CHECK (issue_type IN ('STORY', 'TASK', 'BUG') OR story_points IS NULL);

CREATE INDEX idx_issues_parent ON issues (parent_id) WHERE parent_id IS NOT NULL;
CREATE INDEX idx_issues_board_type ON issues (board_id, issue_type);
CREATE INDEX idx_issues_board_backlog ON issues (board_id, backlog_position, id)
  WHERE issue_type IN ('STORY', 'TASK', 'BUG');

-- Labels: N por issue, sempre do mesmo workspace (FK composta nos dois lados)
CREATE TABLE issue_labels (
  issue_id uuid NOT NULL,
  tag_id uuid NOT NULL,
  workspace_id uuid NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pk_issue_labels PRIMARY KEY (issue_id, tag_id),
  CONSTRAINT fk_issue_labels_issue FOREIGN KEY (issue_id, workspace_id)
      REFERENCES issues (id, workspace_id) ON DELETE CASCADE,
  CONSTRAINT fk_issue_labels_tag FOREIGN KEY (tag_id, workspace_id)
      REFERENCES workspace_tags (id, workspace_id) ON DELETE CASCADE
);
CREATE INDEX idx_issue_labels_tag ON issue_labels (tag_id);

INSERT INTO issue_labels (issue_id, tag_id, workspace_id)
SELECT i.id, i.tag_id, i.workspace_id
FROM issues i JOIN workspace_tags t ON t.id = i.tag_id AND t.workspace_id = i.workspace_id
WHERE i.tag_id IS NOT NULL;
```

`U4__issue_hierarchy.sql` desfaz na ordem inversa. Ele recria `fk_issues_column` e **perde** labels além da primeira; a primeira continua em `issues.tag_id`. O `MigrationRoundTripIT` deve cobrir V4 ida e volta.

### 3.3 Pontos de atenção

- **Validado em 27/11** contra o banco de carga (37 mil issues, 1.000 workspaces; transação com ROLLBACK). Roda em ~15 s, dos quais 8,5 s são o backfill de `number` e 3,8 s o de `board_id`/`workspace_id`. O banco recusou pai de outro board, coluna de outro board, label de outro workspace e épico com pai; aceitou pai do mesmo board.
- `ON DELETE SET NULL (parent_id)` com lista de colunas exige PostgreSQL ≥ 15. O projeto usa o 16.
- O DDL reescreve `issues` (colunas NOT NULL, índices). Em base grande, rode fora do horário de pico ou divida em duas migrations: colunas e backfill primeiro, constraints com `NOT VALID` + `VALIDATE CONSTRAINT` depois.
- **Numeração:** `UPDATE workspaces SET next_issue_number = next_issue_number + 1 ... RETURNING` trava a linha do workspace até o commit, o que serializa a criação de issues *dentro* de um workspace. Ordem de locks na criação: coluna (WIP), depois workspace. Aceitável nos volumes de kanban; se virar gargalo, troque por uma sequence por workspace.
- `ownership.json`: `issue_labels` pertence ao módulo `board`. O contador fica em `workspaces` (módulo `workspace`), exposto por `WorkspaceAccess.nextIssueNumber(tx, workspaceId)`, que devolve número e prefixo.

## 4. API

Convenções atuais: snake_case, enums em UPPER_SNAKE_CASE, erro `{ code, reason? }`. Tudo sob `/api`.

### 4.1 Representação da issue (campos novos)

```ts
type Issue = {
  // ...campos atuais (id, content, position, column_id, assignee_id, priority_id, story_points, ...)
  key: string;                 // "LEV-123"
  number: number;
  issue_type: 'EPIC' | 'STORY' | 'TASK' | 'BUG' | 'SUBTASK';
  parent_id: string | null;
  board_id: string;
  label_ids: string[];
  tag_id: string | null;       // DEPRECIADO: primeira label; sai na V5
  severity: 'CRITICAL' | 'MAJOR' | 'MINOR' | 'TRIVIAL' | null;
  steps_to_reproduce: string | null;
  backlog_position: number;
  done: boolean;               // coluna DONE (2.4)
  updated_at: string;
  children?: { total: number; done: number; points: number; done_points: number }; // EPIC e pais de subtarefas
};
```

### 4.2 Issues

| Método | Rota | Quem | Mudança |
|---|---|---|---|
| POST | `/boards/:boardId/issues` | ADMIN/EDITOR do board | + `issue_type`, `parent_id`, `label_ids`, `severity`, `steps_to_reproduce`. Aloca `number`. `tag_id` aceito e convertido em label |
| PATCH | `/boards/:boardId/issues/:issueId` | ADMIN/EDITOR | **Rota nova no port** (existia na API Node). Todos os campos opcionais; `parent_id: null` desvincula; `label_ids` substitui o conjunto. Troca de tipo pela regra 5. Grava evento no histórico para tipo, pai, labels, responsável e coluna |
| GET | `/boards/:boardId/issues/:issueId` | qualquer membro do board | **Nova.** Issue + `parent` (resumo) + `children` (lista, até 500) + `labels` + `sprint` (`{ id, name, status }` ou `null`) |
| DELETE | `/boards/:boardId/issues/:issueId` | ADMIN/EDITOR | Regra 6 |
| PATCH | `/boards/:boardId/issues/positions` | ADMIN/EDITOR | Sem mudança de contrato. Recusa `EPIC`/`SUBTASK` no lote (400 `MOVE_TYPE`) e **aplica WIP** (hoje trava a coluna mas não conta) |
| GET | `/workspaces/:id/issues/by-number/:number` | membro do workspace **e** do board da issue | **Nova.** Resolve `LEV-123` em `{ board_id, issue_id }` para links. Sem acesso ao board: 404 |

### 4.3 Board, épicos e backlog

| Método | Rota | Quem | Comportamento |
|---|---|---|---|
| GET | `/boards/:boardId` | membro | Snapshot. `issues` passa a trazer só `STORY`/`TASK`/`BUG`, cada uma com `children` das subtarefas. Novo `epics: [{ id, key, content, done, children }]` para filtros. Novo parâmetro `?sprint=active` (só issues da sprint ativa). Novo `truncated: boolean` quando bate o limite de 500 |
| GET | `/boards/:boardId/epics` | membro | Épicos com progresso. `?include_done=false` por padrão |
| GET | `/boards/:boardId/backlog` | membro | `STORY`/`TASK`/`BUG` **fora de sprint aberta**, por `backlog_position`. Filtros: `issue_type`, `label_id`, `epic_id`, `assignee_id`, `q` (texto). Paginação por keyset: `limit` ≤ 100 e `cursor` opaco |
| PATCH | `/boards/:boardId/backlog/positions` | ADMIN/EDITOR | `[{ id, backlog_position }]`, até 200 itens, todos do board (lote inteiro ou nada) |

### 4.4 Sprints (completa o que o port não tem)

| Método | Rota | Quem | Comportamento |
|---|---|---|---|
| GET | `/boards/:boardId/sprints` | membro | Existe. + métricas (`total_issues`, `done_issues`, `points`, `done_points`) |
| GET | `/boards/:boardId/sprints/active` | membro | **Nova no port.** Sprint ativa ou `null` |
| GET | `/boards/:boardId/sprints/:sprintId` | membro | **Nova no port.** Sprint + issues (com `children`) em ordem |
| PATCH | `/boards/:boardId/sprints/:sprintId` | ADMIN/EDITOR | **Nova no port.** `name`, `goal`, `start_date`, `end_date`, `capacity_points`. Só `PLANNING`/`ACTIVE`; `start_date ≤ end_date` |
| POST | `/boards/:boardId/sprints/:sprintId/issues` | ADMIN/EDITOR | Existe. Regra 7: 400 `SPRINT_TYPE`; 409 `ISSUE_IN_OPEN_SPRINT` se já estiver em outra sprint aberta |
| PUT | `/boards/:boardId/issues/:issueId/sprint` | ADMIN/EDITOR | **Nova.** `{ sprint_id: string \| null }` move a issue entre sprints ou de volta ao backlog, **atomicamente**. É o "arrastar do backlog para a sprint" |
| DELETE | `/boards/:boardId/sprints/:sprintId/issues/:issueId` | ADMIN/EDITOR | **Nova no port.** Volta ao backlog |
| PATCH | `/boards/:boardId/sprints/:sprintId/issues/reorder` | ADMIN/EDITOR | **Nova no port.** `[{ id, position }]`, todos da sprint |
| POST | `.../activate`, `.../complete`, `DELETE .../:sprintId` | ADMIN/EDITOR | Existem. `complete` usa a definição de concluído de 2.4 |

### 4.5 Workspace

`PATCH /workspaces/:id` (OWNER/ADMIN) aceita `issue_key_prefix`. As chaves são calculadas na leitura (prefixo + número), então **trocar o prefixo muda todas as chaves exibidas**; links antigos por chave quebram. Os links por id continuam valendo. Ver ponto em aberto 4.

### 4.6 Erros novos

| HTTP | `reason` |
|---|---|
| 400 | `PARENT_TYPE`, `PARENT_REQUIRED`, `POINTS_NOT_ALLOWED`, `BUG_FIELDS`, `TYPE_CHANGE`, `SPRINT_TYPE`, `LABEL_LIMIT`, `MOVE_TYPE`, `WIP_LIMIT` (já existe), `ISSUE_KEY_PREFIX` |
| 404 | pai, label, sprint, coluna ou responsável de outro board/workspace. **Nunca 400**, para não confirmar que o id existe |
| 409 | `ISSUE_IN_OPEN_SPRINT` |

## 5. Permissões

| Ação | VIEWER | EDITOR | ADMIN (board) | Observação |
|---|---|---|---|---|
| Ler issue, board, backlog, épicos, sprints | ✓ | ✓ | ✓ | Exige também membership ativa no workspace (correção nº 1) |
| Criar, editar, mover, apagar issue | — | ✓ | ✓ | |
| Gerir sprint (criar, editar, ativar, concluir, montar) | — | ✓ | ✓ | Igual hoje |
| Labels: criar e apagar a definição | — | — | — | OWNER/ADMIN **do workspace** (igual às tags hoje) |
| Labels: aplicar numa issue | — | ✓ | ✓ | |
| Trocar `issue_key_prefix` | — | — | — | OWNER/ADMIN do workspace |

## 6. Desempenho

O snapshot é a rota mais chamada (25% do mix da carga). Meta: **no máximo 5 queries por snapshot**, todas com índice:

1. checagem de papel;
2. colunas;
3. issues de topo (`board_id`, `issue_type`), com a contagem de comentários agregada numa query só e não por linha;
4. `children`: um `GROUP BY parent_id` sobre o board;
5. labels: `WHERE issue_id = ANY(?)`.

Hoje cada transação paga ~7 statements de encanamento ([RESULTS.md](../load/RESULTS.md)); vale corrigir isso antes ou junto, ou o snapshot novo fica mais lento do que precisa.

Repetir a ladder de [scripts/load](../../scripts/load/README.md) antes e depois. O seed passa a criar épicos, subtarefas e labels.

## 7. Testes

- **Unidade (`IssueRules`, `SprintRules`):** a matriz de pai × filho inteira; troca de tipo (todas as transições); pontos; campos de bug; regra de sprint; definição de concluído e velocidade.
- **Integração (Testcontainers, como `InviteConcurrencyIT`):**
  - V4 ida e volta com dados;
  - as FKs compostas recusando pai, coluna e label de fora;
  - dois `create` concorrentes no mesmo workspace sem número repetido;
  - `PUT /sprint` concorrente sem deixar a issue em duas sprints abertas.
- **Segurança (`scripts/load/security.cjs`):** pai de outro board, label de outro workspace, `by-number` sem acesso ao board, `PUT /sprint` com sprint de outro board, backlog reorder com id de fora. Todos devem dar 404.
- **Smoke:** as rotas novas entram em `smoke.cjs`, e o `OpenApiRoutesTest` continua igualando o `openapi.yaml`.

## 8. Entrega em fases

| Fase | Conteúdo | Quebra contrato? |
|---|---|---|
| **0. Pré-requisitos** | `PATCH /issues/:id` no port; decidir 2.4; (recomendado) cortar o encanamento de transação | não |
| **1. Tipos e hierarquia** | V4; `IssueRules`; create/patch/detail/delete com tipo e pai; snapshot com `children` e `epics`; chave `LEV-123` | não (campos novos; issues antigas viram TASK) |
| **2. Labels** | `issue_labels`, `label_ids` em create/patch/snapshot; `tag_id` espelhado | não |
| **3. Backlog e sprints** | backlog + ordenação; rotas de sprint que faltam; `PUT /issues/:id/sprint`; conclusão por coluna DONE | **sim**, se 2.4 for aprovado (velocidade muda de critério) |
| **4. Épicos e links** | `/epics`, progresso, `by-number`, troca de prefixo | não |
| **5. Limpeza** | V5 remove `issues.tag_id` depois que o web migrar | **sim** |

## 9. Pontos em aberto (precisam de decisão)

1. **Concluído = coluna DONE** (recomendado, padrão do mercado) ou manter `progress = 100`? Muda a velocidade das sprints já concluídas? Recomendo não recalcular as passadas.
2. **Snapshot por padrão:** todas as issues de topo (compatível com hoje) ou só a sprint ativa quando houver uma (como o board Scrum do Jira)? Recomendo manter **todas** por padrão e o frontend pedir `?sprint=active`.
3. **Adicionar issue que já está em outra sprint aberta:** 409 (proposto; o frontend usa `PUT /sprint` para mover) ou mover automaticamente?
4. **Troca de prefixo:** permitir livremente (chaves antigas deixam de resolver) ou guardar o histórico de prefixos para redirecionar, como o Jira? Recomendo permitir e não redirecionar na v1.
5. **Frontend:** o `levity-web` ainda chama um contrato anterior ao atual (`/workspaces/:id/cards`, `/lists`, sprints por workspace). Essa migração é pré-requisito para usar qualquer coisa desta spec e não está documentada.
