'use strict';
// Shared helpers for the Levity load harness. Node built-ins only (same client as kizuna: node:http).
const http = require('node:http');
const net = require('node:net');
const crypto = require('node:crypto');
const { execFileSync } = require('node:child_process');

const BASE = new URL(process.env.LEVITY_URL || 'http://127.0.0.1:3001');
const REDIS = { host: '127.0.0.1', port: Number(process.env.LEVITY_REDIS_PORT || 56390) };
const PG_CONTAINER = process.env.LEVITY_PG_CONTAINER || 'levity-load-postgres-1';
const JWT_SECRET = process.env.JWT_SECRET || 'load-test-jwt-secret-0123456789abcdef';
const PASSWORD = 'loadtest-pass';

function agent(maxSockets = 64) {
  return new http.Agent({ keepAlive: true, maxSockets, maxFreeSockets: maxSockets, scheduling: 'fifo' });
}

const defaultAgent = agent(64);

/** Resolves { status, body, ms }. Never rejects: transport errors come back as status 0. */
function request(method, path, opts = {}) {
  const { token, json, raw, contentType, headers = {}, timeoutMs = 15000, ag = defaultAgent } = opts;
  return new Promise((resolve) => {
    const h = { ...headers };
    let payload = null;
    if (json !== undefined) {
      payload = Buffer.from(JSON.stringify(json));
      h['content-type'] = 'application/json';
    } else if (raw) {
      payload = raw;
      h['content-type'] = contentType;
    }
    if (payload) h['content-length'] = payload.length;
    if (token) h.authorization = 'Bearer ' + token;
    const started = performance.now();
    const req = http.request({ host: BASE.hostname, port: BASE.port, method, path, headers: h, agent: ag, timeout: timeoutMs }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => {
        const text = Buffer.concat(chunks).toString('utf8');
        let body = text;
        if (text && (res.headers['content-type'] || '').includes('json')) {
          try { body = JSON.parse(text); } catch { /* keep text */ }
        }
        resolve({ status: res.statusCode, body, ms: performance.now() - started });
      });
      res.on('error', () => resolve({ status: 0, body: 'res-error', ms: performance.now() - started }));
    });
    req.on('timeout', () => req.destroy(new Error('timeout')));
    req.on('error', (e) => resolve({ status: 0, body: String(e.message), ms: performance.now() - started }));
    if (payload) req.write(payload);
    req.end();
  });
}

function b64url(buf) {
  return Buffer.from(buf).toString('base64url');
}

/** Same format AccessTokens.sign writes. Used only to hand pre-seeded users a token without paying bcrypt. */
function mintToken(id, username, ttlSeconds = 24 * 3600) {
  const now = Math.floor(Date.now() / 1000);
  const header = b64url('{"alg":"HS256","typ":"JWT"}');
  const payload = b64url(`{"id":"${id}","username":"${username}","iat":${now},"exp":${now + ttlSeconds}}`);
  const sig = crypto.createHmac('sha256', JWT_SECRET).update(header + '.' + payload).digest('base64url');
  return `${header}.${payload}.${sig}`;
}

function psql(sql) {
  return execFileSync('docker', ['exec', '-i', PG_CONTAINER, 'psql', '-U', 'levity_load', '-d', 'levity_load', '-At', '-F', '\t', '-v', 'ON_ERROR_STOP=1'], {
    input: sql,
    encoding: 'utf8',
    maxBuffer: 256 * 1024 * 1024,
  });
}

/**
 * The API rate limiter is always on: 100 requests / 15 min per user (or per X-Forwarded-For hash).
 * A capacity test needs it out of the way, but the INCR it does on every request is real cost and stays.
 * This keeps deleting rl:* keys so no bucket reaches the ceiling.
 */
function startRateLimitReset(intervalMs = 500) {
  const script = "local n=0 for _,k in ipairs(redis.call('keys','rl:*')) do redis.call('unlink',k) n=n+1 end return n";
  const cmd = `*3\r\n$4\r\nEVAL\r\n$${Buffer.byteLength(script)}\r\n${script}\r\n$1\r\n0\r\n`;
  let sock = null;
  const connect = () => {
    sock = net.createConnection(REDIS);
    sock.on('data', () => {});
    sock.on('error', () => { sock = null; });
    sock.on('close', () => { sock = null; });
  };
  connect();
  const timer = setInterval(() => {
    if (!sock) connect();
    else sock.write(cmd);
  }, intervalMs);
  timer.unref();
  return () => { clearInterval(timer); if (sock) sock.end(); };
}

function redisCommand(...args) {
  return new Promise((resolve, reject) => {
    const sock = net.createConnection(REDIS);
    let out = '';
    sock.on('data', (d) => { out += d; sock.end(); });
    sock.on('end', () => resolve(out));
    sock.on('error', reject);
    sock.write(`*${args.length}\r\n` + args.map((a) => `$${Buffer.byteLength(String(a))}\r\n${a}\r\n`).join(''));
  });
}

// 1x1 PNG.
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==', 'base64');

function multipart(fields, file) {
  const boundary = '----levityload' + crypto.randomBytes(8).toString('hex');
  const parts = [];
  for (const [k, v] of Object.entries(fields)) {
    parts.push(Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="${k}"\r\n\r\n${v}\r\n`));
  }
  if (file) {
    parts.push(Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="${file.name}"\r\nContent-Type: ${file.type}\r\n\r\n`));
    parts.push(file.data);
    parts.push(Buffer.from('\r\n'));
  }
  parts.push(Buffer.from(`--${boundary}--\r\n`));
  return { raw: Buffer.concat(parts), contentType: `multipart/form-data; boundary=${boundary}` };
}

/** Run fn over items with bounded concurrency. */
async function pool(items, concurrency, fn) {
  const results = new Array(items.length);
  let next = 0;
  async function worker() {
    while (next < items.length) {
      const i = next++;
      results[i] = await fn(items[i], i);
    }
  }
  await Promise.all(Array.from({ length: Math.min(concurrency, items.length) }, worker));
  return results;
}

function pct(sorted, p) {
  if (!sorted.length) return null;
  const i = Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1));
  return sorted[i];
}

function summarize(latencies) {
  const s = Float64Array.from(latencies).sort();
  const r = (v) => (v == null ? null : Math.round(v * 100) / 100);
  return { n: s.length, p50: r(pct(s, 50)), p95: r(pct(s, 95)), p99: r(pct(s, 99)), max: r(s[s.length - 1]) };
}

/** API in a container (LEVITY_API_CONTAINER): CPU seconds and memory from its cgroup. */
function containerSample(name) {
  try {
    const out = execFileSync('docker', ['exec', name, 'sh', '-c', 'cat /sys/fs/cgroup/cpu.stat /sys/fs/cgroup/memory.current'], { encoding: 'utf8', env: { ...process.env, MSYS_NO_PATHCONV: '1' } });
    const cpu = Number(/usage_usec (\d+)/.exec(out)[1]) / 1e6;
    const rss = Number(out.trim().split('\n').pop());
    return { cpu, rss, at: Date.now() };
  } catch {
    return null;
  }
}

/** Windows process CPU/RSS sample for a PID via PowerShell (seconds of CPU, bytes). */
function processSample(pid) {
  if (process.env.LEVITY_API_CONTAINER) return containerSample(process.env.LEVITY_API_CONTAINER);
  try {
    const out = execFileSync('powershell.exe', ['-NoProfile', '-Command', `$p=Get-Process -Id ${pid}; "$($p.TotalProcessorTime.TotalSeconds) $($p.WorkingSet64)"`], { encoding: 'utf8' }).trim();
    const [cpu, rss] = out.split(/\s+/).map(Number);
    return { cpu, rss, at: Date.now() };
  } catch {
    return null;
  }
}

function javaPid() {
  if (process.env.LEVITY_API_CONTAINER) return process.env.LEVITY_API_CONTAINER;
  // Oracle's javapath\java.exe is a launcher; the JVM doing the work is its child, so skip the launcher.
  const out = execFileSync('powershell.exe', ['-NoProfile', '-Command', "(Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { $_.CommandLine -like '*quarkus-run.jar*' -and $_.ExecutablePath -notlike '*javapath*' } | Select-Object -First 1).ProcessId"], { encoding: 'utf8' }).trim();
  return out ? Number(out) : null;
}

function containerCpu() {
  try {
    const out = execFileSync('docker', ['stats', '--no-stream', '--format', '{{.Name}}\t{{.CPUPerc}}\t{{.MemUsage}}'], { encoding: 'utf8' });
    return out.trim().split('\n').filter((l) => l.startsWith('levity-load')).map((l) => {
      const [name, cpu, mem] = l.split('\t');
      return { name, cpu, mem };
    });
  } catch {
    return [];
  }
}

module.exports = {
  BASE, PASSWORD, agent, request, mintToken, psql, startRateLimitReset, redisCommand,
  PNG, multipart, pool, summarize, processSample, javaPid, containerCpu,
};
