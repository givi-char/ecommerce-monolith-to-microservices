// Low-rate external sampler: cumulative PSI counters include stalls between samples.
import {execFile} from 'node:child_process';
import {promisify} from 'node:util';
import {appendFile,mkdir,stat} from 'node:fs/promises';
import {setTimeout as delay} from 'node:timers/promises';
const run=promisify(execFile);
await mkdir('benchmarks/results',{recursive:true});
const stamp=new Date().toISOString().replace(/[:.]/g,'-');
const output=`benchmarks/results/resources-${stamp}.jsonl`;
const stop='benchmarks/results/stop-resource-watch';
console.log(JSON.stringify({output,stop}));
const end=Date.now()+Number(process.env.WATCH_SECONDS||1800)*1000;
do {
  const record={utc:new Date().toISOString()};
  for(const [name,path] of Object.entries({memoryPsi:'/proc/pressure/memory',cpuPsi:'/proc/pressure/cpu',memoryBytes:'/sys/fs/cgroup/memory.current'})){
    try{record[name]=(await run('docker',['exec','minikube','cat',path],{timeout:5000})).stdout.trim();}
    catch(e){record[`${name}Error`]=e.killed?'sampler timeout':e.message;}
  }
  await appendFile(output,JSON.stringify(record)+'\n');
  if(await stat(stop).then(()=>true,()=>false))break;
  await delay(15000);
}while(Date.now()<end);
console.log('Saved '+output);
