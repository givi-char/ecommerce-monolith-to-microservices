// Native Windows/host fallback when Docker's clock produces invalid k6 timings.
// Use the same engine and network path for both architectures in a comparison.
import http from 'node:http';
import https from 'node:https';
import { performance } from 'node:perf_hooks';
import { mkdir, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const base = process.env.BASE_URL || 'http://127.0.0.1:8090';
const mode = process.env.MODE || 'microservices';
const rate = Number(process.env.RATE || 100);
const seconds = Number(process.env.SECONDS || 60);
const hotSet = Number(process.env.HOT_SET || 100);
const workload = process.env.WORKLOAD || 'catalog';
const runPhase = process.env.BENCHMARK_PHASE || 'measurement';
const maxInflight = 200;
if (![rate, seconds, hotSet].every(n => Number.isInteger(n) && n > 0)
    || !['catalog', 'detail', 'list', 'inventory'].includes(workload)
    || !['monolith', 'microservices'].includes(mode)
    || !['warmup','measurement'].includes(runPhase)) throw new Error('Invalid benchmark parameters');
const urlBase = new URL(base);
const transport = urlBase.protocol === 'https:' ? https : http;
const agent = new transport.Agent({ keepAlive: true, maxSockets: maxInflight, maxFreeSockets: 20 });

function request(route, expectedId, idField = 'id') {
  const started = performance.now();
  return new Promise(resolve => {
    let finished = false;
    let timer;
    const finish = result => {
      if (finished) return;
      finished = true;
      clearTimeout(timer);
      resolve({ ...result, ms: performance.now() - started });
    };
    const req = transport.get(new URL(route, urlBase), { agent }, response => {
      let body = '';
      response.setEncoding('utf8');
      response.on('data', chunk => { body += chunk; if (body.length > 2_000_000) req.destroy(new Error('Oversized response')); });
      response.on('end', () => {
        let valid = false;
        try {
          const parsed = JSON.parse(body);
          const payload = parsed.data === undefined ? parsed : parsed.data;
          valid = expectedId ? payload[idField] === expectedId : Array.isArray(payload.content) && payload.content.length === 20;
        } catch (_) { /* A fast invalid response is still a failure. */ }
        finish({ ok: response.statusCode === 200 && valid, status: response.statusCode });
      });
      response.on('aborted', () => finish({ ok: false, status: 0 }));
      response.on('error', () => finish({ ok: false, status: 0 }));
    });
    timer = setTimeout(() => req.destroy(new Error('Request deadline exceeded')), 10_000);
    req.on('error', () => finish({ ok: false, status: 0 }));
  });
}

for (let id = 1; id <= Math.min(hotSet, 100); id++) {
  const route = workload === 'inventory' ? `/api/v1/products/${id}/inventory` : `/api/v1/products/${id}`;
  if (!(await request(route, id, workload === 'inventory' ? 'productId' : 'id')).ok) {
    agent.destroy(); throw new Error(`Warmup product ${id} failed`);
  }
}
const samples = [];
const statuses = {};
let failed = 0, inflight = 0, dropped = 0, next = 0;
const planned = rate * seconds;
const started = performance.now();
await new Promise(resolve => {
  const tick = setInterval(() => {
    const elapsed = performance.now() - started;
    while (next < planned && next * 1000 / rate <= Math.min(elapsed, seconds * 1000)) {
      const scheduled = next++ * 1000 / rate;
      if (inflight >= maxInflight || elapsed - scheduled > 100) { dropped++; continue; }
      const detail = workload === 'detail' || workload === 'inventory' || (workload === 'catalog' && Math.random() < 0.8);
      const id = 1 + Math.floor(Math.random() * hotSet);
      const route = workload === 'inventory' ? `/api/v1/products/${id}/inventory`
        : detail ? `/api/v1/products/${id}` : `/api/v1/products/paged?page=${Math.floor(Math.random() * 5)}&size=20&sort=id,asc`;
      inflight++;
      request(route, detail ? id : null, workload === 'inventory' ? 'productId' : 'id').then(result => {
        samples.push(result.ms);
        statuses[result.status] = (statuses[result.status] || 0) + 1;
        if (!result.ok) failed++;
        inflight--;
      });
    }
    if (next === planned && inflight === 0 && elapsed >= seconds * 1000) { clearInterval(tick); resolve(); }
  }, 2);
});
const elapsedSeconds = (performance.now() - started) / 1000;
agent.destroy();
samples.sort((a, b) => a - b);
const percentile = p => samples[Math.min(samples.length - 1, Math.floor((samples.length - 1) * p))] || 0;
const result = {
  metadata: { engine: 'node-native', mode, base, rate, seconds, hotSet, workload, runPhase,
    warmupRequests: Math.min(hotSet, 100), warmupExcluded: true, timingValid: true },
  requests: samples.length, planned, failed, dropped, statuses, elapsedSeconds,
  achievedRps: samples.length / elapsedSeconds,
  latencyMs: { min: samples[0] || 0, p50: percentile(.5), p95: percentile(.95), p99: percentile(.99),
    max: samples.at(-1) || 0, avg: samples.reduce((a, b) => a + b, 0) / (samples.length || 1) },
};
result.passed = samples.length > 0 && failed / samples.length < .01 && dropped === 0 && result.latencyMs.p95 < 500;
const directory = path.join(path.dirname(fileURLToPath(import.meta.url)), 'results', runPhase === 'warmup' ? 'warmup' : '');
await mkdir(directory, { recursive: true });
const file = path.join(directory, `${mode}-${workload}-native-${new Date().toISOString().replace(/[:.]/g, '-')}.json`);
await writeFile(file, JSON.stringify(result, null, 2));
console.log(JSON.stringify({ ...result, file }, null, 2));
if (!result.passed) process.exitCode = 1;
