'use strict';
// Walks every route once and checks the status. Run before any load: a 500 under load is not a capacity number.
// node scripts/load/smoke.cjs
const { request, PNG, multipart, startRateLimitReset } = require('./lib.cjs');

const results = [];
async function call(name, expected, method, path, opts) {
  const res = await request(method, path, opts);
  const ok = [].concat(expected).includes(res.status);
  results.push({ name, method, path: path.replace(/[0-9a-f-]{36}/g, ':id'), status: res.status, ok });
  if (!ok) console.log(`FAIL ${method} ${path} -> ${res.status} ${JSON.stringify(res.body).slice(0, 300)}`);
  return res.body;
}

async function main() {
  const stop = startRateLimitReset();
  const tag = Date.now().toString(36);
  await call('root', 200, 'GET', '/');
  await call('health', 200, 'GET', '/health');
  await call('ready', 200, 'GET', '/ready');
  const a = await call('register', 201, 'POST', '/api/auth/register', { json: { username: `sa_${tag}`, password: 'loadtest-pass' } });
  const b = await call('register', 201, 'POST', '/api/auth/register', { json: { username: `sb_${tag}`, password: 'loadtest-pass' } });
  const c = await call('register', 201, 'POST', '/api/auth/register', { json: { username: `sc_${tag}`, password: 'loadtest-pass' } });
  const login = await call('login', 200, 'POST', '/api/auth/login', { json: { username: `sa_${tag}`, password: 'loadtest-pass' } });
  const A = login.access_token, B = b.access_token, C = c.access_token;

  await call('me', 200, 'GET', '/api/users/me', { token: A });
  await call('patch me', 200, 'PATCH', '/api/users/me', { token: A, json: { first_name: 'Smoke', bio: 'hi' } });

  const ws = await call('create workspace', 201, 'POST', '/api/workspaces', { token: A, json: { name: 'Smoke WS' } });
  await call('list workspaces', 200, 'GET', '/api/workspaces', { token: A });
  await call('rename workspace', 200, 'PATCH', `/api/workspaces/${ws.id}`, { token: A, json: { name: 'Smoke WS 2' } });
  const boards = await call('home boards', 200, 'GET', `/api/workspaces/${ws.id}/boards`, { token: A });
  const board2 = await call('create board', 201, 'POST', `/api/workspaces/${ws.id}/boards`, { token: A, json: { name: 'Second' } });
  const boardId = boards[0].id;

  // The Quarkus port answers { invite: {...}, grants } instead of the flat shape in docs/API.md.
  const unwrap = (r) => (r && r.invite ? r.invite : r);
  const inv = unwrap(await call('create invite', 201, 'POST', `/api/workspaces/${ws.id}/invites`, {
    token: A, json: { max_uses: 5, workspace_role: 'MEMBER', board_grants: [{ board_id: boardId, board_role: 'EDITOR' }] },
  }));
  await call('list invites', 200, 'GET', `/api/workspaces/${ws.id}/invites`, { token: A });
  await call('invite by token', 200, 'GET', `/api/workspaces/${ws.id}/invites/${inv.token}`, { token: B });
  await call('accept invite', 200, 'POST', `/api/workspaces/${ws.id}/invites/${inv.token}/accept`, { token: B, headers: { 'idempotency-key': `k-${tag}-b` } });
  await call('accept invite (replay)', 200, 'POST', `/api/workspaces/${ws.id}/invites/${inv.token}/accept`, { token: B, headers: { 'idempotency-key': `k-${tag}-b` } });
  await call('accept invite', 200, 'POST', `/api/workspaces/${ws.id}/invites/${inv.token}/accept`, { token: C });
  await call('members', 200, 'GET', `/api/workspaces/${ws.id}/members`, { token: B });
  await call('search users', 200, 'GET', `/api/users?workspace_id=${ws.id}&search=s`, { token: A });
  await call('change role', 200, 'PATCH', `/api/workspaces/${ws.id}/members/${b.user.id}/role`, { token: A, json: { role: 'ADMIN' } });
  await call('remove member', 204, 'DELETE', `/api/workspaces/${ws.id}/members/${c.user.id}`, { token: A });
  const inv2 = unwrap(await call('create invite', 201, 'POST', `/api/workspaces/${ws.id}/invites`, {
    token: A, json: { board_grants: [{ board_id: board2.id, board_role: 'VIEWER' }] },
  }));
  await call('revoke invite', 204, 'DELETE', `/api/workspaces/${ws.id}/invites/${inv2.id}`, { token: A });

  const t = await call('create tag', 201, 'POST', `/api/workspaces/${ws.id}/tags`, { token: A, json: { name: 'bug', color: '#FF0000' } });
  await call('tags', 200, 'GET', `/api/workspaces/${ws.id}/tags`, { token: B });
  const p = await call('create priority', 201, 'POST', `/api/workspaces/${ws.id}/priorities`, { token: A, json: { name: 'Urgent', color: '#00FF00', icon: '!', position: 5 } });
  await call('priorities', 200, 'GET', `/api/workspaces/${ws.id}/priorities`, { token: B });

  const snap = await call('board snapshot', 200, 'GET', `/api/boards/${boardId}`, { token: B });
  const col = snap.columns[0].id, col2 = snap.columns[1].id;
  const i1 = await call('create issue', 201, 'POST', `/api/boards/${boardId}/issues`, { token: B, json: { content: 'Issue 1', column_id: col, tag_id: t.id, assignee_id: login.user.id, story_points: 3 } });
  const i2 = await call('create issue', 201, 'POST', `/api/boards/${boardId}/issues`, { token: A, json: { content: 'Issue 2', column_id: col, position: 1, priority_id: p.id } });
  await call('move issues', 204, 'PATCH', `/api/boards/${boardId}/issues/positions`, { token: B, json: [{ id: i1.id, position: 2, column_id: col2 }] });
  await call('issue history', 200, 'GET', `/api/boards/${boardId}/issues/${i1.id}/history`, { token: B });

  const today = new Date().toISOString().slice(0, 10);
  const later = new Date(Date.now() + 14 * 864e5).toISOString().slice(0, 10);
  const s1 = await call('create sprint', 201, 'POST', `/api/boards/${boardId}/sprints`, { token: A, json: { name: 'S1', start_date: today, end_date: later, tracking_mode: 'POINTS' } });
  const s2 = await call('create sprint', 201, 'POST', `/api/boards/${boardId}/sprints`, { token: A, json: { name: 'S2', start_date: today, end_date: later, tracking_mode: 'COUNT' } });
  const s3 = await call('create sprint', 201, 'POST', `/api/boards/${boardId}/sprints`, { token: A, json: { name: 'S3', start_date: today, end_date: later, tracking_mode: 'COUNT' } });
  await call('add issue to sprint', 201, 'POST', `/api/boards/${boardId}/sprints/${s1.id}/issues`, { token: A, json: { issue_id: i1.id } });
  await call('list sprints', 200, 'GET', `/api/boards/${boardId}/sprints`, { token: B });
  await call('activate sprint', 200, 'POST', `/api/boards/${boardId}/sprints/${s1.id}/activate`, { token: A });
  await call('complete sprint', 200, 'POST', `/api/boards/${boardId}/sprints/${s1.id}/complete`, { token: A, json: { to_sprint_id: s2.id } });
  await call('delete sprint', 204, 'DELETE', `/api/boards/${boardId}/sprints/${s3.id}`, { token: A });

  await call('save diagram', 200, 'PUT', '/api/diagrams', { token: B, json: { issue_id: i1.id, data: { elements: [{ type: 'rect', x: 1, y: 2, width: 10, height: 10 }, { type: 'path', points: [{ x: 0, y: 0 }, { x: 5, y: 5 }] }] } } });
  await call('load diagram', 200, 'GET', `/api/diagrams/${i1.id}`, { token: B });
  await call('delete diagram', 204, 'DELETE', `/api/diagrams/${i1.id}`, { token: B });

  const notes = await call('list notifications', 200, 'GET', '/api/notifications', { token: A });
  const items = notes.items || notes.data || [];
  if (items.length) await call('mark read', 204, 'PATCH', `/api/notifications/${items[0].id}/read`, { token: A });
  else results.push({ name: 'mark read', method: 'PATCH', path: '/api/notifications/:id/read', status: 'no notification to mark', ok: false });
  await call('read all', 204, 'POST', '/api/notifications/read-all', { token: A });

  const up = multipart({ workspace_id: ws.id }, { name: 'a.png', type: 'image/png', data: PNG });
  const att = await call('upload attachment', 201, 'POST', '/api/files/attachments', { token: B, ...up });
  const av = multipart({}, { name: 'a.png', type: 'image/png', data: PNG });
  await call('upload avatar', 201, 'POST', '/api/files/avatar', { token: B, ...av });
  if (att && att.url) {
    const u = new URL(att.url);
    await call('signed content', 200, 'GET', u.pathname + u.search);
  }

  await call('delete issue', 204, 'DELETE', `/api/boards/${boardId}/issues/${i2.id}`, { token: A });
  await call('delete tag', 204, 'DELETE', `/api/workspaces/${ws.id}/tags/${t.id}`, { token: A });
  await call('delete priority', 204, 'DELETE', `/api/workspaces/${ws.id}/priorities/${p.id}`, { token: A });
  const ws2 = await call('create workspace', 201, 'POST', '/api/workspaces', { token: A, json: { name: 'Throwaway' } });
  await call('delete workspace', 204, 'DELETE', `/api/workspaces/${ws2.id}`, { token: A });

  // Authorization sanity: outsider C was removed and must not read the board.
  await call('removed member reads board (403)', [403, 404], 'GET', `/api/boards/${boardId}`, { token: C });
  await call('no token (401)', 401, 'GET', '/api/users/me');

  stop();
  const failed = results.filter((r) => !r.ok);
  const routes = new Set(results.map((r) => r.method + ' ' + r.path));
  console.log(`\n${results.length - failed.length}/${results.length} checks ok, ${routes.size} distinct routes`);
  for (const f of failed) console.log(`  ${f.name}: ${f.method} ${f.path} -> ${f.status}`);
  process.exitCode = failed.length ? 1 : 0;
}

main().catch((e) => { console.error(e); process.exit(2); });
