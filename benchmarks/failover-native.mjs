// Real process crashes under continuous read-only traffic. No generator retries.
import http from 'node:http';
import {Worker} from 'node:worker_threads';
import {performance} from 'node:perf_hooks';
import {setTimeout as delay} from 'node:timers/promises';
import {mkdir,writeFile,appendFile} from 'node:fs/promises';
const commandWorker=new Worker(new URL('./failover-command-worker.mjs',import.meta.url));
const pending=new Map();let commandId=0;
commandWorker.on('message',({id,result,error})=>{
  const callback=pending.get(id);if(!callback)return;pending.delete(id);
  if(error)callback.reject(new Error(error));else callback.resolve(result);
});
commandWorker.on('error',error=>{for(const callback of pending.values())callback.reject(error);pending.clear();});
const run=(command,args,options)=>new Promise((resolve,reject)=>{
  const id=++commandId;pending.set(id,{resolve,reject});commandWorker.postMessage({id,command,args,options});
});
const base='http://127.0.0.1:8090';
const rate=100, seconds=120, crashAfter=20;
// The generator must sustain the offered rate through the entire 10s request
// deadline. 200 in-flight requests would throttle the test after a 2s stall.
const maxInflight=rate*12;
const stamp=new Date().toISOString().replace(/[:.]/g,'-');
const summaryFile=`benchmarks/results/failover-${stamp}.json`;
const timelineFile=`benchmarks/results/failover-${stamp}-cluster.jsonl`;
await mkdir('benchmarks/results',{recursive:true});
const report={startedUtc:new Date().toISOString(),base,rate,seconds,crashAfter,
  fault:'Container-runtime abrupt termination of one ready application container; Kubernetes restarts that container',
  scope:'Read-only catalog API via existing HAProxy and gateway; active/active configuration unchanged',
  generatorRetries:0,generatorMaxInflight:maxInflight,requestDeadlineMs:10000,scenarios:[],timelineFile};
const kubectl=async args=>(await run('kubectl',['--context=minikube','--request-timeout=5s',...args],
  {timeout:9000,maxBuffer:2000000,windowsHide:true})).stdout;
const pods=async app=>JSON.parse(await kubectl(['-n','default','get','pods','-l',`app=${app}`,'-o','json'])).items;
const ready=p=>!p.metadata.deletionTimestamp&&p.status.conditions?.some(c=>c.type==='Ready'&&c.status==='True');
const restartCount=p=>p.status.containerStatuses?.reduce((n,c)=>n+c.restartCount,0)||0;
async function counters(app){
  const query=`sum by (pod) (http_server_requests_seconds_count{app="${app}",uri!~"/actuator.*",method="GET"})`;
  try{
    const data=JSON.parse(await kubectl(['-n','monitoring','exec','deployment/prometheus','--','wget','-qO-',
      'http://localhost:9090/api/v1/query?query='+encodeURIComponent(query)]));
    return Object.fromEntries((data.data?.result||[]).map(x=>[x.metric.pod,Number(x.value[1])]));
  }catch(error){return {error:error.message};}
}
function request(agent,index){
  const start=performance.now();
  const route=index%5===0?'/api/v1/products/paged?page=0&size=20&sort=id,asc':'/api/v1/products/1?fresh=true';
  return new Promise(resolve=>{
    let done=false,timer;
    const finish=(status,valid,error='',body='')=>{if(done)return;done=true;clearTimeout(timer);
      resolve({status,ok:status===200&&valid,ms:performance.now()-start,error,body});};
    const req=http.get(new URL(route,base),{agent},res=>{
      let body='';res.setEncoding('utf8');res.on('data',part=>{body+=part;if(body.length>2000000)req.destroy(new Error('Oversized body'));});
      res.on('end',()=>{let valid=false;try{const p=JSON.parse(body);valid=index%5===0?Array.isArray(p.content)&&p.content.length===20:p.id===1;}catch{}
        finish(res.statusCode,valid,'',res.statusCode===200?'':body.slice(0,400));});
      res.on('aborted',()=>finish(0,false,'aborted'));
      res.on('error',e=>finish(0,false,e.code||e.message));
    });
    timer=setTimeout(()=>req.destroy(new Error('10s deadline')),10000);
    req.on('error',e=>finish(0,false,e.code||e.message));
  });
}
const distribution=values=>{
  values.sort((a,b)=>a-b);const p=q=>values[Math.floor((values.length-1)*q)]||0;
  return {p50:p(.5),p95:p(.95),p99:p(.99),max:values.at(-1)||0};
};
await writeFile(summaryFile,JSON.stringify(report,null,2));
try{
  for(const app of ['product-service','api-gateway']){
    const initial=await pods(app), initialReady=initial.filter(ready);
    if(initialReady.length<2)throw new Error(`${app}: at least two ready replicas are required; nothing was crashed`);
    const result={app,startedUtc:new Date().toISOString(),initialReady:initialReady.map(p=>p.metadata.name),
      initialCounters:await counters(app),failed:0,dropped:0,dropReasons:{concurrency:0,scheduling:0},maxObservedInflight:0,
      requests:0,statuses:{},failureSamples:[],dropSamples:[],buckets:[]};
    report.scenarios.push(result);
    const agent=new http.Agent({keepAlive:true,maxSockets:maxInflight,maxFreeSockets:200});
    const warm=await request(agent,1);
    if(!warm.ok){agent.destroy();throw new Error(`API preflight failed: ${warm.status} ${warm.error}`);}
    let started;let issued=0,inflight=0,crashStarted=false,crashPromise=Promise.resolve(),sampling=false;
    const samples=[],bucketValues=new Map();
    let victim, originalRestarts, survivorNames;
    async function sample(){
      if(sampling)return;sampling=true;
      try{
        const current=await pods(app),elapsed=started===undefined?0:(performance.now()-started)/1000;
        const entries=current.map(p=>({name:p.metadata.name,uid:p.metadata.uid,ready:ready(p),restarts:restartCount(p),
          containerState:p.status.containerStatuses?.[0]?.state}));
        await appendFile(timelineFile,JSON.stringify({utc:new Date().toISOString(),app,elapsed,measuring:started!==undefined,requests:result.requests,
          failed:result.failed,dropped:result.dropped,pods:entries})+'\n');
        if(result.fault&&result.fault.success&&elapsed>=result.fault.atSeconds){
          const restored=current.find(p=>p.metadata.uid===result.fault.uid&&ready(p)&&restartCount(p)>originalRestarts);
          if(restored&&result.containerReadyAfterSeconds===undefined)result.containerReadyAfterSeconds=elapsed-result.fault.atSeconds;
          if(current.filter(ready).length>=initialReady.length&&result.readyCountRestoredAfterSeconds===undefined)
            result.readyCountRestoredAfterSeconds=elapsed-result.fault.atSeconds;
          if(survivorNames.some(name=>current.some(p=>p.metadata.name===name&&ready(p))))result.survivorObservedReady=true;
        }
      }catch(error){await appendFile(timelineFile,JSON.stringify({utc:new Date().toISOString(),app,error:error.message})+'\n');}
      finally{sampling=false;}
    }
    const monitor=setInterval(()=>void sample(),5000);
    try{
      // The initial API/filesystem observation is preparation, like the HTTP
      // preflight above. Starting the arrival clock before awaiting it invented
      // late arrivals before the generator's scheduling timer even existed.
      await sample();
      console.log(`START ${app}: ${rate} RPS, ${seconds}s, crash at ${crashAfter}s`);
      result.loadStartedUtc=new Date().toISOString();
      started=performance.now();
      await new Promise(resolve=>{
        const tick=setInterval(()=>{
          const elapsed=performance.now()-started;
          if(!crashStarted&&elapsed>=crashAfter*1000){
            crashStarted=true;
            crashPromise=(async()=>{
              const current=(await pods(app)).filter(ready);
              if(current.length<2)throw new Error('Fewer than two ready replicas immediately before crash; fault cancelled');
              const counts=await counters(app);result.beforeCrashCounters=counts;
              current.sort((a,b)=>(counts[b.metadata.name]||0)-(counts[a.metadata.name]||0));
              victim=current[0];originalRestarts=restartCount(victim);
              survivorNames=current.slice(1).map(p=>p.metadata.name);
              result.fault={pod:victim.metadata.name,uid:victim.metadata.uid,originalRestarts,
                survivors:survivorNames,atSeconds:(performance.now()-started)/1000,utc:new Date().toISOString(),success:false};
              const container=victim.status.containerStatuses.find(c=>c.ready);
              const match=container?.containerID?.match(/^(docker|containerd):\/\/([a-f0-9]{64})$/);
              if(!match)throw new Error('Unexpected container runtime or container ID; fault cancelled');
              result.fault.containerID=container.containerID;
              // Runtime termination bypasses in-container PID-1 signal protection,
              // application graceful shutdown and Kubernetes preStop hooks.
              const command=match[1]==='docker'?['docker','kill','--signal','KILL',match[2]]
                :['crictl','stop','--timeout=0',match[2]];
              result.fault.command=command[0]==='docker'?'Docker SIGKILL':'CRI stop with zero grace';
              await run('docker',['exec','minikube',...command],{timeout:9000,maxBuffer:10000,windowsHide:true});
              result.fault.success=true;
              console.log(`CRASH ${app}: ${victim.metadata.name} at ${result.fault.atSeconds.toFixed(2)}s`);
              await writeFile(summaryFile,JSON.stringify(report,null,2));
            })().catch(error=>{result.faultError=error.message;console.error(`FAULT ERROR ${app}: ${error.message}`);});
          }
          while(issued<rate*seconds&&issued*1000/rate<=elapsed){
            const i=issued++;
            const reason=inflight>=maxInflight?'concurrency':elapsed-i*1000/rate>200?'scheduling':null;
            if(reason){
              result.dropped++;result.dropReasons[reason]++;
              if(result.dropSamples.length<20)result.dropSamples.push({reason,elapsedMs:elapsed,
                scheduledMs:i*1000/rate,schedulingLagMs:elapsed-i*1000/rate,inflight});
              continue;
            }
            const at=(performance.now()-started)/1000;inflight++;
            result.maxObservedInflight=Math.max(result.maxObservedInflight,inflight);
            request(agent,i).then(r=>{
              inflight--;result.requests++;samples.push(r.ms);result.statuses[r.status]=(result.statuses[r.status]||0)+1;
              const bucket=Math.floor(at/5)*5;
              if(!bucketValues.has(bucket))bucketValues.set(bucket,{fromSeconds:bucket,requests:0,failed:0,values:[]});
              const b=bucketValues.get(bucket);b.requests++;b.values.push(r.ms);
              if(!r.ok){result.failed++;b.failed++;
                if(result.failureSamples.length<20)result.failureSamples.push({atSeconds:at,...r});}
            });
          }
          if(issued===rate*seconds&&inflight===0){clearInterval(tick);resolve();}
        },2);
      });
      await crashPromise;
    }finally{
      clearInterval(monitor);while(sampling)await delay(50);await sample();agent.destroy();
    }
    result.latencyMs=distribution(samples);
    result.buckets=[...bucketValues.values()].map(({values,...bucket})=>({...bucket,latencyMs:distribution(values)}));
    result.finalCounters=await counters(app);
    result.survivorRequestGrowth=Object.fromEntries((survivorNames||[]).map(name=>[name,
      typeof result.finalCounters[name]==='number'&&typeof result.beforeCrashCounters?.[name]==='number'
        ?result.finalCounters[name]-result.beforeCrashCounters[name]:null]));
    result.finalPods=(await pods(app)).map(p=>({name:p.metadata.name,uid:p.metadata.uid,ready:ready(p),restarts:restartCount(p)}));
    result.zeroClientFailures=result.failed===0&&result.dropped===0;
    result.recoveryObserved=!!result.fault?.success&&result.containerReadyAfterSeconds!==undefined&&result.survivorObservedReady===true;
    result.passed=result.zeroClientFailures&&result.recoveryObserved;
    await writeFile(summaryFile,JSON.stringify(report,null,2));
    console.log(`RESULT ${app}: requests=${result.requests} failed=${result.failed} dropped=${result.dropped} recovery=${result.containerReadyAfterSeconds}s p95=${result.latencyMs.p95.toFixed(2)}ms`);
    await kubectl(['rollout','status',`deployment/${app}`,'--timeout=120s']);
  }
}catch(error){report.error=error.message;console.error(error.message);}
report.finishedUtc=new Date().toISOString();
report.passed=report.scenarios.length===2&&report.scenarios.every(s=>s.passed)&&!report.error;
await writeFile(summaryFile,JSON.stringify(report,null,2));
const lines=['# Process crash and failover verification','',`Started: ${report.startedUtc}. Finished: ${report.finishedUtc}.`,
  '',`Outcome: **${report.passed?'PASSED zero-client-failure and container-recovery requirements':'FAILED or incomplete; inspect scenario evidence'}**.`,
  '',`Read-only catalog traffic: ${rate} requests/second for ${seconds} seconds per scenario; abrupt runtime termination after approximately ${crashAfter} seconds. The precise runtime command is recorded per scenario. No retries in the generator. Existing production GET retry policies remain enabled.`,
  '',`Generator capacity: ${maxInflight} in-flight requests, with the original 10-second request deadline and 200ms arrival lateness limit. Failed and missed requests still fail the test.`,
  '', '| Crashed application | Requests | Failures | Generator drops | p95 ms | p99 ms | Restarted container ready after s | Survivor observed ready |',
  '|---|---:|---:|---:|---:|---:|---:|---|'];
for(const s of report.scenarios)lines.push(`| ${s.app} | ${s.requests} | ${s.failed} | ${s.dropped} | ${s.latencyMs?.p95.toFixed(2)??'n/a'} | ${s.latencyMs?.p99.toFixed(2)??'n/a'} | ${s.containerReadyAfterSeconds?.toFixed(2)??'not observed'} | ${s.survivorObservedReady??false} |`);
lines.push('', 'Recovery is sampled every five seconds, so the observed time is an upper sampled bound. Runtime termination restarts the container in the same Pod; this is not node failure, whole-service failure, graceful pod deletion, or a passive standby test. HPA is unchanged and can add replicas; all observed pod identities/counts are retained in the cluster timeline.',
  '', 'Failure counts are end-to-end client outcomes after configured production retries, not a claim that no backend attempt failed. Failed and dropped requests remain failures. Latency is reported separately from the zero-failure/recovery requirement.',
  '',`Raw summary: ${summaryFile}. Timeline: ${timelineFile}. Five-second request buckets, failures, restart counts and per-pod counters are in the raw evidence.`);
if(report.error)lines.push('',`Run error: ${report.error}`);
await writeFile('benchmarks/FAILOVER_RESULTS.md',lines.join('\n')+'\n');
console.log(`Saved ${summaryFile} and benchmarks/FAILOVER_RESULTS.md`);
await commandWorker.terminate();
if(!report.passed)process.exitCode=1;
