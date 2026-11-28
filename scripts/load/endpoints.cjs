'use strict';
// Closed-loop saturation per route: C clients back to back for D seconds, one route at a time.
// Answers "how many useful responses per second does this route give, alone, on this machine".
// node scripts/load/endpoints.cjs --c=32 --dur=8 --label=committed --out=docs/load/endpoints-committed.json
const fs = require('node:fs');
const path = require('node:path');
const { fork, execFileSync } = require('node:child_process');
const { request, agent, PNG, multipart, psql, startRateLimitReset, summarize, processSample, javaPid, mintToken, PASSWORD } = require('./lib.cjs');

const args = Object.fromEntries(process.argv.slice(2).map((a) => a.replace(/^--/, '').split('=')));
const C = Number(args.c || 32);
const DUR = Number(args.dur || 8) * 1000;
const SKIP = 1000; // first second of each route is JIT/warm cache; counted apart
const PAR = Number(args.workers || 4);
const ONLY = args.only ? new Set(args.only.split(',')) : null;
const seed = JSON.parse(fs.readFileSync(path.resolve(__dirname, '../../.load/seed.json'), 'utf8'));
for (const u of seed.users) u.token = mintToken(u.id, u.username); // seed tokens expire in 24 h
const U = seed.users;
const WS = seed.workspaces;
const W = WS.length;
const RUN = Date.now().toString(36);

const owner = (w) => U[w.owner].token;
const member = (w, i) => U[w.members[i % w.members.length]].token;
const anyMemberUser = (i) => { const w = WS[i % W]; return U[w.members[Math.floor(i / W) % w.members.length]]; };

// Queues that write routes fill and later routes consume.
const Q = {
  ws: [], boards: [], invites: [], accepted: [], tags: [], priorities: [], issues: [],
  sprintActivate: [], sprintDelete: [], activated: [], diagrams: [], attachments: [], notifications: [],
  sprintBoards: new Set(),
};
const take = (q) => (q.length ? q.shift() : null);

const today = new Date().toISOString().slice(0, 10);
const later = new Date(Date.now() + 14 * 864e5).toISOString().slice(0, 10);
const diagram = { elements: [{ type: 'rect', x: 10, y: 10, width: 100, height: 50 }, { type: 'path', points: [{ x: 0, y: 0 }, { x: 20, y: 30 }] }] };

// parallel: stateless, safe to spread across worker processes. next(i) returns a request or null when exhausted.
const ROUTES = [
  { name: 'GET /', parallel: true, next: () => ['GET', '/'] },
  { name: 'GET /health', parallel: true, next: () => ['GET', '/health'] },
  { name: 'GET /ready', parallel: true, next: () => ['GET', '/ready'] },
  { name: 'GET /api/users/me', parallel: true, next: (i) => ['GET', '/api/users/me', { token: U[i % U.length].token }] },
  { name: 'GET /api/workspaces', parallel: true, next: (i) => ['GET', '/api/workspaces', { token: anyMemberUser(i).token }] },
  { name: 'GET /api/workspaces/:id/boards', parallel: true, next: (i) => { const w = WS[i % W]; return ['GET', `/api/workspaces/${w.id}/boards`, { token: member(w, i) }]; } },
  { name: 'GET /api/workspaces/:id/members', parallel: true, next: (i) => { const w = WS[i % W]; return ['GET', `/api/workspaces/${w.id}/members`, { token: member(w, i) }]; } },
  { name: 'GET /api/workspaces/:id/tags', parallel: true, next: (i) => { const w = WS[i % W]; return ['GET', `/api/workspaces/${w.id}/tags`, { token: member(w, i) }]; } },
  { name: 'GET /api/workspaces/:id/priorities', parallel: true, next: (i) => { const w = WS[i % W]; return ['GET', `/api/workspaces/${w.id}/priorities`, { token: member(w, i) }]; } },
  { name: 'GET /api/workspaces/:id/invites', parallel: true, next: (i) => { const w = WS[i % W]; return ['GET', `/api/workspaces/${w.id}/invites`, { token: owner(w) }]; } },
  { name: 'GET /api/workspaces/:id/invites/:token', parallel: true, next: (i) => { const w = WS[i % W]; return ['GET', `/api/workspaces/${w.id}/invites/${w.invite}`, { token: U[i % U.length].token }]; } },
  { name: 'GET /api/users?workspace_id&search', parallel: true, next: (i) => { const w = WS[i % W]; return ['GET', `/api/users?workspace_id=${w.id}&search=lt`, { token: member(w, i) }]; } },
  { name: 'GET /api/boards/:boardId', parallel: true, next: (i) => { const w = WS[i % W]; return ['GET', `/api/boards/${w.board}`, { token: member(w, i) }]; } },
  { name: 'GET /api/boards/:boardId/issues/:issueId/history', parallel: true, next: (i) => { const w = WS[i % W]; return ['GET', `/api/boards/${w.board}/issues/${w.issues[i % w.issues.length]}/history`, { token: member(w, i) }]; } },
  { name: 'GET /api/boards/:boardId/sprints', parallel: true, next: (i) => { const w = WS[i % W]; return ['GET', `/api/boards/${w.board}/sprints`, { token: member(w, i) }]; } },
  { name: 'GET /api/diagrams/:issueId', parallel: true, next: (i) => { const w = WS[i % W]; return ['GET', `/api/diagrams/${w.issues[i % 3]}`, { token: member(w, i) }]; } },
  { name: 'GET /api/notifications', parallel: true, next: (i) => { const w = WS[i % W]; return ['GET', '/api/notifications', { token: member(w, i) }]; } },

  { name: 'PATCH /api/users/me', parallel: true, next: (i) => ['PATCH', '/api/users/me', { token: U[i % U.length].token, json: { bio: `bio ${i}` } }] },
  { name: 'PATCH /api/workspaces/:id', parallel: true, next: (i) => { const w = WS[i % W]; return ['PATCH', `/api/workspaces/${w.id}`, { token: owner(w), json: { name: `Load WS ${i}` } }]; } },
  { name: 'PATCH /api/boards/:boardId/issues/positions', parallel: true, next: (i) => { const w = WS[i % W]; return ['PATCH', `/api/boards/${w.board}/issues/positions`, { token: member(w, i), json: [{ id: w.issues[(i >> 3) % w.issues.length], position: i % 100, column_id: w.columns[i % w.columns.length] }] }]; } },
  { name: 'PUT /api/diagrams', next: (i) => { const w = WS[i % W]; const issue = w.issues[i % w.issues.length]; return ['PUT', '/api/diagrams', { token: member(w, i), json: { issue_id: issue, data: diagram } }, { issue, token: member(w, i) }]; }, ok: (r, meta) => Q.diagrams.push(meta) },
  { name: 'PATCH /api/notifications/:id/read', setup: () => loadNotifications(), next: () => { const n = take(Q.notifications); return n && ['PATCH', `/api/notifications/${n.id}/read`, { token: n.token }]; } },
  { name: 'POST /api/notifications/read-all', parallel: true, next: (i) => { const w = WS[i % W]; return ['POST', '/api/notifications/read-all', { token: member(w, i) }]; } },

  { name: 'POST /api/workspaces', next: (i) => { const u = U[i % 4000]; return ['POST', '/api/workspaces', { token: u.token, json: { name: `New WS ${i}` } }, { token: u.token }]; }, ok: (r, meta) => Q.ws.push({ id: r.body.id, token: meta.token }) },
  { name: 'POST /api/workspaces/:id/boards', next: (i) => { const w = WS[i % W]; return ['POST', `/api/workspaces/${w.id}/boards`, { token: owner(w), json: { name: `Board ${i}` } }, { token: owner(w) }]; }, ok: (r, meta) => Q.boards.push({ id: r.body.id, token: meta.token }) },
  { name: 'POST /api/workspaces/:id/invites', next: (i) => { const w = WS[i % W]; return ['POST', `/api/workspaces/${w.id}/invites`, { token: owner(w), json: { max_uses: 5, board_grants: [{ board_id: w.board, board_role: 'VIEWER' }] } }, { w, token: owner(w) }]; }, ok: (r, meta) => Q.invites.push({ ws: meta.w.id, id: (r.body.invite || r.body).id, token: meta.token }) },
  {
    name: 'POST /api/workspaces/:id/invites/:token/accept',
    next: (i) => {
      const w = WS[i % W];
      const k = Math.floor(i / W);
      if (k >= 90) return null; // invite max_uses is 100, 3 seeded members already used it
      const u = U[seed.spare[(i + k) % seed.spare.length]];
      return ['POST', `/api/workspaces/${w.id}/invites/${w.invite}/accept`, { token: u.token }, { w, u }];
    },
    ok: (r, meta) => Q.accepted.push({ w: meta.w, user: meta.u.id }),
  },
  { name: 'PATCH /api/workspaces/:id/members/:memberId/role', next: (i) => { if (!Q.accepted.length) return null; const a = Q.accepted[i % Q.accepted.length]; const role = Math.floor(i / Q.accepted.length) % 2 ? 'MEMBER' : 'ADMIN'; return ['PATCH', `/api/workspaces/${a.w.id}/members/${a.user}/role`, { token: owner(a.w), json: { role } }]; } },
  { name: 'DELETE /api/workspaces/:id/members/:memberId', next: () => { const a = take(Q.accepted); return a && ['DELETE', `/api/workspaces/${a.w.id}/members/${a.user}`, { token: owner(a.w) }]; } },
  { name: 'DELETE /api/workspaces/:id/invites/:inviteId', next: () => { const v = take(Q.invites); return v && ['DELETE', `/api/workspaces/${v.ws}/invites/${v.id}`, { token: v.token }]; } },
  { name: 'POST /api/workspaces/:id/tags', next: (i) => { const w = WS[i % W]; return ['POST', `/api/workspaces/${w.id}/tags`, { token: owner(w), json: { name: `t${RUN}${i}`, color: '#AA3300' } }, { w }]; }, ok: (r, meta) => Q.tags.push({ w: meta.w, id: r.body.id }) },
  { name: 'DELETE /api/workspaces/:id/tags/:tagId', next: () => { const t = take(Q.tags); return t && ['DELETE', `/api/workspaces/${t.w.id}/tags/${t.id}`, { token: owner(t.w) }]; } },
  { name: 'POST /api/workspaces/:id/priorities', next: (i) => { const w = WS[i % W]; return ['POST', `/api/workspaces/${w.id}/priorities`, { token: owner(w), json: { name: `p${RUN}${i}`, color: '#00AA33', icon: '*', position: 9 } }, { w }]; }, ok: (r, meta) => Q.priorities.push({ w: meta.w, id: r.body.id }) },
  { name: 'DELETE /api/workspaces/:id/priorities/:priorityId', next: () => { const t = take(Q.priorities); return t && ['DELETE', `/api/workspaces/${t.w.id}/priorities/${t.id}`, { token: owner(t.w) }]; } },
  { name: 'POST /api/boards/:boardId/issues', next: (i) => { const w = WS[i % W]; return ['POST', `/api/boards/${w.board}/issues`, { token: member(w, i), json: { content: `Load issue ${i}`, column_id: w.columns[i % w.columns.length], position: 1000 + i, story_points: 2 } }, { w }]; }, ok: (r, meta) => Q.issues.push({ w: meta.w, id: r.body.id }) },
  { name: 'DELETE /api/boards/:boardId/issues/:issueId', next: () => { const t = take(Q.issues); return t && ['DELETE', `/api/boards/${t.w.board}/issues/${t.id}`, { token: owner(t.w) }]; } },
  {
    name: 'POST /api/boards/:boardId/sprints',
    next: (i) => {
      const b = Q.boards.length ? Q.boards[i % Q.boards.length] : null;
      const target = b || { id: WS[i % W].board, token: owner(WS[i % W]) };
      return ['POST', `/api/boards/${target.id}/sprints`, { token: target.token, json: { name: `S ${i}`, start_date: today, end_date: later, tracking_mode: 'COUNT' } }, target];
    },
    ok: (r, target) => {
      const item = { board: target.id, token: target.token, id: r.body.id };
      if (!Q.sprintBoards.has(target.id) && Q.boards.some((b) => b.id === target.id)) { Q.sprintBoards.add(target.id); Q.sprintActivate.push(item); } else Q.sprintDelete.push(item);
    },
  },
  { name: 'POST /api/boards/:boardId/sprints/:sprintId/activate', next: () => { const s = take(Q.sprintActivate); return s && ['POST', `/api/boards/${s.board}/sprints/${s.id}/activate`, { token: s.token }, s]; }, ok: (r, s) => Q.activated.push(s) },
  { name: 'POST /api/boards/:boardId/sprints/:sprintId/complete', next: () => { const s = take(Q.activated); return s && ['POST', `/api/boards/${s.board}/sprints/${s.id}/complete`, { token: s.token, json: {} }]; } },
  { name: 'DELETE /api/boards/:boardId/sprints/:sprintId', next: () => { const s = take(Q.sprintDelete); return s && ['DELETE', `/api/boards/${s.board}/sprints/${s.id}`, { token: s.token }]; } },
  { name: 'POST /api/boards/:boardId/sprints/:sprintId/issues', next: (i) => { const w = WS[i % W]; const k = 10 + Math.floor(i / W); if (k >= w.issues.length) return null; return ['POST', `/api/boards/${w.board}/sprints/${w.sprint}/issues`, { token: owner(w), json: { issue_id: w.issues[k], position: k } }]; } },
  { name: 'DELETE /api/diagrams/:issueId', next: () => { let d = take(Q.diagrams); while (d && Q.diagramSeen?.has(d.issue)) d = take(Q.diagrams); if (!d) return null; (Q.diagramSeen ||= new Set()).add(d.issue); return ['DELETE', `/api/diagrams/${d.issue}`, { token: d.token }]; } },
  { name: 'POST /api/files/attachments', next: (i) => { const w = WS[i % W]; return ['POST', '/api/files/attachments', { token: member(w, i), ...multipart({ workspace_id: w.id }, { name: 'a.png', type: 'image/png', data: PNG }) }]; }, ok: (r) => { if (Q.attachments.length < 20000) Q.attachments.push(r.body.url); } },
  { name: 'GET /files/content (signed)', next: (i) => { if (!Q.attachments.length) return null; const u = new URL(Q.attachments[i % Q.attachments.length]); return ['GET', u.pathname + u.search]; } },
  { name: 'POST /api/files/avatar', next: (i) => ['POST', '/api/files/avatar', { token: U[i % U.length].token, ...multipart({}, { name: 'a.png', type: 'image/png', data: PNG }) }] },
  { name: 'DELETE /api/workspaces/:id', next: () => { const w = take(Q.ws); return w && ['DELETE', `/api/workspaces/${w.id}`, { token: w.token }]; } },

  // bcrypt cost 12 by design: these measure the hashing budget, not HTTP.
  { name: 'POST /api/auth/login', next: (i) => ['POST', '/api/auth/login', { json: { username: U[i % U.length].username, password: PASSWORD } }] },
  { name: 'POST /api/auth/register', next: (i) => ['POST', '/api/auth/register', { json: { username: `r${RUN}${i}`.slice(0, 30), password: PASSWORD } }] },
];

function loadNotifications() {
  const byId = new Map(U.map((u) => [u.id, u.token]));
  const rows = psql('SELECT id, user_id FROM notifications WHERE read = false ORDER BY created_at LIMIT 50000;').trim().split('\n').filter(Boolean);
  for (const r of rows) { const [id, uid] = r.split('\t'); if (byId.has(uid)) Q.notifications.push({ id, token: byId.get(uid) }); }
}

function cgroupCpuUsec(container) {
  try {
    const out = execFileSync('docker', ['exec', container, 'cat', '/sys/fs/cgroup/cpu.stat'], { encoding: 'utf8', env: { ...process.env, MSYS_NO_PATHCONV: '1' } });
    return Number(/usage_usec (\d+)/.exec(out)[1]);
  } catch { return null; }
}

/** One route, `clients` loops, `offset/stride` so parallel workers do not reuse the same i. */
async function drive(route, clients, durMs, offset = 0, stride = 1) {
  const ag = agent(clients + 4);
  const lat = [];
  const statuses = {};
  let counter = 0, warm = 0, exhausted = false;
  const start = performance.now();
  const measureFrom = start + SKIP;
  const end = start + durMs;
  async function loop() {
    while (!exhausted) {
      const now = performance.now();
      if (now >= end) return;
      const i = offset + stride * counter++;
      const req = route.next(i);
      if (!req) { exhausted = true; return; }
      const [method, p, opts = {}, meta] = req;
      // Anonymous calls share one rate-limit bucket unless X-Forwarded-For differs; emulate distinct clients behind a proxy.
      const headers = opts.token ? opts.headers : { ...opts.headers, 'x-forwarded-for': `10.${(i >> 16) & 255}.${(i >> 8) & 255}.${i & 255}` };
      const res = await request(method, p, { ...opts, headers, ag });
      const doneAt = performance.now();
      const okStatus = res.status >= 200 && res.status < 300;
      if (okStatus && route.ok) route.ok(res, meta);
      if (doneAt < measureFrom) { warm++; continue; }
      if (doneAt > end) return;
      const key = okStatus ? '2xx' : `${res.status}${res.body && res.body.code ? ' ' + res.body.code : ''}`;
      statuses[key] = (statuses[key] || 0) + 1;
      if (okStatus) lat.push(res.ms);
    }
  }
  await Promise.all(Array.from({ length: clients }, loop));
  const elapsed = Math.min(performance.now(), end) - Math.min(measureFrom, performance.now());
  ag.destroy();
  return { lat, statuses, measuredMs: Math.max(elapsed, 1), exhausted, warm };
}

async function child() {
  const route = ROUTES.find((r) => r.name === args.child);
  const res = await drive(route, Number(args.clients), DUR, Number(args.offset), Number(args.stride));
  process.send(res, () => process.exit(0));
}

function runParallel(route) {
  const per = Math.max(1, Math.round(C / PAR));
  return Promise.all(Array.from({ length: PAR }, (_, k) => new Promise((resolve, reject) => {
    const cp = fork(__filename, [`--child=${route.name}`, `--clients=${per}`, `--offset=${k}`, `--stride=${PAR}`, `--dur=${DUR / 1000}`], { stdio: ['ignore', 'inherit', 'inherit', 'ipc'] });
    cp.on('message', resolve);
    cp.on('exit', (code) => { if (code) reject(new Error(`child ${route.name} exit ${code}`)); });
  }))).then((parts) => ({
    lat: parts.flatMap((p) => p.lat),
    statuses: parts.reduce((acc, p) => { for (const [k, v] of Object.entries(p.statuses)) acc[k] = (acc[k] || 0) + v; return acc; }, {}),
    measuredMs: Math.max(...parts.map((p) => p.measuredMs)),
    exhausted: parts.some((p) => p.exhausted),
  }));
}

async function warmup(pid) {
  // JIT the shared stack (filters, Jackson, JDBC) before the first measured route.
  const reads = ROUTES.filter((r) => r.parallel && r.name.startsWith('GET /api'));
  const t = Date.now();
  let i = 0;
  const ag = agent(16);
  await Promise.all(Array.from({ length: 16 }, async () => {
    while (Date.now() - t < 15000) {
      const r = reads[i % reads.length];
      const [m, p, o = {}] = r.next(i++);
      await request(m, p, { ...o, ag });
    }
  }));
  ag.destroy();
  console.log(`warmup: ${i} requests in 15 s (api pid ${pid})`);
}

async function main() {
  const stopRl = startRateLimitReset();
  const pid = javaPid();
  await warmup(pid);
  const results = [];
  for (const route of ROUTES) {
    if (ONLY && !ONLY.has(route.name)) continue;
    if (route.setup) route.setup();
    const clients = route.name.startsWith('POST /api/auth') ? Math.min(C, 24) : C;
    const before = { api: processSample(pid), pg: cgroupCpuUsec('levity-load-postgres-1'), redis: cgroupCpuUsec('levity-load-redis-1'), t: Date.now() };
    const r = route.parallel && PAR > 1 ? await runParallel(route) : await drive(route, clients, DUR);
    const after = { api: processSample(pid), pg: cgroupCpuUsec('levity-load-postgres-1'), redis: cgroupCpuUsec('levity-load-redis-1'), t: Date.now() };
    const wall = (after.t - before.t) / 1000;
    const ok = r.statuses['2xx'] || 0;
    const total = Object.values(r.statuses).reduce((a, b) => a + b, 0);
    const row = {
      route: route.name,
      clients,
      okRps: Math.round(ok / (r.measuredMs / 1000)),
      totalRps: Math.round(total / (r.measuredMs / 1000)),
      errorPct: total ? Math.round(((total - ok) / total) * 10000) / 100 : 0,
      latencyMs: summarize(r.lat),
      statuses: r.statuses,
      exhausted: r.exhausted,
      cores: {
        api: before.api && after.api ? Math.round(((after.api.cpu - before.api.cpu) / wall) * 100) / 100 : null,
        postgres: before.pg != null && after.pg != null ? Math.round(((after.pg - before.pg) / 1e6 / wall) * 100) / 100 : null,
        redis: before.redis != null && after.redis != null ? Math.round(((after.redis - before.redis) / 1e6 / wall) * 100) / 100 : null,
      },
      apiRssMiB: after.api ? Math.round(after.api.rss / 1048576) : null,
    };
    results.push(row);
    const errs = Object.entries(r.statuses).filter(([k]) => k !== '2xx').map(([k, v]) => `${k}:${v}`).join(' ');
    console.log(`${route.name.padEnd(55)} ok/s ${String(row.okRps).padStart(6)}  p50 ${row.latencyMs.p50}  p95 ${row.latencyMs.p95}  p99 ${row.latencyMs.p99}  api ${row.cores.api} pg ${row.cores.postgres}c${r.exhausted ? '  (exhausted)' : ''}${errs ? '  ' + errs : ''}`);
  }
  stopRl();
  const out = {
    label: args.label || 'run', at: new Date().toISOString(), clients: C, durationS: DUR / 1000, skipFirstMs: SKIP, workers: PAR,
    seed: { users: U.length, workspaces: W, issuesPerBoard: WS[0].issues.length },
    env: { cpu: require('node:os').cpus()[0].model, threads: require('node:os').cpus().length, node: process.version },
    results,
  };
  if (args.out) { fs.mkdirSync(path.dirname(path.resolve(args.out)), { recursive: true }); fs.writeFileSync(path.resolve(args.out), JSON.stringify(out, null, 2)); }
}

if (args.child) child(); else main().catch((e) => { console.error(e); process.exit(1); });
