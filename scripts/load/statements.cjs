'use strict';
// Statements and round trips per request, one request at a time (no queueing), per route.
// Resets pg_stat_statements, sends N serial requests, divides. Serial latency is close to the sum of round trips.
// node scripts/load/statements.cjs --n=500 --label=x --out=docs/load/statements-x.json
const fs = require('node:fs');
const path = require('node:path');
const { request, agent, psql, mintToken, startRateLimitReset, summarize } = require('./lib.cjs');

const args = Object.fromEntries(process.argv.slice(2).map((a) => a.replace(/^--/, '').split('=')));
const N = Number(args.n || 500);
const seed = JSON.parse(fs.readFileSync(path.resolve(__dirname, '../../.load/seed.json'), 'utf8'));
for (const u of seed.users) u.token = mintToken(u.id, u.username);
const w = seed.workspaces[7];
const t = seed.users[w.members[0]].token;

const ROUTES = [
  ['GET /api/boards/:id (REPEATABLE READ RO)', () => ['GET', `/api/boards/${w.board}`]],
  ['GET /api/users/me', () => ['GET', '/api/users/me']],
  ['GET /api/workspaces/:id/tags', () => ['GET', `/api/workspaces/${w.id}/tags`]],
  ['PATCH /api/boards/:id/issues/positions', (i) => ['PATCH', `/api/boards/${w.board}/issues/positions`, [{ id: w.issues[i % w.issues.length], position: i % 50 }]]],
];

function stats() {
  const [calls, xact] = psql(`SELECT (SELECT coalesce(sum(calls),0) FROM pg_stat_statements WHERE dbid = (SELECT oid FROM pg_database WHERE datname = current_database())),
                                     (SELECT xact_commit + xact_rollback FROM pg_stat_database WHERE datname = current_database());`).trim().split('\t').map(Number);
  return { calls, xact };
}

async function main() {
  const stop = startRateLimitReset(250);
  const ag = agent(1);
  psql('CREATE EXTENSION IF NOT EXISTS pg_stat_statements;');
  const out = [];
  for (const [name, make] of ROUTES) {
    for (let i = 0; i < 200; i++) { const [m, p, json] = make(i); await request(m, p, { token: t, json, ag }); } // warm JIT
    psql('SELECT pg_stat_statements_reset();');
    const before = stats();
    const lat = [];
    let failed = 0;
    for (let i = 0; i < N; i++) {
      const [m, p, json] = make(i);
      const r = await request(m, p, { token: t, json, ag });
      if (r.status >= 300) failed++;
      lat.push(r.ms);
    }
    const after = stats();
    // The two stats() queries and the reset are themselves counted; subtract them.
    const row = {
      route: name,
      statementsPerRequest: Math.round(((after.calls - before.calls - 1) / N) * 100) / 100,
      transactionsPerRequest: Math.round(((after.xact - before.xact - 2) / N) * 100) / 100,
      serialLatencyMs: summarize(lat),
      failed,
    };
    const top = psql(`SELECT calls, left(regexp_replace(query, '\\s+', ' ', 'g'), 90) FROM pg_stat_statements
                      WHERE dbid = (SELECT oid FROM pg_database WHERE datname = current_database()) AND calls >= ${N}
                      ORDER BY calls DESC, query LIMIT 12;`).trim().split('\n').map((l) => l.replace('\t', '  '));
    row.statements = top;
    out.push(row);
    console.log(`${name.padEnd(45)} ${row.statementsPerRequest} stmt/req  p50 ${row.serialLatencyMs.p50} ms  p95 ${row.serialLatencyMs.p95} ms${failed ? '  failed ' + failed : ''}`);
    if (args.verbose) for (const s of top) console.log('      ' + s);
  }
  stop();
  ag.destroy();
  if (args.out) fs.writeFileSync(path.resolve(args.out), JSON.stringify({ label: args.label, at: new Date().toISOString(), n: N, routes: out }, null, 2));
}

main().catch((e) => { console.error(e); process.exit(1); });
