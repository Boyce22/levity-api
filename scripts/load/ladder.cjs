'use strict';
// Open-model ladder, same method as kizuna's load-users: arrivals at a fixed rate regardless of responses,
// latency counted from the scheduled time (client queueing included), SLO p95 <= 300 ms, failures <= 1%,
// no drops, >= 95% of the offered rate served.
// node scripts/load/ladder.cjs --stages=500:30,1000:30,2000:30 --warmup=15 --workers=4 --label=x --out=docs/load/ladder-x.json
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const { fork, execFileSync } = require('node:child_process');
const { request, agent, startRateLimitReset, summarize, processSample, javaPid, mintToken } = require('./lib.cjs');

const args = Object.fromEntries(process.argv.slice(2).map((a) => a.replace(/^--/, '').split('=')));
const WORKERS = Number(args.workers || 4);
const CONNS = Number(args.connections || 128); // per worker
const MAX_INFLIGHT = Number(args['max-inflight'] || 512); // per worker; beyond this an arrival is dropped
const SLO = Number(args.slo || 300);
const TIMEOUT = Number(args['timeout-ms'] || 15000);

// Read-heavy kanban mix (percent). Writes are 18%.
const MIX = [
  ['board snapshot', 25], ['notifications', 10], ['me', 8], ['workspaces', 8], ['home boards', 6], ['members', 5],
  ['sprints', 5], ['tags', 4], ['priorities', 4], ['issue history', 4], ['diagram', 3], ['search users', 2],
  ['move issue', 6], ['create issue', 4], ['patch me', 2], ['save diagram', 2], ['read-all', 2],
];

function build(seed) {
  const U = seed.users, WS = seed.workspaces, W = WS.length;
  const hot = Math.max(1, Math.floor(W * 0.2));
  const pickWs = (r) => (r < 0.8 ? WS[Math.floor(Math.random() * hot)] : WS[hot + Math.floor(Math.random() * (W - hot))]);
  const diagram = { elements: [{ type: 'rect', x: 1, y: 2, width: 30, height: 20 }] };
  let n = 0;
  const gen = {
    'board snapshot': (w, t) => ['GET', `/api/boards/${w.board}`, { token: t }],
    notifications: (w, t) => ['GET', '/api/notifications', { token: t }],
    me: (w, t) => ['GET', '/api/users/me', { token: t }],
    workspaces: (w, t) => ['GET', '/api/workspaces', { token: t }],
    'home boards': (w, t) => ['GET', `/api/workspaces/${w.id}/boards`, { token: t }],
    members: (w, t) => ['GET', `/api/workspaces/${w.id}/members`, { token: t }],
    sprints: (w, t) => ['GET', `/api/boards/${w.board}/sprints`, { token: t }],
    tags: (w, t) => ['GET', `/api/workspaces/${w.id}/tags`, { token: t }],
    priorities: (w, t) => ['GET', `/api/workspaces/${w.id}/priorities`, { token: t }],
    'issue history': (w, t) => ['GET', `/api/boards/${w.board}/issues/${w.issues[n % w.issues.length]}/history`, { token: t }],
    diagram: (w, t) => ['GET', `/api/diagrams/${w.issues[n % 3]}`, { token: t }],
    'search users': (w, t) => ['GET', `/api/users?workspace_id=${w.id}&search=lt`, { token: t }],
    'move issue': (w, t) => ['PATCH', `/api/boards/${w.board}/issues/positions`, { token: t, json: [{ id: w.issues[n % w.issues.length], position: n % 97, column_id: w.columns[n % w.columns.length] }] }],
    'create issue': (w, t) => ['POST', `/api/boards/${w.board}/issues`, { token: t, json: { content: `ladder ${n}`, column_id: w.columns[0], position: 5000 + (n % 1000), story_points: 1 } }],
    'patch me': (w, t) => ['PATCH', '/api/users/me', { token: t, json: { bio: `ladder ${n}` } }],
    'save diagram': (w, t) => ['PUT', '/api/diagrams', { token: t, json: { issue_id: w.issues[n % w.issues.length], data: diagram } }],
    'read-all': (w, t) => ['POST', '/api/notifications/read-all', { token: t }],
  };
  const cumulative = [];
  let acc = 0;
  for (const [name, weight] of MIX) { acc += weight; cumulative.push([acc, name]); }
  return () => {
    n++;
    const r = Math.random() * acc;
    const name = cumulative.find(([c]) => r < c)[1];
    const w = pickWs(Math.random());
    const userIdx = w.members[n % w.members.length];
    const token = n % 4 === 0 ? U[w.owner].token : U[userIdx].token;
    return [name, ...gen[name](w, token)];
  };
}

// ---------- worker ----------
async function worker() {
  const seed = JSON.parse(fs.readFileSync(path.resolve(__dirname, '../../.load/seed.json'), 'utf8'));
  for (const u of seed.users) u.token = mintToken(u.id, u.username); // seed tokens expire in 24 h
  const next = build(seed);
  const ag = agent(CONNS);
  let inflight = 0;
  process.on('message', async (msg) => {
    if (msg.cmd !== 'stage') return;
    const { rate, seconds, record } = msg;
    const stats = { ok: [], all: [], byRoute: {}, statuses: {}, offered: 0, sent: 0, dropped: 0, done: 0 };
    const start = performance.now();
    const end = start + seconds * 1000;
    const pending = new Set();
    await new Promise((resolve) => {
      const tick = () => {
        const now = performance.now();
        const due = Math.min(Math.floor(((Math.min(now, end) - start) / 1000) * rate), Math.floor(seconds * rate));
        while (stats.offered < due) {
          const scheduled = start + (stats.offered / rate) * 1000;
          stats.offered++;
          if (inflight >= MAX_INFLIGHT) { stats.dropped++; continue; }
          const [name, method, p, opts] = next();
          inflight++;
          stats.sent++;
          const pr = request(method, p, { ...opts, ag, timeoutMs: TIMEOUT }).then((res) => {
            inflight--;
            const lat = performance.now() - scheduled;
            stats.done++;
            if (!record) return;
            const ok = res.status >= 200 && res.status < 300;
            const key = ok ? '2xx' : `${res.status}${res.body && res.body.code ? ' ' + res.body.code : ''}`;
            stats.statuses[key] = (stats.statuses[key] || 0) + 1;
            stats.all.push(lat);
            if (ok) stats.ok.push(lat);
            const br = (stats.byRoute[name] ||= { ok: 0, fail: 0, lat: [] });
            if (ok) { br.ok++; br.lat.push(lat); } else br.fail++;
          });
          pending.add(pr);
          pr.then(() => pending.delete(pr));
        }
        if (now < end) setTimeout(tick, 2); else resolve();
      };
      tick();
    });
    await Promise.all(pending); // let in-flight finish; their latency still counts
    stats.elapsed = (performance.now() - start) / 1000;
    process.send({ cmd: 'stage-done', stats });
  });
  process.send({ cmd: 'ready' });
}

// ---------- coordinator ----------
function cgroupCpuUsec(container) {
  try {
    const out = execFileSync('docker', ['exec', container, 'cat', '/sys/fs/cgroup/cpu.stat'], { encoding: 'utf8', env: { ...process.env, MSYS_NO_PATHCONV: '1' } });
    return Number(/usage_usec (\d+)/.exec(out)[1]);
  } catch { return null; }
}

async function main() {
  const stages = (args.stages || '500:30,1000:30,2000:30,3333:30,5000:30').split(',').map((s) => { const [r, d] = s.split(':').map(Number); return { rate: r, seconds: d }; });
  const warmup = Number(args.warmup ?? 15);
  const stopRl = startRateLimitReset(250);
  const pid = javaPid();
  const kids = await Promise.all(Array.from({ length: WORKERS }, () => new Promise((resolve) => {
    const cp = fork(__filename, ['--role=worker', ...process.argv.slice(2)], { stdio: ['ignore', 'inherit', 'inherit', 'ipc'] });
    cp.once('message', () => resolve(cp));
  })));
  const runStage = (rate, seconds, record) => Promise.all(kids.map((cp) => new Promise((resolve) => {
    const onMsg = (m) => { if (m.cmd === 'stage-done') { cp.off('message', onMsg); resolve(m.stats); } };
    cp.on('message', onMsg);
    cp.send({ cmd: 'stage', rate: rate / WORKERS, seconds, record });
  })));

  if (warmup > 0) {
    console.log(`warmup ${warmup}s at ${stages[0].rate}/s`);
    await runStage(stages[0].rate, warmup, false);
  }
  const results = [];
  for (const st of stages) {
    const b = { api: processSample(pid), pg: cgroupCpuUsec('levity-load-postgres-1'), redis: cgroupCpuUsec('levity-load-redis-1'), t: Date.now() };
    const parts = await runStage(st.rate, st.seconds, true);
    const a = { api: processSample(pid), pg: cgroupCpuUsec('levity-load-postgres-1'), redis: cgroupCpuUsec('levity-load-redis-1'), t: Date.now() };
    const wall = (a.t - b.t) / 1000;
    const all = parts.flatMap((p) => p.all), ok = parts.flatMap((p) => p.ok);
    const statuses = {};
    const byRoute = {};
    for (const p of parts) {
      for (const [k, v] of Object.entries(p.statuses)) statuses[k] = (statuses[k] || 0) + v;
      for (const [k, v] of Object.entries(p.byRoute)) { const t = (byRoute[k] ||= { ok: 0, fail: 0, lat: [] }); t.ok += v.ok; t.fail += v.fail; t.lat.push(...v.lat); }
    }
    const offered = parts.reduce((s, p) => s + p.offered, 0);
    const dropped = parts.reduce((s, p) => s + p.dropped, 0);
    const okCount = statuses['2xx'] || 0;
    const answered = Object.values(statuses).reduce((x, y) => x + y, 0);
    const failures = answered - okCount;
    const lat = summarize(all);
    const okRps = okCount / st.seconds;
    const row = {
      offeredRps: st.rate,
      okRps: Math.round(okRps),
      p50: lat.p50, p95: lat.p95, p99: lat.p99, max: lat.max,
      failurePct: answered ? Math.round((failures / answered) * 10000) / 100 : 0,
      dropped, offered,
      statuses,
      cores: {
        api: b.api && a.api ? Math.round(((a.api.cpu - b.api.cpu) / wall) * 100) / 100 : null,
        postgres: b.pg != null && a.pg != null ? Math.round(((a.pg - b.pg) / 1e6 / wall) * 100) / 100 : null,
        redis: b.redis != null && a.redis != null ? Math.round(((a.redis - b.redis) / 1e6 / wall) * 100) / 100 : null,
      },
      apiRssMiB: a.api ? Math.round(a.api.rss / 1048576) : null,
      byRoute: Object.fromEntries(Object.entries(byRoute).map(([k, v]) => [k, { ok: v.ok, fail: v.fail, ...summarize(v.lat) }])),
    };
    row.withinSlo = row.p95 != null && row.p95 <= SLO && row.failurePct <= 1 && dropped === 0 && okRps >= 0.95 * st.rate;
    results.push(row);
    const errs = Object.entries(statuses).filter(([k]) => k !== '2xx').map(([k, v]) => `${k}:${v}`).join(' ');
    console.log(`${String(st.rate).padStart(6)}/s -> ok ${String(row.okRps).padStart(6)}/s  p50 ${lat.p50}  p95 ${lat.p95}  p99 ${lat.p99} ms  fail ${row.failurePct}%  drop ${dropped}  api ${row.cores.api}c pg ${row.cores.postgres}c redis ${row.cores.redis}c  ${row.withinSlo ? 'PASS' : 'FAIL'}${errs ? '  ' + errs : ''}`);
  }
  for (const cp of kids) cp.kill();
  stopRl();
  const out = {
    label: args.label || 'ladder', at: new Date().toISOString(), method: 'open model, latency from scheduled time',
    slo: { p95Ms: SLO, maxFailurePct: 1, drops: 0, minServed: 0.95 }, workers: WORKERS, connectionsPerWorker: CONNS, maxInflightPerWorker: MAX_INFLIGHT,
    mix: Object.fromEntries(MIX), hotShare: '20% of workspaces get 80% of traffic', warmupS: warmup,
    env: { cpu: os.cpus()[0].model, threads: os.cpus().length, node: process.version, apiEnv: args.apienv || null },
    stages: results,
  };
  if (args.out) { fs.mkdirSync(path.dirname(path.resolve(args.out)), { recursive: true }); fs.writeFileSync(path.resolve(args.out), JSON.stringify(out, null, 2)); }
}

if (args.role === 'worker') worker(); else main().catch((e) => { console.error(e); process.exit(1); });
