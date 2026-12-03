import {readFile,readdir} from 'node:fs/promises';
let file=process.argv[2];
if(!file){const names=(await readdir('benchmarks/results')).filter(n=>/^runtime-.*-diagnostics.json$/.test(n)).sort();file='benchmarks/results/'+names.at(-1);}
const samples=JSON.parse(await readFile(file,'utf8'));
function groups(sample){
  const values=new Map();
  for(const match of (sample.cgroups||'').matchAll(/FILE ([^\n]+)\n([\s\S]*?)(?=FILE |$)/g))values.set(match[1],match[2]);
  return values;
}
const first=samples.find(s=>s.cgroups),last=samples.findLast(s=>s.cgroups);
if(!first||!last)throw new Error('No cgroup observations');
const before=groups(first),after=groups(last);
const elapsed=(Date.parse(last.utc)-Date.parse(first.utc))/1000;
const counters=text=>Object.fromEntries([...text.matchAll(/^(\w+) (\d+)$/gm)].map(m=>[m[1],Number(m[2])]));
const pods=new Map(samples.flatMap(s=>(s.pods||[]).map(p=>[p.uid,p])));
const result=[];
for(const [path,body] of after){
  if(!path.endsWith('/cpu.stat'))continue;
  const pod=[...pods.values()].find(p=>path.includes(p.uid.replaceAll('-','_'))||path.includes(p.uid));
  if(!pod||!before.has(path))continue;
  const a=counters(before.get(path)),b=counters(body);
  const periods=b.nr_periods-a.nr_periods,throttled=b.nr_throttled-a.nr_throttled;
  const dir=path.slice(0,-'cpu.stat'.length);
  result.push({pod:pod.name,group:dir.split('/').at(-2),cpuLimit:after.get(dir+'cpu.max')?.trim(),
    meanCores:(b.usage_usec-a.usage_usec)/elapsed/1e6,throttledPeriodFraction:periods?throttled/periods:0,
    throttledSeconds:(b.throttled_usec-a.throttled_usec)/1e6,memoryEvents:after.get(dir+'memory.events')?.trim(),memoryPressure:after.get(dir+'memory.pressure')?.trim()});
}
result.sort((a,b)=>b.throttledSeconds-a.throttledSeconds);
console.log(JSON.stringify({file,first:first.utc,last:last.utc,elapsed,minimumHostFreeMiB:Math.min(...samples.filter(s=>s.hostMemory).map(s=>s.hostMemory.freeBytes))/1048576,
  groups:result.filter(r=>r.meanCores>.01||r.throttledSeconds>0)},null,2));
console.log('LAST_OBSERVATIONS '+JSON.stringify(samples.slice(-3).map(s=>({utc:s.utc,database:s.database,pressure:s.pressure,error:s.error}))));
