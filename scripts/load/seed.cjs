'use strict';
// Seeds a disposable database for the load runs and writes .load/seed.json.
// Users go in by SQL (copying one real bcrypt hash) so 4k registrations do not cost 4k bcrypt rounds.
// Everything else is created through the API, so the rows look exactly like product rows.
// node scripts/load/seed.cjs --workspaces=1000 --members=3 --spare=3000 --issues=30
const fs = require('node:fs');
const path = require('node:path');
const { request, mintToken, psql, startRateLimitReset, pool, PASSWORD } = require('./lib.cjs');

const args = Object.fromEntries(process.argv.slice(2).map((a) => a.replace(/^--/, '').split('=')));
const W = Number(args.workspaces || 1000);
const M = Number(args.members || 3);
const SPARE = Number(args.spare || 3000);
const ISSUES = Number(args.issues || 30);
const C = Number(args.concurrency || 32);
const OUT = path.resolve(__dirname, '../../.load/seed.json');

function must(res, what, expected = [200, 201, 204]) {
  if (!expected.includes(res.status)) {
    throw new Error(`${what} -> ${res.status} ${JSON.stringify(res.body).slice(0, 300)}`);
  }
  return res.body;
}

async function main() {
  const stop = startRateLimitReset();
  const t0 = Date.now();
  const exists = psql("SELECT count(*) FROM users WHERE username LIKE 'lt\\_%';").trim();
  if (exists !== '0') throw new Error('database already seeded; recreate the disposable compose first');

  // One real registration gives a bcrypt hash of PASSWORD made by the API itself.
  must(await request('POST', '/api/auth/register', { json: { username: 'lt_template', password: PASSWORD } }), 'register template');
  const total = W * (1 + M) + SPARE;
  psql(`INSERT INTO users (id, username, password, first_name, last_name)
        SELECT gen_random_uuid(), 'lt_' || lpad(g::text, 6, '0'), (SELECT password FROM users WHERE username = 'lt_template'),
               'Load', 'User ' || g
        FROM generate_series(1, ${total}) g;`);
  const rows = psql("SELECT id, username FROM users WHERE username LIKE 'lt\\_0%' ORDER BY username;").trim().split('\n');
  const users = rows.map((r) => { const [id, username] = r.split('\t'); return { id, username, token: mintToken(id, username) }; });
  console.log(`users: ${users.length} (${Date.now() - t0} ms)`);
  const owners = users.slice(0, W);
  const memberUsers = users.slice(W, W * (1 + M));
  const spare = users.slice(W * (1 + M));

  const today = new Date().toISOString().slice(0, 10);
  const later = new Date(Date.now() + 14 * 864e5).toISOString().slice(0, 10);

  const workspaces = await pool(owners, C, async (owner, w) => {
    const T = owner.token;
    const ws = must(await request('POST', '/api/workspaces', { token: T, json: { name: `Load WS ${w}` } }), 'create ws');
    const boards = must(await request('GET', `/api/workspaces/${ws.id}/boards`, { token: T }), 'boards');
    const board = boards[0].id;
    const snap = must(await request('GET', `/api/boards/${board}`, { token: T }), 'snapshot');
    const columns = snap.columns.map((c) => c.id);
    const priorities = must(await request('GET', `/api/workspaces/${ws.id}/priorities`, { token: T }), 'priorities').map((p) => p.id);
    const inv = must(await request('POST', `/api/workspaces/${ws.id}/invites`, {
      token: T, json: { max_uses: 100, workspace_role: 'MEMBER', board_grants: [{ board_id: board, board_role: 'EDITOR' }] },
    }), 'invite');
    const invite = (inv.invite || inv).token;
    const members = memberUsers.slice(w * M, (w + 1) * M);
    for (const m of members) must(await request('POST', `/api/workspaces/${ws.id}/invites/${invite}/accept`, { token: m.token }), 'accept');
    const tags = [];
    for (let k = 0; k < 3; k++) {
      tags.push(must(await request('POST', `/api/workspaces/${ws.id}/tags`, { token: T, json: { name: `tag${k}`, color: '#3366CC' } }), 'tag').id);
    }
    const issues = [];
    for (let k = 0; k < ISSUES; k++) {
      const author = k % 2 ? members[k % M] : owner;
      const body = {
        content: `Issue ${k} of ws ${w}`, column_id: columns[k % columns.length], position: k,
        description: 'Seeded issue with a short description so the snapshot carries real text.',
        tag_id: tags[k % tags.length], story_points: (k % 5) + 1,
      };
      if (k % 3 === 0) body.assignee_id = members[k % M].id;
      issues.push(must(await request('POST', `/api/boards/${board}/issues`, { token: author.token, json: body }), 'issue').id);
    }
    const sprint = must(await request('POST', `/api/boards/${board}/sprints`, {
      token: T, json: { name: 'Sprint 1', start_date: today, end_date: later, tracking_mode: 'POINTS' },
    }), 'sprint').id;
    for (let k = 0; k < 10; k++) {
      must(await request('POST', `/api/boards/${board}/sprints/${sprint}/issues`, { token: T, json: { issue_id: issues[k], position: k } }), 'sprint issue');
    }
    for (let k = 0; k < 3; k++) {
      must(await request('PUT', '/api/diagrams', {
        token: T, json: { issue_id: issues[k], data: { elements: [{ type: 'rect', x: 10, y: 10, width: 100, height: 50 }, { type: 'path', points: [{ x: 0, y: 0 }, { x: 20, y: 30 }, { x: 40, y: 10 }] }] } },
      }), 'diagram');
    }
    if (w % 100 === 0) console.log(`  workspace ${w}/${W} (${Date.now() - t0} ms)`);
    return { id: ws.id, owner: w, members: members.map((m) => users.indexOf(m)), board, columns, priorities, tags, issues, sprint, invite };
  });

  stop();
  fs.mkdirSync(path.dirname(OUT), { recursive: true });
  fs.writeFileSync(OUT, JSON.stringify({ createdAt: new Date().toISOString(), users, spare: spare.map((s) => users.indexOf(s)), workspaces }));
  const counts = psql(`SELECT (SELECT count(*) FROM users), (SELECT count(*) FROM workspaces), (SELECT count(*) FROM boards),
    (SELECT count(*) FROM issues), (SELECT count(*) FROM notifications), (SELECT count(*) FROM issue_events);`).trim();
  console.log(`seed done in ${((Date.now() - t0) / 1000).toFixed(1)} s. users, workspaces, boards, issues, notifications, events = ${counts.replace(/\t/g, ', ')}`);
}

main().catch((e) => { console.error(e); process.exit(1); });
