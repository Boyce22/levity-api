// Round trips/s through the Docker Desktop port forward: N sockets, each PING, wait, repeat.
const net = require('node:net');
const N = Number(process.argv[2] || 32), DUR = 5000;
let ops = 0; const lat = [];
const t0 = Date.now();
Promise.all(Array.from({ length: N }, () => new Promise((res) => {
  const s = net.createConnection({ host: '127.0.0.1', port: 56390 });
  s.setNoDelay(true);
  let sent;
  const go = () => { if (Date.now() - t0 > DUR) { s.end(); return res(); } sent = process.hrtime.bigint(); s.write('PING\r\n'); };
  s.on('data', () => { ops++; if (lat.length < 200000) lat.push(Number(process.hrtime.bigint() - sent) / 1e6); go(); });
  s.on('connect', go);
}))).then(() => { lat.sort((a, b) => a - b); console.log(`sockets ${N}: ${Math.round(ops / (DUR / 1000))} round trips/s, p50 ${lat[lat.length >> 1].toFixed(3)} ms`); });
