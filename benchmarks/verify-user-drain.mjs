// Observe a separate order-history run, then gracefully replace one user Pod.
// No HTTP generator retries, forced termination or fixture writes are added.
import {execFile} from 'node:child_process';
import {promisify} from 'node:util';
import {readFile, writeFile} from 'node:fs/promises';
import {resolve, relative, isAbsolute} from 'node:path';
import {performance} from 'node:perf_hooks';
import {setTimeout as delay} from 'node:timers/promises';
const run = promisify(execFile);
const results = resolve('benchmarks/results');
function resultPath(input, extension) {
  if (!input) throw new Error('A benchmark result path is required');
  const path = resolve(input), child = relative(results, path);
  if (child.startsWith('..') || isAbsolute(child) || !path.endsWith(extension))
    throw new Error('Drain evidence must stay in benchmarks/results');
  return path;
}
const log = resultPath(process.argv[2], '.log');
const evidence = resultPath(process.argv[3], '.json');
const report = {startedUtc: new Date().toISOString(), application: 'user-service',
  fault: 'Graceful deletion of one ready Pod only after at least three are ready',
  loadLog: relative(process.cwd(), log), completed: false, snapshots: []};
const save = () => writeFile(evidence, JSON.stringify(report, null, 2));
const kubectl = async args => (await run('kubectl', ['--context=minikube',
  '--request-timeout=8s', '-n', 'default', ...args],
  {timeout: 12000, windowsHide: true, maxBuffer: 2000000})).stdout;
const ready = pod => !pod.metadata.deletionTimestamp && pod.status.conditions?.some(
  c => c.type === 'Ready' && c.status === 'True');
async function pods() {
  const items = JSON.parse(await kubectl(['get', 'pods', '-l', 'app=user-service', '-o', 'json'])).items;
  report.snapshots.push({utc: new Date().toISOString(), pods: items.map(p => ({
    name: p.metadata.name, uid: p.metadata.uid, created: p.metadata.creationTimestamp,
    ready: ready(p), deleting: !!p.metadata.deletionTimestamp,
    restarts: p.status.containerStatuses?.reduce((sum, c) => sum + c.restartCount, 0) || 0}))});
  await save();
  return items;
}
try {
  await save();
  const startDeadline = performance.now() + 120000;
  while (true) {
    const text = (await readFile(log, 'utf8')).replaceAll('\0', '');
    const match = text.match(/(\d{4}-\d\d-\d\dT[\d:.]+Z) START order-history 300 RPS 120s/);
    if (match) {
      const age = Date.now() - Date.parse(match[1]);
      if (!Number.isFinite(age) || age < 0 || age > 10000)
        throw new Error('Load start is stale or invalid; no Pod was deleted');
      report.loadStartedUtc = match[1];
      break;
    }
    if (performance.now() > startDeadline) throw new Error('Expected order load did not start; no Pod was deleted');
    await delay(2000);
  }
  // Keep the first part of the load fault-free and allow normal HPA expansion.
  await delay(30000);
  let candidates;
  const scaleDeadline = performance.now() + 30000;
  do {
    candidates = (await pods()).filter(ready);
    if (candidates.length >= 3) break;
    if (performance.now() > scaleDeadline) throw new Error('Three ready user Pods were not observed; no Pod was deleted');
    await delay(3000);
  } while (true);
  const victim = candidates.sort((a, b) => a.metadata.creationTimestamp.localeCompare(b.metadata.creationTimestamp))[0];
  if (Date.now() - Date.parse(report.loadStartedUtc) > 90000)
    throw new Error('Too little verified load time remains; no Pod was deleted');
  report.victim = {name: victim.metadata.name, uid: victim.metadata.uid};
  report.requestedUtc = new Date().toISOString();
  const deletedAt = performance.now();
  // Deployment terminationGracePeriod/preStop settings remain in force.
  await kubectl(['delete', 'pod', victim.metadata.name, '--wait=false']);
  report.deletionAccepted = true;
  await save();
  const recoveryDeadline = performance.now() + 90000;
  while (true) {
    const current = await pods();
    if (current.filter(ready).length >= 3 && !current.some(p => p.metadata.uid === victim.metadata.uid)) {
      report.recoveredAfterSeconds = (performance.now() - deletedAt) / 1000;
      report.completed = true;
      break;
    }
    if (performance.now() > recoveryDeadline) throw new Error('Ready replica count did not recover within 90 seconds');
    await delay(3000);
  }
} catch (error) {
  report.error = error.message;
  process.exitCode = 1;
} finally {
  report.finishedUtc = new Date().toISOString();
  await save();
}
