'use strict';
// Security regression: tries to exploit each finding from docs/security/FINDINGS.md against a running API.
// Every check must be refused. Needs the disposable compose (it flushes that Redis and edits that database).
// node scripts/load/security.cjs
const { request, agent, PNG, multipart, psql, redisCommand, pool } = require('./lib.cjs');

const PASSWORD = 'loadtest-pass';
const results = [];
function check(id, name, ok, detail = '') {
  results.push({ id, name, ok, detail });
  console.log(`${ok ? 'PASS' : 'FAIL'}  #${id} ${name}${detail ? '  (' + detail + ')' : ''}`);
}

async function main() {
  await redisCommand('FLUSHALL');
  const tag = Date.now().toString(36);
  const reg = async (n) => {
    const r = await request('POST', '/api/auth/register', { json: { username: `sec${n}_${tag}`, password: PASSWORD } });
    if (r.status !== 201) throw new Error(`register ${n}: ${r.status} ${JSON.stringify(r.body)}`);
    return { token: r.body.access_token, id: r.body.user.id, username: `sec${n}_${tag}` };
  };
  const [owner, admin, member, outsider, owner2] = [await reg('o'), await reg('a'), await reg('m'), await reg('x'), await reg('o2')];
  const ws = (await request('POST', '/api/workspaces', { token: owner.token, json: { name: 'Sec A' } })).body;
  const ws2 = (await request('POST', '/api/workspaces', { token: owner2.token, json: { name: 'Sec B' } })).body;
  const board = (await request('GET', `/api/workspaces/${ws.id}/boards`, { token: owner.token })).body[0].id;
  const board2 = (await request('GET', `/api/workspaces/${ws2.id}/boards`, { token: owner2.token })).body[0].id;
  const cols = (await request('GET', `/api/boards/${board}`, { token: owner.token })).body.columns.map((c) => c.id);
  const cols2 = (await request('GET', `/api/boards/${board2}`, { token: owner2.token })).body.columns.map((c) => c.id);
  const invite = async (token, wsId, b, role, wsRole) => {
    const r = await request('POST', `/api/workspaces/${wsId}/invites`, { token, json: { max_uses: 10, workspace_role: wsRole, board_grants: [{ board_id: b, board_role: role }] } });
    return { status: r.status, body: r.body, token: r.body && (r.body.invite || r.body).token };
  };
  const adminInv = await invite(owner.token, ws.id, board, 'ADMIN', 'ADMIN');
  await request('POST', `/api/workspaces/${ws.id}/invites/${adminInv.token}/accept`, { token: admin.token });
  const memberInv = await invite(owner.token, ws.id, board, 'EDITOR', 'MEMBER');
  await request('POST', `/api/workspaces/${ws.id}/invites/${memberInv.token}/accept`, { token: member.token });
  const secret = (await request('POST', `/api/boards/${board2}/issues`, { token: owner2.token, json: { content: 'SECRET of workspace B', column_id: cols2[0], description: 'confidential' } })).body;

  // 11. Cross-workspace move: an editor of A pulls B's issue into A's column.
  const mv = await request('PATCH', `/api/boards/${board}/issues/positions`, { token: member.token, json: [{ id: secret.id, position: 1, column_id: cols[0] }] });
  const snapA = (await request('GET', `/api/boards/${board}`, { token: member.token })).body;
  const leaked = JSON.stringify(snapA).includes('SECRET of workspace B');
  const stillInB = (await request('GET', `/api/boards/${board2}`, { token: owner2.token })).body.issues.some((i) => i.id === secret.id);
  check(11, 'move cannot pull an issue from another workspace', mv.status === 404 && !leaked && stillInB, `status ${mv.status}, leaked ${leaked}`);

  // 15. Assignee must be on the board.
  const asg = await request('POST', `/api/boards/${board}/issues`, { token: member.token, json: { content: 'x', column_id: cols[0], assignee_id: outsider.id } });
  check(15, 'assignee outside the board is refused', asg.status === 400, `status ${asg.status}`);

  // 12. Member directory of a workspace you are not in.
  const dir = await request('GET', `/api/users?workspace_id=${ws.id}&search=`, { token: outsider.token });
  check(12, 'user search requires workspace membership', dir.status === 403, `status ${dir.status}`);

  // 13. ADMIN mints an OWNER invite and redeems it.
  const esc = await invite(admin.token, ws.id, board, 'VIEWER', 'OWNER');
  const escAdmin = await invite(admin.token, ws.id, board, 'VIEWER', 'ADMIN');
  check(13, 'ADMIN cannot create OWNER or ADMIN invites', esc.status === 400 && escAdmin.status === 400, `status ${esc.status}/${escAdmin.status}`);
  // 13b. Accepting a weaker invite never demotes.
  await request('POST', `/api/workspaces/${ws.id}/invites/${memberInv.token}/accept`, { token: owner.token });
  const roles = (await request('GET', `/api/workspaces/${ws.id}/members`, { token: owner.token })).body;
  const ownerRole = roles.find((m) => m.user_id === owner.id)?.role;
  const boardOk = (await request('POST', `/api/workspaces/${ws.id}/tags`, { token: owner.token, json: { name: 'still-owner', color: '#112233' } })).status;
  check('13b', 'accepting a MEMBER invite does not demote the OWNER', ownerRole === 'OWNER' && boardOk === 201, `role ${ownerRole}`);

  // 10. Invite token used under another workspace URL.
  const t10 = await request('GET', `/api/workspaces/${ws2.id}/invites/${memberInv.token}`, { token: outsider.token });
  const a10 = await request('POST', `/api/workspaces/${ws2.id}/invites/${memberInv.token}/accept`, { token: outsider.token });
  check(10, 'invite token only works under its own workspace', t10.status === 404 && a10.status === 404, `get ${t10.status}, accept ${a10.status}`);

  // 5. Delete another workspace's tag through your own workspace URL.
  const tagB = (await request('POST', `/api/workspaces/${ws2.id}/tags`, { token: owner2.token, json: { name: 'b-tag', color: '#445566' } })).body;
  const prB = (await request('POST', `/api/workspaces/${ws2.id}/priorities`, { token: owner2.token, json: { name: 'b-pr', color: '#445566', icon: '!' } })).body;
  const d5 = await request('DELETE', `/api/workspaces/${ws.id}/tags/${tagB.id}`, { token: owner.token });
  const p5 = await request('DELETE', `/api/workspaces/${ws.id}/priorities/${prB.id}`, { token: owner.token });
  const tagsB = (await request('GET', `/api/workspaces/${ws2.id}/tags`, { token: owner2.token })).body.map((t) => t.id);
  const prsB = (await request('GET', `/api/workspaces/${ws2.id}/priorities`, { token: owner2.token })).body.map((t) => t.id);
  check(5, 'tag/priority of another workspace cannot be deleted', d5.status === 404 && p5.status === 404 && tagsB.includes(tagB.id) && prsB.includes(prB.id), `tag ${d5.status}, priority ${p5.status}`);

  // 1. Removed member keeps reading the board.
  await request('DELETE', `/api/workspaces/${ws.id}/members/${member.id}`, { token: owner.token });
  const r1 = await request('GET', `/api/boards/${board}`, { token: member.token });
  const w1 = await request('PATCH', `/api/boards/${board}/issues/positions`, { token: member.token, json: [{ id: snapA.issues[0]?.id || secret.id, position: 3 }] });
  check(1, 'removed member loses board access', r1.status === 403 && w1.status === 403, `read ${r1.status}, write ${w1.status}`);
  // 1b. Board rows left behind by the old code (workspace row removed, board row still ACTIVE).
  psql(`UPDATE workspace_members SET membership_status = 'REMOVED' WHERE user_id = '${admin.id}' AND workspace_id = '${ws.id}';`);
  const r1b = await request('GET', `/api/boards/${board}`, { token: admin.token });
  check('1b', 'stale board membership without workspace membership is ignored', r1b.status === 403, `status ${r1b.status}`);

  // 14. Soft-deleted workspace stays readable by direct id.
  const ws3 = (await request('POST', '/api/workspaces', { token: owner.token, json: { name: 'Sec C' } })).body;
  const board3 = (await request('GET', `/api/workspaces/${ws3.id}/boards`, { token: owner.token })).body[0].id;
  await request('DELETE', `/api/workspaces/${ws3.id}`, { token: owner.token });
  const b14 = await request('GET', `/api/boards/${board3}`, { token: owner.token });
  const t14 = await request('GET', `/api/workspaces/${ws3.id}/tags`, { token: owner.token });
  check(14, 'deleted workspace grants nothing', b14.status === 403 && t14.status === 403, `board ${b14.status}, tags ${t14.status}`);

  // 8. Non-image bytes declared as image/png.
  const html = multipart({ workspace_id: ws2.id }, { name: 'x.png', type: 'image/png', data: Buffer.from('<html><script>alert(1)</script></html>') });
  const u8 = await request('POST', '/api/files/attachments', { token: owner2.token, ...html });
  const good = await request('POST', '/api/files/attachments', { token: owner2.token, ...multipart({ workspace_id: ws2.id }, { name: 'a.png', type: 'image/png', data: PNG }) });
  check(8, 'upload checks file bytes, not the declared type', u8.status === 400 && good.status === 201, `html ${u8.status}, png ${good.status}`);

  // 9. Tampered signature.
  const url = new URL(good.body.url);
  const sig = url.searchParams.get('sig');
  url.searchParams.set('sig', (sig[0] === 'a' ? 'b' : 'a') + sig.slice(1));
  const s9 = await request('GET', url.pathname + url.search);
  const s9ok = await request('GET', new URL(good.body.url).pathname + new URL(good.body.url).search);
  check(9, 'signed download rejects a tampered signature', s9.status === 403 && s9ok.status === 200, `tampered ${s9.status}, original ${s9ok.status}`);

  // 6. /q/* on the public port.
  const m6 = await request('GET', '/q/metrics');
  const o6 = await request('GET', '/q/openapi');
  check(6, 'metrics and openapi are not on the public port', m6.status === 404 && o6.status === 404, `metrics ${m6.status}, openapi ${o6.status}`);

  // 7. /ready flood must not hold pool connections.
  const ag = agent(64);
  const t7 = Date.now();
  const ready = await pool(Array.from({ length: 3000 }), 64, () => request('GET', '/ready', { ag }));
  const ms7 = Date.now() - t7;
  const ok7 = ready.filter((r) => r.status === 200).length;
  const during = await request('GET', `/api/boards/${board2}`, { token: owner2.token });
  check(7, '/ready flood is cheap and answers', ok7 === 3000 && during.status === 200, `${ok7}/3000 ok in ${ms7} ms`);

  // 4. 64 concurrent authenticated requests (the old Redis pool overflowed at ~24).
  const busy = await pool(Array.from({ length: 1500 }), 64, (_, i) => request('GET', '/api/users/me', { token: [owner, owner2, outsider][i % 3].token, ag }));
  await redisCommand('FLUSHALL');
  const code = (r) => (r.body && r.body.code) || r.status;
  const busy503 = busy.filter((r) => code(r) === 'BUSY').length;
  const shed = busy.filter((r) => code(r) === 'OVERLOADED').length;
  check(4, 'no 503 at 64 concurrent requests (Redis pool or admission)', busy503 === 0 && shed === 0, `BUSY ${busy503}, OVERLOADED ${shed} of 1500`);

  // 16. Login timing: unknown user must cost the same bcrypt as a known one.
  const time = async (username) => { const s = performance.now(); await request('POST', '/api/auth/login', { json: { username, password: 'wrong-pass' } }); return performance.now() - s; };
  await time(`nobody_${tag}`); // first call builds the decoy hash
  const known = [], unknown = [];
  for (let i = 0; i < 4; i++) { known.push(await time(owner2.username)); unknown.push(await time(`nobody_${tag}_${i}`)); }
  const med = (a) => a.sort((x, y) => x - y)[a.length >> 1];
  check(16, 'login time does not reveal whether a username exists', med(unknown) > 0.5 * med(known), `known ${med(known).toFixed(0)} ms, unknown ${med(unknown).toFixed(0)} ms`);

  // 2+3b. Per-username brake: after 10 failures even the right password is refused for the window.
  await redisCommand('FLUSHALL');
  for (let i = 0; i < 10; i++) await request('POST', '/api/auth/login', { json: { username: outsider.username, password: 'wrong-pass' } });
  const locked = await request('POST', '/api/auth/login', { json: { username: outsider.username, password: PASSWORD } });
  const other = await request('POST', '/api/auth/login', { json: { username: owner.username, password: PASSWORD } });
  check('2b', 'password guessing on one username is braked', locked.status === 429 && other.status === 200, `locked ${locked.status}, other user ${other.status}`);

  // 2+3. Spoofed X-Forwarded-For must not open new anonymous buckets.
  await redisCommand('FLUSHALL');
  const spoof = await pool(Array.from({ length: 130 }), 8, (_, i) => request('GET', '/', { headers: { 'x-forwarded-for': `203.0.113.${i % 250}` } }));
  const limited = spoof.filter((r) => r.status === 429).length;
  await redisCommand('FLUSHALL');
  check(2, 'X-Forwarded-For does not bypass the anonymous limit', limited >= 25, `${limited} of 130 refused with 429`);

  ag.destroy();
  const failed = results.filter((r) => !r.ok);
  console.log(`\n${results.length - failed.length}/${results.length} security checks passed`);
  process.exitCode = failed.length ? 1 : 0;
}

main().catch((e) => { console.error(e); process.exit(2); });
