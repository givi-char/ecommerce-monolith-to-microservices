import http from 'k6/http';
import { check, sleep } from 'k6';
import exec from 'k6/execution';
import { Counter, Rate, Trend } from 'k6/metrics';

const base = (__ENV.BASE_URL || 'http://127.0.0.1:8090').replace(/\/$/, '');
const baselineUsers = Number(__ENV.BASELINE_USERS || 10);
const peakUsers = Number(__ENV.PEAK_USERS || 200);
const baselineSeconds = Number(__ENV.BASELINE_SECONDS || 30);
const spikeSeconds = Number(__ENV.SPIKE_SECONDS || 120);
const recoverySeconds = Number(__ENV.RECOVERY_SECONDS || 360);
const thinkSeconds = Number(__ENV.THINK_SECONDS || 1);
const hotSet = Number(__ENV.HOT_SET || 15000);
if (![baselineUsers, peakUsers, baselineSeconds, spikeSeconds, recoverySeconds, hotSet]
    .every(n => Number.isInteger(n) && n > 0)
    || peakUsers < baselineUsers || !Number.isFinite(thinkSeconds) || thinkSeconds < 0) {
  throw new Error('Invalid spike-test settings');
}
const phases = {};
for (const name of ['baseline', 'spike', 'recovery']) {
  phases[name] = {
    requests: new Counter(`${name}_requests`),
    failures: new Rate(`${name}_failures`),
    latency: new Trend(`${name}_latency`, true),
  };
}

export const options = {
  scenarios: {
    simultaneous_users: {
      executor: 'ramping-vus',
      startVUs: baselineUsers,
      gracefulRampDown: '15s',
      gracefulStop: '15s',
      stages: [
        { target: baselineUsers, duration: `${baselineSeconds}s` },
        { target: peakUsers, duration: '1s' },
        { target: peakUsers, duration: `${spikeSeconds}s` },
        { target: baselineUsers, duration: '1s' },
        { target: baselineUsers, duration: `${recoverySeconds}s` },
      ],
    },
  },
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'],
  tags: { run: __ENV.RUN_NAME || 'sudden-users', architecture: 'microservices' },
  thresholds: {
    baseline_failures: ['rate<0.01'],
    spike_failures: ['rate<0.01'],
    recovery_failures: ['rate<0.01'],
    baseline_latency: ['p(95)<500'],
    spike_latency: ['p(95)<1000'],
    recovery_latency: ['p(95)<500'],
    checks: ['rate>0.99'],
  },
};

export function setup() {
  const response = http.get(`${base}/api/v1/products/1`, { timeout: '10s', tags: { name: 'setup' } });
  if (response.status !== 200) throw new Error(`Product API unavailable: HTTP ${response.status}`);
}

export default function () {
  const elapsed = (Date.now() - exec.scenario.startTime) / 1000;
  const phase = elapsed < baselineSeconds ? 'baseline'
    : elapsed < baselineSeconds + 1 + spikeSeconds ? 'spike' : 'recovery';
  const detail = Math.random() < 0.8;
  const id = 1 + Math.floor(Math.random() * hotSet);
  const route = detail ? `/api/v1/products/${id}`
    : `/api/v1/products/paged?page=${Math.floor(Math.random() * 5)}&size=20&sort=id,asc`;
  const response = http.get(`${base}${route}`, {
    timeout: '10s', tags: { phase, name: detail ? 'product-detail' : 'product-list' },
  });
  let valid = false;
  try {
    const payload = response.json();
    valid = detail ? payload.id === id : Array.isArray(payload.content) && payload.content.length === 20;
  } catch (_) { /* Invalid response bodies count as failures. */ }
  const ok = response.status === 200 && valid;
  phases[phase].requests.add(1);
  phases[phase].failures.add(!ok);
  phases[phase].latency.add(response.timings.duration);
  check(response, { 'HTTP 200 and valid product data': () => ok });
  sleep(thinkSeconds);
}

export function handleSummary(data) {
  const metrics = name => data.metrics[name] ? data.metrics[name].values : {};
  const results = {};
  let timingValid = true;
  for (const name of ['baseline', 'spike', 'recovery']) {
    const requests = metrics(`${name}_requests`).count || 0;
    const failureRate = metrics(`${name}_failures`).rate || 0;
    const latency = metrics(`${name}_latency`);
    results[name] = { requests, failures: Math.round(requests * failureRate), failureRate, latencyMs: latency };
    timingValid = timingValid && requests > 0 && latency.min >= 0;
  }
  const result = {
    metadata: { base, baselineUsers, peakUsers, baselineSeconds, spikeSeconds,
      recoverySeconds, rampSeconds: 1, thinkSeconds, hotSet, timingValid,
      scope: 'Read-only product API clients; not full rendered browsers or authenticated checkout',
      setupExcludedFromPhaseMetrics: true },
    phases: results,
    virtualUsers: metrics('vus'),
    iterations: metrics('iterations'),
    ...data,
  };
  return {
    [__ENV.SUMMARY_FILE || '/results/spike-summary.json']: JSON.stringify(result, null, 2),
    stdout: JSON.stringify({ metadata: result.metadata, phases: results,
      virtualUsers: result.virtualUsers, iterations: result.iterations }, null, 2) + '\n',
  };
}
