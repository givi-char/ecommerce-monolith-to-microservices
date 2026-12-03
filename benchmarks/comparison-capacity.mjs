import http from 'node:http';
import https from 'node:https';
import {performance} from 'node:perf_hooks';
import {Worker} from 'node:worker_threads';
import {freemem, totalmem} from 'node:os';
import {readFile, writeFile, appendFile, mkdir} from 'node:fs/promises';
import {createHash} from 'node:crypto';
import {TimingContinuity} from './timing-continuity.mjs';
import {WorkloadWindows} from './workload-windows.mjs';
import {verifyClockDrift} from './clock-calibration.mjs';
import {validatePlan, buildSchedule, arrivalAt, requestShape, validPayload} from './comparison-plan.mjs';

const source = await readFile(new URL('./comparison-profiles.json', import.meta.url), 'utf8');
const plan = validatePlan(JSON.parse(source));
const mode = process.env.MODE || 'microservices';
if (!['microservices','monolith'].includes(mode)) throw new Error('Invalid architecture mode');
const base = new URL(process.env.BASE_URL || (mode === 'monolith' ? 'http://127.0.0.1:8080' : 'http://127.0.0.1:8090'));
if (!['http:','https:'].includes(base.protocol)) throw new Error('HTTP base URL required');
const selection = process.env.CAPACITY_PROFILES?.split(',').filter(Boolean);
if (selection?.some(name => !plan.profiles.some(p => p.name === name))) throw new Error('Unknown profile');
if (selection && new Set(selection).size !== selection.length) throw new Error('Duplicate profile selection');
const profiles = selection ? selection.map(name => plan.profiles.find(p => p.name === name)) : plan.profiles;
const observe = process.env.OBSERVE_KUBERNETES === '1';
const apps = (process.env.OBSERVE_APPS || 'product-service,inventory-service,user-service,order-service,api-gateway').split(',');
const gib = 1024 ** 3;
const minimumFreeMemoryBeforeRunBytes = 1.5 * gib;
const minimumFreeMemoryDuringRunBytes = 1 * gib;
const startedUtc = new Date().toISOString(), stamp = startedUtc.replace(/[:.]/g, '-');
await mkdir('benchmarks/results', {recursive: true});
const file = `benchmarks/results/capacity-${mode}-${stamp}.json`;
const timelineFile = `benchmarks/results/capacity-${mode}-${stamp}-cluster.jsonl`;
const report = {startedUtc, mode, base: base.href, planSha256: createHash('sha256').update(source).digest('hex'),
  plan, selectedProfiles: profiles.map(p => p.name), resourceParityVerified: false,
  scope: 'Read-only deterministic detail/page API traffic; mixed catalog means 80% detail and 20% page reads, not checkout',
  comparisonRequirements: 'Same total application CPU/RAM including gateway/cache, same data, response shape, cache policy and generator placement; run architectures separately',
  generator: {engine: 'native-host', retries: 0, maxInflight: plan.maxInflight,
    arrivalLatenessMs: plan.arrivalLatenessMs, requestDeadlineMs: plan.requestDeadlineMs,
    hostMemoryGuard: {minimumFreeBeforeRunBytes: minimumFreeMemoryBeforeRunBytes,
      minimumFreeDuringRunBytes: minimumFreeMemoryDuringRunBytes}},
  observer: {enabled: observe, intervalSeconds: 5, apps, timelineFile}, results: [], completed: false};
const save = () => writeFile(file, JSON.stringify(report, null, 2));
const worker = new Worker(new URL('./failover-command-worker.mjs', import.meta.url));
let commandId = 0;
const pending = new Map();
worker.on('message', ({id, result, error}) => {
  const callback = pending.get(id); if (!callback) return; pending.delete(id);
  if (error) callback.reject(new Error(error)); else callback.resolve(result);
});
worker.on('error', error => {for (const callback of pending.values()) callback.reject(error); pending.clear();});
function command(name, args, timeout = 12000) {
  return new Promise((resolve, reject) => {
    const id = ++commandId; pending.set(id, {resolve, reject});
    worker.postMessage({id, command: name, args, options: {timeout, windowsHide: true, maxBuffer: 4000000}});
  });
}
let currentProfile = null, measuring = false, sampling = false, environmentAbort = null;
async function sample() {
  if (sampling) return;
  sampling = true;
  const hostFreeBytes = freemem();
  const snapshot = {utc: new Date().toISOString(), profile: currentProfile, measuring,
    hostMemory: {freeBytes: hostFreeBytes, totalBytes: totalmem()}, generatorMemory: process.memoryUsage()};
  try {
    if (measuring && hostFreeBytes < minimumFreeMemoryDuringRunBytes) {
      environmentAbort ??= {utc: snapshot.utc, reason: 'host-free-memory-below-run-threshold',
        freeBytes: hostFreeBytes, thresholdBytes: minimumFreeMemoryDuringRunBytes};
    }
    if (observe) {
      const {stdout} = await command('kubectl', ['--context=minikube','--request-timeout=8s','-n','default',
        'get','deployments,hpa,vpa,pods','-o','json']);
      const items = JSON.parse(stdout).items;
      snapshot.deployments = items.filter(i => i.kind === 'Deployment' && apps.includes(i.metadata.name)).map(d => ({
        name: d.metadata.name, desired: d.spec.replicas, ready: d.status.readyReplicas || 0,
        containers: d.spec.template.spec.containers.map(c => ({name: c.name, image: c.image, resources: c.resources}))}));
      snapshot.hpa = items.filter(i => i.kind === 'HorizontalPodAutoscaler' && apps.includes(i.spec.scaleTargetRef.name)).map(h => ({
        app: h.spec.scaleTargetRef.name, min: h.spec.minReplicas, max: h.spec.maxReplicas,
        desired: h.status.desiredReplicas, current: h.status.currentReplicas,
        cpuPercent: h.status.currentMetrics?.[0]?.resource?.current?.averageUtilization}));
      snapshot.vpa = items.filter(i => i.kind === 'VerticalPodAutoscaler' && apps.includes(i.spec.targetRef.name)).map(v => ({
        app: v.spec.targetRef.name, mode: v.spec.updatePolicy.updateMode}));
      snapshot.pods = items.filter(i => i.kind === 'Pod' && (apps.includes(i.metadata.labels.app) || i.metadata.name === 'mysql-0')).map(p => ({
        app: p.metadata.labels.app, name: p.metadata.name, uid: p.metadata.uid, created: p.metadata.creationTimestamp,
        deleting: !!p.metadata.deletionTimestamp, ready: p.status.conditions?.some(c => c.type === 'Ready' && c.status === 'True'),
        containers: p.status.containerStatuses?.map(c => ({name: c.name, ready: c.ready, restarts: c.restartCount,
          state: c.state, lastState: c.lastState}))}));
      if (mode === 'microservices' && snapshot.vpa.some(v => v.mode !== 'Off'))
        throw new Error('VPA must remain Off during these fixed-memory experiments');
    }
  } catch (error) {snapshot.error = error.message;}
  finally {await appendFile(timelineFile, JSON.stringify(snapshot) + '\n'); sampling = false;}
}
const transport = base.protocol === 'https:' ? https : http;
const agent = new transport.Agent({keepAlive: true, maxSockets: plan.maxInflight, maxFreeSockets: 100});
function request(shape) {
  const begin = performance.now();
  return new Promise(resolve => {
    let done = false, timer;
    const finish = (status, valid, error = '', bytes = 0) => {
      if (done) return; done = true; clearTimeout(timer);
      resolve({status, ok: status === 200 && valid, error, bytes, ms: performance.now() - begin});
    };
    const req = transport.get(new URL(shape.route, base), {agent}, response => {
      let body = '', bytes = 0;
      response.setEncoding('utf8');
      response.on('data', part => {body += part; bytes += Buffer.byteLength(part); if (bytes > 2000000) req.destroy(new Error('Oversized response'));});
      response.on('end', () => {
        let valid = false;
        try {valid = validPayload(body, shape);} catch {}
        finish(response.statusCode, valid, valid ? '' : 'Invalid response contract', bytes);
      });
      response.on('aborted', () => finish(0, false, 'aborted', bytes));
      response.on('error', error => finish(0, false, error.code || error.message, bytes));
    });
    timer = setTimeout(() => req.destroy(new Error('Request deadline exceeded')), plan.requestDeadlineMs);
    req.on('error', error => finish(0, false, error.code || error.message));
  });
}
function summarize(data, seconds) {
  data.samples.sort((a,b) => a-b);
  const p = q => data.samples[Math.floor((data.samples.length - 1) * q)] || 0;
  return {name: data.name, startMs: data.startMs, endMs: data.endMs, offeredRps: data.rps,
    seconds, workload: data.workload, pageSize: data.pageSize, planned: data.planned,
    requests: data.samples.length, failed: data.failed, dropped: data.dropped,
    statuses: data.statuses, dropReasons: data.dropReasons, failureSamples: data.failureSamples,
    dropSamples: data.dropSamples, responseBytes: data.responseBytes,
    latencyMs: {p50: p(.5), p95: p(.95), p99: p(.99), max: data.samples.at(-1) || 0},
    arrivalCohorts: data.windows.summary(),
    passed: data.samples.length + data.dropped === data.planned && data.failed === 0 && data.dropped === 0 && p(.95) < plan.p95LimitMs};
}
await save();
let monitor;
try {
  const freeBeforeRunBytes = freemem();
  report.preflight = {hostFreeBytes: freeBeforeRunBytes, hostTotalBytes: totalmem(),
    minimumFreeBytes: minimumFreeMemoryBeforeRunBytes, passed: freeBeforeRunBytes >= minimumFreeMemoryBeforeRunBytes};
  if (!report.preflight.passed) {
    throw Object.assign(new Error('Insufficient host free memory; load was not started.'), {
      code: 'BENCHMARK_ENVIRONMENT_INTERRUPTED',
      details: {reason: 'host-free-memory-below-start-threshold', freeBytes: freeBeforeRunBytes,
        thresholdBytes: minimumFreeMemoryBeforeRunBytes}});
  }
  if (observe) {
    report.runtimeClock = JSON.parse((await readFile('benchmarks/results/runtime-clock.json','utf8')).replace(/^\uFEFF/,''));
    const last = report.runtimeClock.samples?.at(-1);
    if (!last || Math.abs(Date.now() - Date.parse(last.utc)) > 120000) throw new Error('Fresh wrapper clock verification required');
  }
  const shapes = [{route:'/api/v1/products/1', expectedId:1},
    ...[20,100].map(pageSize => ({route:`/api/v1/products/paged?page=0&size=${pageSize}&sort=id,asc`, pageSize}))];
  for (const shape of shapes) if (!(await request(shape)).ok) throw new Error('Initial API contract check failed');
  report.preparation = {requests: shapes.length, excluded: true};
  await sample();
  monitor = setInterval(() => void sample(), 5000);
  for (const profile of profiles) {
    currentProfile = profile.name;
    // No await inside the measured startup: baseline observations cannot invent late arrivals.
    const stages = buildSchedule(profile).map(s => ({...s, samples: [], failed: 0, dropped: 0,
      statuses: {}, dropReasons: {concurrency: 0, scheduling: 0, environment: 0}, failureSamples: [], dropSamples: [],
      responseBytes: 0, windows: new WorkloadWindows(s.rps, s.seconds)}));
    const started = performance.now(), profileStartedUtc = new Date().toISOString();
    let stageIndex = 0, localIndex = 0, inflight = 0, maxObservedInflight = 0, lastLogged = -1;
    const continuity = new TimingContinuity();
    measuring = true;
    console.log(`PROFILE ${profile.name} ${profileStartedUtc}`);
    try {
      await new Promise((resolve, reject) => {
        const tick = setInterval(() => {
          try {
            continuity.checkpoint(profile.name);
            if (environmentAbort) {
              for (let i = stageIndex; i < stages.length; i++) {
                const stage = stages[i], firstUnsent = i === stageIndex ? localIndex : 0;
                for (let index = firstUnsent; index < stage.planned; index++) {
                  stage.dropped++; stage.dropReasons.environment++; stage.windows.drop(index);
                }
                if (stage.dropSamples.length < 20) stage.dropSamples.push({reason: 'environment',
                  freeBytes: environmentAbort.freeBytes, thresholdBytes: environmentAbort.thresholdBytes});
              }
              stageIndex = stages.length;
              if (inflight === 0) {clearInterval(tick); resolve();}
              return;
            }
            const elapsed = performance.now() - started;
            while (stageIndex < stages.length) {
              const stage = stages[stageIndex];
              if (stageIndex !== lastLogged) {
                console.log(`STAGE ${profile.name}/${stage.name}: ${stage.rps} RPS, ${stage.seconds}s, page=${stage.pageSize}`);
                lastLogged = stageIndex;
              }
              while (localIndex < stage.planned && arrivalAt(stage, localIndex) <= elapsed) {
                const index = localIndex++, scheduled = arrivalAt(stage, index);
                const reason = inflight >= plan.maxInflight ? 'concurrency' : elapsed - scheduled > plan.arrivalLatenessMs ? 'scheduling' : null;
                if (reason) {
                  stage.dropped++; stage.dropReasons[reason]++; stage.windows.drop(index);
                  if (stage.dropSamples.length < 20) stage.dropSamples.push({reason, elapsedMs: elapsed, schedulingLagMs: elapsed-scheduled, inflight});
                  continue;
                }
                const shape = requestShape(plan, stage, stage.firstIndex + index);
                inflight++; maxObservedInflight = Math.max(maxObservedInflight, inflight);
                request(shape).then(result => {
                  inflight--; stage.samples.push(result.ms); stage.responseBytes += result.bytes;
                  stage.statuses[result.status] = (stage.statuses[result.status] || 0) + 1;
                  stage.windows.complete(index, result.ms, !result.ok);
                  if (!result.ok) {
                    stage.failed++;
                    if (stage.failureSamples.length < 20) stage.failureSamples.push({route: shape.route, status: result.status,
                      ms: result.ms, error: result.error, elapsedMs: performance.now() - started});
                  }
                });
              }
              if (localIndex < stage.planned) break;
              stageIndex++; localIndex = 0;
            }
            if (stageIndex === stages.length && inflight === 0 && elapsed >= stages.at(-1).endMs) {
              clearInterval(tick); resolve();
            }
          } catch (error) {clearInterval(tick); reject(error);}
        }, 2);
      });
    } finally {measuring = false;}
    const result = {name: profile.name, startedUtc: profileStartedUtc, finishedUtc: new Date().toISOString(),
      elapsedSeconds: (performance.now() - started) / 1000, maxObservedInflight,
      stages: stages.map(stage => summarize(stage, stage.seconds))};
    if (environmentAbort) result.environmentInterruption = environmentAbort;
    result.passed = !environmentAbort && result.stages.every(s => s.passed);
    report.results.push(result); await save();
    console.log(`RESULT ${profile.name}: ${result.passed ? 'PASS' : 'FAIL'}`);
    if (environmentAbort) throw Object.assign(new Error('Capacity run aborted to protect host memory.'), {
      code: 'BENCHMARK_ENVIRONMENT_INTERRUPTED', details: environmentAbort});
  }
  if (observe) {
    const start = Date.now();
    const {stdout} = await command('docker', ['exec','minikube','date','-u','+%s.%N']);
    const end = Date.now();
    report.runtimeClockAfter = {utc: new Date(end).toISOString(), offsetSeconds: Number(stdout.trim())-(start+end)/2000,
      roundTripSeconds: (end-start)/1000};
    verifyClockDrift(report.runtimeClock.samples.at(-1), report.runtimeClockAfter);
  }
  report.completed = true;
} catch (error) {
  report.error = error.message;
  if (error.code === 'BENCHMARK_ENVIRONMENT_INTERRUPTED') report.environmentInterruption = error.details;
} finally {
  clearInterval(monitor);
  while (sampling) await new Promise(resolve => setTimeout(resolve, 50));
  await sample(); agent.destroy();
  await worker.terminate();
  report.finishedUtc = new Date().toISOString();
  report.passed = report.completed && report.results.length === profiles.length && report.results.every(r => r.passed);
  await save(); console.log(JSON.stringify({file, completed: report.completed, passed: report.passed}));
}
if (!report.passed) process.exitCode = 1;
