import http from 'k6/http';
import { check } from 'k6';

const base = (__ENV.BASE_URL || 'http://127.0.0.1:8090').replace(/\/$/, '');
const mode = __ENV.MODE || 'microservices';
const rate = Number(__ENV.RATE || 30);
const duration = __ENV.DURATION || '60s';
const hotSet = Number(__ENV.HOT_SET || 100);
const profile = __ENV.PROFILE || 'steady';
const workload = __ENV.WORKLOAD || 'catalog';
if (!['monolith', 'microservices'].includes(mode) || !['steady', 'spike', 'soak'].includes(profile)
    || !['detail', 'list', 'catalog'].includes(workload)
    || !Number.isInteger(rate) || rate < 1 || !Number.isInteger(hotSet) || hotSet < 1) {
  throw new Error('Invalid MODE, PROFILE, WORKLOAD, RATE or HOT_SET');
}
const listPath = '/api/v1/products/paged';
const preAllocatedVUs = Number(__ENV.VUS || 30);
const scenario = profile === 'spike'
  ? { executor: 'ramping-arrival-rate', startRate: rate, timeUnit: '1s', preAllocatedVUs,
      maxVUs: Number(__ENV.MAX_VUS || 200), stages: [
        { target: rate, duration: '30s' }, { target: rate * 4, duration: '30s' },
        { target: rate * 4, duration: '120s' }, { target: rate, duration: '30s' },
        { target: rate, duration: '6m' } ] }
  : { executor: 'constant-arrival-rate', rate, timeUnit: '1s',
      duration: profile === 'soak' ? (__ENV.DURATION || '15m') : duration,
      preAllocatedVUs, maxVUs: Number(__ENV.MAX_VUS || 200) };

export const options = {
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'],
  scenarios: { catalog: scenario },
  tags: { architecture: mode, run: __ENV.RUN_NAME || 'manual', workload },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    checks: ['rate>0.99'],
    http_req_duration: [`p(95)<${__ENV.P95_MS || 500}`],
    dropped_iterations: ['count==0'],
  },
};

function request(path, name) {
  return http.get(`${base}${path}`, { timeout: '10s', tags: { name } });
}

export function setup() {
  // IDs 1..HOT_SET must exist in identical seeded datasets on both systems.
  for (let id = 1; id <= Math.min(hotSet, 100); id++) {
    const response = request(`/api/v1/products/${id}`, 'warmup-detail');
    if (response.status !== 200) throw new Error(`Seed product ${id} unavailable: HTTP ${response.status}`);
  }
}

export default function () {
  const detail = workload === 'detail' || (workload === 'catalog' && Math.random() < 0.8);
  const id = 1 + Math.floor(Math.random() * hotSet);
  const path = detail ? `/api/v1/products/${id}` : `${listPath}?page=${Math.floor(Math.random() * 5)}&size=20`;
  const response = request(path, detail ? 'product-detail' : 'product-list');
  let payload;
  try { const body = response.json(); payload = body.data === undefined ? body : body.data; } catch (_) { payload = null; }
  check(response, {
    'HTTP 200': r => r.status === 200,
    'valid product response': () => payload !== null && (detail ? payload.id === id : Array.isArray(payload.content) && payload.content.length === 20),
  });
}

export function handleSummary(data) {
  const file = __ENV.SUMMARY_FILE || '/results/summary.json';
  const value = name => data.metrics[name] ? data.metrics[name].values : {};
  return {
    [file]: JSON.stringify({ metadata: { base, mode, rate, duration, hotSet, profile, workload,
      timingValid: (value('http_req_duration').min || 0) >= 0 }, ...data }, null, 2),
    stdout: JSON.stringify({ requests: value('http_reqs'), latency: value('http_req_duration'),
      errors: value('http_req_failed'), checks: value('checks'), dropped: value('dropped_iterations') }, null, 2) + '\n',
  };
}
