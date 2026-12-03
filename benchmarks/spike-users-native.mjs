// Simultaneous read-only API users, generated on the host to spare Minikube RAM.
import http from 'node:http';
import https from 'node:https';
import { performance } from 'node:perf_hooks';
import { setTimeout as delay } from 'node:timers/promises';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { mkdir, writeFile, appendFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const config = {
  base: process.env.BASE_URL || 'http://127.0.0.1:8090',
  baselineUsers: Number(process.env.BASELINE_USERS || 10),
  peakUsers: Number(process.env.PEAK_USERS || 1000),
  baselineSeconds: Number(process.env.BASELINE_SECONDS || 30),
  spikeSeconds: Number(process.env.SPIKE_SECONDS || 120),
  recoverySeconds: Number(process.env.RECOVERY_SECONDS || 360),
  thinkMs: Number(process.env.THINK_MS || 1000),
  hotSet: Number(process.env.HOT_SET || 15000),
};
if (!Object.entries(config).filter(([key]) => key !== 'base').every(([, n]) => Number.isInteger(n) && n > 0)
    || config.peakUsers < config.baselineUsers || config.peakUsers > 2000) throw new Error('Invalid spike settings');
const transport = new URL(config.base).protocol === 'https:' ? https : http;
const agent = new transport.Agent({ keepAlive: true, maxSockets: config.peakUsers, maxFreeSockets: config.peakUsers });
const abort = new AbortController();
let interrupted = false;
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { interrupted = true; abort.abort(); });
const folder = path.join(path.dirname(fileURLToPath(import.meta.url)), 'results');
await mkdir(folder, { recursive: true });
const startedUtc = new Date().toISOString();
const stamp = startedUtc.replace(/[:.]/g, '-');
const summaryFile = path.join(folder, `spike-native-${stamp}.json`);
const timelineFile = path.join(folder, `spike-native-${stamp}-cluster.jsonl`);
const run = promisify(execFile);
const phases = Object.fromEntries(['baseline', 'spike', 'recovery'].map(name => [name,
  { samples: [], failures: 0, statuses: {}, errors: {}, failureSamples: [], maxUsers: 0, maxInFlight: 0 }]));
let phase = 'baseline', targetUsers = 0, inflight = 0, sampling = false;
const workers = new Map();
const started = performance.now();

function request(route, expectedId) {
  const begin = performance.now();
  return new Promise(resolve => {
    let finished = false, timer;
    const finish = (status, valid, error = '', body = '') => {
      if (finished) return;
      finished = true;
      clearTimeout(timer);
      resolve({ status, ok: status === 200 && valid, ms: performance.now() - begin, error, body });
    };
    const req = transport.get(new URL(route, config.base), { agent }, response => {
      let body = '';
      response.setEncoding('utf8');
      response.on('data', chunk => { body += chunk; if (body.length > 2_000_000) req.destroy(new Error('Oversized response')); });
      response.on('end', () => {
        let valid = false;
        try {
          const payload = JSON.parse(body);
          valid = expectedId ? payload.id === expectedId : Array.isArray(payload.content) && payload.content.length === 20;
        } catch (_) { /* Invalid JSON counts as failure. */ }
        finish(response.statusCode, valid, '', response.statusCode !== 200 || !valid ? body.slice(0, 512) : '');
      });
      response.on('aborted', () => finish(0, false, 'aborted'));
      response.on('error', error => finish(0, false, error.code || error.message));
    });
    timer = setTimeout(() => req.destroy(new Error('10s request deadline')), 10_000);
    req.on('error', error => finish(0, false, error.code || error.message));
  });
}

async function user(id) {
  while (!abort.signal.aborted && id <= targetUsers) {
    const current = phases[phase];
    current.maxUsers = Math.max(current.maxUsers, workers.size);
    inflight++;
    current.maxInFlight = Math.max(current.maxInFlight, inflight);
    const detail = Math.random() < 0.8;
    const productId = 1 + Math.floor(Math.random() * config.hotSet);
    const route = detail ? `/api/v1/products/${productId}`
      : `/api/v1/products/paged?page=${Math.floor(Math.random() * 5)}&size=20&sort=id,asc`;
    const result = await request(route, detail ? productId : null);
    inflight--;
    current.samples.push(result.ms);
    current.statuses[result.status] = (current.statuses[result.status] || 0) + 1;
    if (!result.ok) current.failures++;
    if (!result.ok && current.failureSamples.length < 5) current.failureSamples.push({ route, status: result.status, error: result.error, body: result.body });
    if (result.error) current.errors[result.error] = (current.errors[result.error] || 0) + 1;
    try { await delay(config.thinkMs, undefined, { signal: abort.signal }); } catch (_) { break; }
  }
}

async function sample() {
  if (sampling) return;
  sampling = true;
  try {
    const { stdout } = await run('kubectl', ['--context=minikube', 'get', 'deployments,hpa', '-o', 'json', '--request-timeout=5s'],
      { timeout: 9000, maxBuffer: 2_000_000, windowsHide: true });
    const items = JSON.parse(stdout).items;
    const counters = { requests: phases[phase].samples.length, failures: phases[phase].failures };
    console.log(`${new Date().toISOString()} phase=${phase} users=${workers.size} inflight=${inflight} completed=${counters.requests} failures=${counters.failures}`);
    const resources = {};
    // cgroup PSI describes this Minikube node; /proc PSI describes the Docker VM.
    // Optional diagnostics never change the measured request outcomes.
    await Promise.all(Object.entries({ memoryBytes: '/sys/fs/cgroup/memory.current',
      nodeMemoryPsi: '/sys/fs/cgroup/memory.pressure', nodeCpuPsi: '/sys/fs/cgroup/cpu.pressure',
      nodeCpuStat: '/sys/fs/cgroup/cpu.stat', nodeCpuMax: '/sys/fs/cgroup/cpu.max',
      vmMemoryPsi: '/proc/pressure/memory' }).map(async ([key, file]) => {
      try {
        resources[key] = (await run('docker', ['exec', 'minikube', 'cat', file],
          { timeout: 4000, maxBuffer: 10000, windowsHide: true })).stdout.trim();
      } catch (error) { resources[`${key}Error`] = error.message; }
    }));
    await appendFile(timelineFile, JSON.stringify({ utc: new Date().toISOString(), phase, ...counters,
      elapsedSeconds: (performance.now() - started) / 1000, activeUsers: workers.size, inflight,
      resources,
      deployments: items.filter(i => i.kind === 'Deployment').map(i => ({ name: i.metadata.name,
        desired: i.spec.replicas, ready: i.status.readyReplicas || 0,
        images: i.spec.template.spec.containers.map(container => container.image) })),
      hpas: items.filter(i => i.kind === 'HorizontalPodAutoscaler').map(i => ({ name: i.metadata.name,
        min: i.spec.minReplicas, max: i.spec.maxReplicas,
        current: i.status.currentReplicas, desired: i.status.desiredReplicas,
        cpuPercent: i.status.currentMetrics?.[0]?.resource?.current?.averageUtilization })),
    }) + '\n');
  } catch (error) {
    await appendFile(timelineFile, JSON.stringify({ utc: new Date().toISOString(), phase, error: error.message }) + '\n');
  } finally { sampling = false; }
}

if (!(await request('/api/v1/products/1', 1)).ok) { agent.destroy(); throw new Error('Gateway API unavailable before test'); }
await sample();
const monitor = setInterval(() => { void sample(); }, 15_000);
try {
  for (const [name, count, seconds] of [
    ['baseline', config.baselineUsers, config.baselineSeconds],
    ['spike', config.peakUsers, config.spikeSeconds],
    ['recovery', config.baselineUsers, config.recoverySeconds],
  ]) {
    if (abort.signal.aborted) break;
    phase = name;
    targetUsers = count;
    phases[name].startedSeconds = (performance.now() - started) / 1000;
    phases[name].targetUsers = count;
    phases[name].plannedSeconds = seconds;
    for (let id = 1; id <= count; id++) {
      if (!workers.has(id)) {
        const promise = user(id).finally(() => workers.delete(id));
        workers.set(id, promise);
      }
    }
    console.log(`${new Date().toISOString()} phase=${name} targetUsers=${count} duration=${seconds}s`);
    await sample();
    try { await delay(seconds * 1000, undefined, { signal: abort.signal }); } catch (_) { break; }
    phases[name].endedSeconds = (performance.now() - started) / 1000;
  }
} finally {
  targetUsers = 0;
  clearInterval(monitor);
  await Promise.allSettled([...workers.values()]);
  while (sampling) await delay(50);
  await sample();
  agent.destroy();
}
const results = {};
for (const [name, data] of Object.entries(phases)) {
  data.samples.sort((a, b) => a - b);
  const percentile = p => data.samples[Math.floor((data.samples.length - 1) * p)] || 0;
  const seconds = (data.endedSeconds || (performance.now() - started) / 1000) - (data.startedSeconds || 0);
  results[name] = { targetUsers: data.targetUsers, maxUsers: data.maxUsers, maxInFlight: data.maxInFlight,
    requests: data.samples.length, failures: data.failures, failureRate: data.failures / (data.samples.length || 1),
    statuses: data.statuses, errors: data.errors, failureSamples: data.failureSamples, seconds, rps: data.samples.length / seconds,
    latencyMs: { min: data.samples[0] || 0, p50: percentile(.5), p95: percentile(.95), p99: percentile(.99),
      max: data.samples.at(-1) || 0, avg: data.samples.reduce((a, b) => a + b, 0) / (data.samples.length || 1) } };
}
const result = { metadata: { ...config, engine: 'native-host', interrupted, startedUtc, requiredFailures: 0,
    scope: 'Simultaneous read-only product API users; 80% detail and 20% list; no checkout or browser rendering' },
  phases: results, timelineFile };
result.passed = !interrupted && Object.entries(results).every(([name, data]) =>
  data.requests > 0 && data.failures === 0 && data.latencyMs.p95 < (name === 'spike' ? 1000 : 500));
await writeFile(summaryFile, JSON.stringify(result, null, 2));
console.log(JSON.stringify({ ...result, summaryFile }, null, 2));
if (!result.passed) process.exitCode = 1;
