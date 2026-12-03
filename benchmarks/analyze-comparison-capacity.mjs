import {readFile,writeFile} from 'node:fs/promises';
import {resolve,relative,isAbsolute} from 'node:path';
const input=resolve(process.argv[2]||'');
const child=relative(resolve('benchmarks/results'),input);
if(child.startsWith('..')||isAbsolute(child)||!input.endsWith('.json'))throw new Error('Saved capacity evidence required');
const load=JSON.parse((await readFile(input,'utf8')).replace(/^\uFEFF/,''));
const resourceFile=input.replace(/\.json$/,'-resources.json');
const resources=JSON.parse((await readFile(resourceFile,'utf8')).replace(/^\uFEFF/,''));
const n=x=>x==null?'not available':new Intl.NumberFormat('en',{maximumFractionDigits:2}).format(x);
const sum=(rows,key)=>rows.reduce((s,r)=>s+r[key],0);
const stages=load.results.flatMap(p=>p.stages.map(s=>({...s,profile:p.name})));
function maximum(name,app){
  const values=(resources.queries[name]||[]).filter(row=>app===undefined||
    (row.metric.app||row.metric.application||row.metric.pod||'').startsWith(app))
    .flatMap(row=>row.values.map(([,value])=>Number(value))).filter(Number.isFinite);
  return values.length?Math.max(...values):null;
}
const lines=['# Broader capacity and RAM experiments','',
  `Source: \`${relative(process.cwd(),input)}\`. Started: ${load.startedUtc}. Finished: ${load.finishedUtc}.`,
  `Resources: \`${relative(process.cwd(),resourceFile)}\`. Plan SHA256: \`${load.planSha256}\`.`,
  '',`Execution completed: **${load.completed}**. All workload criteria passed: **${load.passed}**.`,
  `Observed requests: ${sum(stages,'requests')}; failed: ${sum(stages,'failed')}; generator drops: ${sum(stages,'dropped')}; planned: ${sum(stages,'planned')}.`,
  '', 'These are deployment results through the public ingress. The generator never retries. Every stage requires zero HTTP/body failures, zero dropped arrivals and p95 below 1000ms.',
  '', '## Request outcomes','',
  '| Profile | Stage | Offered RPS | Seconds | Page size | Planned | Sent | Failed | Dropped | p95 ms | p99 ms | Maximum ms | Passed |',
  '|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|'];
for(const s of stages)lines.push(`| ${s.profile} | ${s.name} | ${s.offeredRps} | ${s.seconds} | ${s.pageSize} | ${s.planned} | ${s.requests} | ${s.failed} | ${s.dropped} | ${n(s.latencyMs.p95)} | ${n(s.latencyMs.p99)} | ${n(s.latencyMs.max)} | ${s.passed} |`);
lines.push('','## Memory and runtime observations','',
  `Memory history available: **${resources.memoryVerified}**. All collected metric checks: **${resources.verified}**.`,
  'Working-set samples are fifteen seconds apart. Application totals sum concurrent Pod samples; these are observed peaks, not exact instantaneous maxima. Java heap is a separate measure.',
  '', '| Profile | Observed peak total application RAM, MiB | Highest application Pod working set, MiB |',
  '|---|---:|---:|');
for(const p of resources.profiles){
  const pod=p.sampledPeakPerPodMiB.filter(row=>!['mysql','redis','other'].includes(row.app));
  lines.push(`| ${p.name} | ${n(p.sampledPeakApplicationMiB)} | ${n(pod.length?Math.max(...pod.map(r=>r.peakMiB)):null)} |`);
}
const db=resources.runtimeResources?.find(d=>d.name==='mysql')?.containers[0]?.resources;
lines.push('',`Runtime MySQL resource policy: \`${JSON.stringify(db||null)}\`.`,
  `Largest observed MySQL CPU rate: ${n(maximum('cpuCores','mysql'))} cores. Largest reported MySQL throttling rate: ${n(maximum('cpuThrottling','mysql'))} throttled seconds/second.`,
  `Largest observed product SQL-pool pending count: ${n(maximum('sqlPending','product-service'))}. Largest reported product GC pause window: ${n(maximum('gcPauseMax','product-service')==null?null:maximum('gcPauseMax','product-service')*1000)}ms.`,
  `Largest product heap-used sample: ${n(maximum('heapUsed','product-service')==null?null:maximum('heapUsed','product-service')/1048576)}MiB; reported heap maximum: ${n(maximum('heapMax','product-service')==null?null:maximum('heapMax','product-service')/1048576)}MiB.`,
  `New OOM terminations observed in five-second snapshots: ${(resources.newOomTerminations||[]).length}; matching OOM events: ${(resources.oomEvents||[]).length}. Earlier deliberate SIGKILL restarts do not count as new memory failures.`);
if(resources.errors.length)lines.push('',`Unavailable/incomplete resource evidence: ${resources.errors.join('; ')}.`);
const appNames=['product-service','inventory-service','user-service','order-service','api-gateway'];
lines.push('','## Replica observations','','| Application | Lowest ready | Highest ready | Highest desired |','|---|---:|---:|---:|');
for(const app of appNames){
  const observations=(resources.readyTimeline||[]).flatMap(t=>t.applications.filter(a=>a.name===app));
  if(observations.length)lines.push(`| ${app} | ${Math.min(...observations.map(o=>o.ready))} | ${Math.max(...observations.map(o=>o.ready))} | ${Math.max(...observations.map(o=>o.desired))} |`);
}
lines.push('','## Interpretation and reuse','',
  'The broader catalog rotates pages over the entire 15,000-product dataset, including deep offsets. The earlier successful twelve-stage suite repeatedly requested five cacheable page indices. Those are different workloads. Failed broader stages do not erase the earlier result, and the earlier result does not establish capacity for these stages.',
  'This experiment records overload and recovery rather than changing application limits mid-run. RAM pressure, SQL-pool waiting, CPU saturation/throttling and GC must be considered together; request timeouts alone do not establish a RAM shortage. Exact query costs require query-plan/slow-query analysis before assigning a single root cause.',
  'Mixed catalog means 80% detail reads and 20% page reads. Registration/login/checkout and browser assets are not part of these new profiles; earlier functional/write checks remain separate.',
  'A monolith adapter and the same profile plan are ready, but no monolith load result or equal-resource verification was performed here. Do not claim architectural superiority from these microservice-only measurements. Follow [the comparison protocol](COMPARISON_PROTOCOL.md) for matched CPU/RAM/data/cache/retry/preparation conditions and repeated runs.',
  '');
await writeFile('benchmarks/CAPACITY_RESULTS_2026_11_30.md',lines.join('\n'));
console.log(JSON.stringify({report:'benchmarks/CAPACITY_RESULTS_2026_11_30.md',completed:load.completed,passed:load.passed,
  requests:sum(stages,'requests'),failed:sum(stages,'failed'),dropped:sum(stages,'dropped'),memoryVerified:resources.memoryVerified}));
