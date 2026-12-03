import {readFile} from 'node:fs/promises';
const [file,start,end]=process.argv.slice(2);
const source=JSON.parse((await readFile(file,'utf8')).replace(/^\uFEFF/,''));
const events=source.recording.events.filter(e=>e.type==='jdk.ExecutionSample' &&
  (!start||Date.parse(e.values.startTime)>=Date.parse(start)) &&
  (!end||Date.parse(e.values.startTime)<=Date.parse(end)));
const inclusive=new Map(),leaf=new Map(),buckets=new Map();
for(const e of events){
  const frames=(e.values.stackTrace?.frames||[]).map(f=>f.method.type.name.replaceAll('/','.')+'.'+f.method.name);
  for(const method of new Set(frames))inclusive.set(method,(inclusive.get(method)||0)+1);
  if(frames.length)leaf.set(frames[0],(leaf.get(frames[0])||0)+1);
  const minute=e.values.startTime.slice(0,16);
  buckets.set(minute,(buckets.get(minute)||0)+1);
}
const top=map=>[...map].sort((a,b)=>b[1]-a[1]).slice(0,30)
  .map(([method,count])=>({method,count,percent:Math.round(count/events.length*10000)/100}));
console.log(JSON.stringify({file,start,end,samples:events.length,
  note:'Execution samples, not a CPU-time census; inclusive methods overlap. Native waiting samples excluded.',
  timeBuckets:Object.fromEntries(buckets),inclusive:top(inclusive),leaf:top(leaf)},null,2));
