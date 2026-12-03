// Query existing scrapes after load; avoid running resource queries on the HTTP timer.
import {execFile} from 'node:child_process';
import {promisify} from 'node:util';
import {readFile, writeFile} from 'node:fs/promises';
import {resolve, relative, isAbsolute} from 'node:path';
const input = resolve(process.argv[2] || '');
const child = relative(resolve('benchmarks/results'), input);
if (child.startsWith('..') || isAbsolute(child) || !input.endsWith('.json')) throw new Error('A saved benchmark result is required');
const load = JSON.parse((await readFile(input,'utf8')).replace(/^\uFEFF/,''));
if (load.mode !== 'microservices' || !load.finishedUtc) throw new Error('Finished microservices run required for this collector');
const run = promisify(execFile);
const pods = 'pod=~".*-service-.*|api-gateway-.*|mysql-0|redis-.*"';
const apps = 'app=~"product-service|inventory-service|user-service|order-service|api-gateway"';
const queries = {
  // Instant selectors can retain a deleted Pod's last scrape for five minutes.
  // Require a recent sample so a rollout does not inflate application RAM.
  workingSet: `sum by (pod,container) (last_over_time(container_memory_working_set_bytes{job="kubelet-resource",namespace="default",container!="",container!="POD",${pods}}[30s]))`,
  cpuCores: `sum by (pod,container) (rate(container_cpu_usage_seconds_total{job="kubelet-resource",namespace="default",container!="",container!="POD",${pods}}[30s]))`,
  // cAdvisor omits the `container` label for the throttled CFS counters on
  // this Minikube runtime; filtering on it silently removes MySQL and Redis.
  cpuThrottling: `sum by (pod) (rate(container_cpu_cfs_throttled_seconds_total{job="kubelet-cadvisor",namespace="default",${pods}}[30s]))`,
  heapUsed: `sum by (pod,app) (jvm_memory_used_bytes{${apps},area="heap"})`,
  heapMax: `sum by (pod,app) (jvm_memory_max_bytes{${apps},area="heap"} > 0)`,
  gcPauseMax: `jvm_gc_pause_seconds_max{${apps}}`,
  sqlPending: `hikaricp_connections_pending{${apps}}`
};
const result = {sourceFile: relative(process.cwd(),input), collectedUtc: new Date().toISOString(),
  start: load.startedUtc, end: load.finishedUtc, stepSeconds: 15,
  note: 'Observed 15-second query steps; not an exact instantaneous peak. Working-set samples must be at most 30 seconds old to exclude deleted-Pod lookback artifacts. Application RAM is total working set, distinct from Java heap.',
  queries: {}, errors: [], profiles: []};
for (const [name, query] of Object.entries(queries)) {
  try {
    const url = 'http://localhost:9090/api/v1/query_range?' + new URLSearchParams({query,
      start: load.startedUtc, end: load.finishedUtc, step:'15s'});
    const {stdout} = await run('kubectl',['--context=minikube','--request-timeout=15s','-n','monitoring',
      'exec','deployment/prometheus','--','wget','-qO-',url],{timeout:25000,windowsHide:true,maxBuffer:12000000});
    const response = JSON.parse(stdout);
    if (response.status !== 'success') throw new Error('Prometheus query rejected');
    result.queries[name] = response.data.result;
    if (!response.data.result.length) result.errors.push(`${name}: no samples`);
  } catch (error) {result.errors.push(`${name}: ${error.message}`); result.queries[name] = [];}
}
const appName = pod => ['product-service','inventory-service','user-service','order-service','api-gateway','mysql','redis']
  .find(app => pod === `${app}-0` || pod.startsWith(app+'-')) || 'other';
function aggregate(series,start,end) {
  const totals = new Map(), perPod = new Map();
  for (const row of series) for (const [time, text] of row.values) {
    if (time < start || time > end || !Number.isFinite(Number(text))) continue;
    const value = Number(text), app = appName(row.metric.pod || '');
    const key = `${time}|${app}`;
    totals.set(key,(totals.get(key)||0)+value);
    const id = row.metric.pod;
    perPod.set(id,{pod:id,app,peak:Math.max(perPod.get(id)?.peak||0,value)});
  }
  const timeline = new Map();
  for (const [key,value] of totals) {
    const [time,app] = key.split('|');
    if (!timeline.has(Number(time))) timeline.set(Number(time),{timestamp:Number(time)});
    timeline.get(Number(time))[app] = value;
  }
  return {timeline:[...timeline.values()].sort((a,b)=>a.timestamp-b.timestamp), perPod:[...perPod.values()]};
}
for (const profile of load.results) {
  const start = Date.parse(profile.startedUtc)/1000, end = Date.parse(profile.finishedUtc)/1000;
  const memory = aggregate(result.queries.workingSet,start,end);
  const cpu = aggregate(result.queries.cpuCores,start,end);
  const throttling = aggregate(result.queries.cpuThrottling,start,end);
  const applicationNames = ['product-service','inventory-service','user-service','order-service','api-gateway'];
  const ramTimeline = memory.timeline.map(point => ({...point,
    applicationBytes: applicationNames.every(app=>Number.isFinite(point[app]))
      ? applicationNames.reduce((sum,app)=>sum+point[app],0) : null}));
  const completeSamples=ramTimeline.filter(p=>Number.isFinite(p.applicationBytes));
  result.profiles.push({name:profile.name,
    sampledPeakApplicationMiB: completeSamples.length ? Math.max(...completeSamples.map(p=>p.applicationBytes))/1048576 : null,
    sampledPeakPerPodMiB: memory.perPod.map(p=>({...p,peakMiB:p.peak/1048576})),
    memoryTimeline:ramTimeline,cpuTimeline:cpu.timeline,throttlingTimeline:throttling.timeline});
}
try {
  const rows = (await readFile(load.observer.timelineFile,'utf8')).trim().split('\n').filter(Boolean).map(line=>JSON.parse(line));
  result.observerErrors = rows.filter(row=>row.error).map(row=>({utc:row.utc,error:row.error}));
  const cutoff = Date.parse(load.startedUtc);
  const oom = rows.flatMap(row=>(row.pods||[]).flatMap(p=>(p.containers||[]).flatMap(c=>{
    return [c.lastState?.terminated,c.state?.terminated].filter(term=>
      term?.reason === 'OOMKilled' && Date.parse(term.finishedAt)>=cutoff).map(term=>({pod:p.name,utc:term.finishedAt}));
  })));
  result.newOomTerminations=[...new Map(oom.map(event=>[event.pod+'|'+event.utc,event])).values()];
  result.readyTimeline = rows.filter(r=>r.deployments).map(r=>({utc:r.utc,profile:r.profile,measuring:r.measuring,
    applications:r.deployments.map(d=>({name:d.name,desired:d.desired,ready:d.ready}))}));
} catch (error) {result.errors.push(`Kubernetes timeline: ${error.message}`);}
try {
  const {stdout}=await run('kubectl',['--context=minikube','--request-timeout=15s','-n','default',
    'get','deployments,statefulsets,events','-o','json'],{timeout:20000,windowsHide:true,maxBuffer:6000000});
  const items=JSON.parse(stdout).items;
  result.runtimeResources=items.filter(d=>['Deployment','StatefulSet'].includes(d.kind)&&['product-service','inventory-service','user-service',
    'order-service','api-gateway','mysql','redis'].includes(d.metadata.name)).map(d=>({
      kind:d.kind,name:d.metadata.name,containers:d.spec.template.spec.containers.map(c=>({
        name:c.name,image:c.image,resources:c.resources,
        jvmOptions:(c.env||[]).find(e=>e.name==='JDK_JAVA_OPTIONS')?.value,
        poolSettings:(c.env||[]).filter(e=>['DB_POOL_MAX','DB_POOL_MIN','DB_POOL_TIMEOUT_MS','HTTP_THREADS_MAX'].includes(e.name))
          .map(e=>({name:e.name,value:e.value}))}))}));
  result.oomEvents=items.filter(e=>e.kind==='Event'&&/OOM|OutOfmemory/i.test(e.reason||'')&&
    Date.parse(e.lastTimestamp||e.eventTime||e.metadata.creationTimestamp)>=Date.parse(load.startedUtc))
    .map(e=>({reason:e.reason,message:e.message,utc:e.lastTimestamp||e.eventTime,involvedObject:e.involvedObject.name}));
} catch(error){result.errors.push(`Runtime budgets: ${error.message}`);}
result.memoryVerified = result.queries.workingSet.length > 0 && result.queries.heapUsed.length > 0;
result.verified = result.memoryVerified && result.errors.length === 0;
const file = input.replace(/\.json$/, '-resources.json');
await writeFile(file,JSON.stringify(result,null,2));
console.log(JSON.stringify({file,verified:result.verified,memoryVerified:result.memoryVerified,errors:result.errors,
  peaks:result.profiles.map(p=>({name:p.name,applicationMiB:p.sampledPeakApplicationMiB}))}));
if (!result.verified) process.exitCode = 1;
