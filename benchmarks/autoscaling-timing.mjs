// Sequential real REST workloads, with an observer outside the HTTP generator.
import {execFile,spawn} from 'node:child_process';
import {promisify} from 'node:util';
import {setTimeout as delay} from 'node:timers/promises';
import {mkdir,writeFile,appendFile,readFile} from 'node:fs/promises';
const run=promisify(execFile);
const stamp=new Date().toISOString().replace(/[:.]/g,'-');
const summaryFile=`benchmarks/results/autoscaling-${stamp}.json`;
const timelineFile=`benchmarks/results/autoscaling-${stamp}-cluster.jsonl`;
await mkdir('benchmarks/results',{recursive:true});
const allApps=['product-service','inventory-service','user-service','order-service','api-gateway'];
const report={startedUtc:new Date().toISOString(),policy:{min:2,max:5},
  sampleSeconds:5,scope:'Sequential deployment read workloads; no CPU stress injection or manual replica scaling',
  scenarios:[],timelineFile};
const apps=process.env.AUTOSCALING_SELECTED_APPS?process.env.AUTOSCALING_SELECTED_APPS.split(','):allApps;
if(apps.some(app=>!allApps.includes(app)))throw new Error('Unsupported application selection');
report.applications=apps;
const mapping={'product-service':'product','inventory-service':'inventory','user-service':'user-profile',
  'order-service':'order-history','api-gateway':'gateway'};
const kube=async args=>JSON.parse((await run('kubectl',['--context=minikube','--request-timeout=5s','-n','default',...args,'-o','json'],
  {timeout:9000,maxBuffer:3000000,windowsHide:true})).stdout);
const isReady=p=>!p.metadata.deletionTimestamp&&p.status.conditions?.some(c=>c.type==='Ready'&&c.status==='True');
async function state(app){
  const [deployment,hpa,pods]=await Promise.all([kube(['get','deployment',app]),kube(['get','hpa',app+'-hpa']),kube(['get','pods','-l',`app=${app}`])]);
  return {utc:new Date().toISOString(),app,desired:deployment.spec.replicas,ready:pods.items.filter(isReady).length,
    hpaDesired:hpa.status.desiredReplicas,min:hpa.spec.minReplicas,max:hpa.spec.maxReplicas,
    cpuPercent:hpa.status.currentMetrics?.[0]?.resource?.current?.averageUtilization,
    cpuTargetPercent:hpa.spec.metrics?.[0]?.resource?.target?.averageUtilization,
    conditions:hpa.status.conditions,pods:pods.items.map(p=>({name:p.metadata.name,uid:p.metadata.uid,
      created:p.metadata.creationTimestamp,ready:isReady(p),resources:p.spec.containers.map(c=>({name:c.name,resources:c.resources})),
      restarts:p.status.containerStatuses?.reduce((n,c)=>n+c.restartCount,0)||0}))};
}
async function baseline(){
  const deadline=Date.now()+180000;
  for(let attempt=0;Date.now()<deadline;attempt++){
    try {
      const body=await kube(['get','deployments']);
      if(allApps.every(app=>body.items.some(d=>d.metadata.name===app&&d.spec.replicas===2&&d.status.readyReplicas===2)))return true;
    } catch(error) {
      await appendFile(timelineFile,JSON.stringify({utc:new Date().toISOString(),phase:'baseline',error:error.message})+'\n');
    }
    if(attempt%6===0)console.log('Waiting for all applications to settle at two ready Pods');
    await delay(3000);
  }
  return false;
}
async function probe(app,rate){
  const initial=await state(app);
  report.policy.cpuTargetPercent=initial.cpuTargetPercent;
  if(initial.min!==2||initial.max!==(app==='product-service'||app==='api-gateway'?5:3))throw new Error(`Unexpected HPA bounds: ${app}`);
  const scenario={app,rate,seconds:120,initial,logFile:`benchmarks/results/autoscaling-${stamp}-${app}-${rate}.log`};
  try {
    scenario.hostMemory=JSON.parse((await run('powershell',['-NoProfile','-Command',
      'Get-CimInstance Win32_OperatingSystem | Select-Object FreePhysicalMemory,TotalVisibleMemorySize | ConvertTo-Json -Compress'],
      {timeout:9000,windowsHide:true})).stdout);
  } catch(error) { scenario.hostMemoryError=error.message; }
  report.scenarios.push(scenario);
  let childDone=false,sampling=false,lastState,buffer='',output='',sampleErrors=0;
  async function sample(){
    if(sampling)return;sampling=true;
    try{
      const s=await state(app);lastState=s;
      const elapsed=scenario.loadStart?(Date.parse(s.utc)-Date.parse(scenario.loadStart.utc))/1000:null;
      await appendFile(timelineFile,JSON.stringify({...s,rate,elapsedFromLoadSeconds:elapsed})+'\n');
      if(elapsed!==null&&elapsed>=0){
        if((s.desired>=3||s.hpaDesired>=3)&&scenario.thirdRequestedAfterSeconds===undefined){
          scenario.thirdRequestedAfterSeconds=elapsed;console.log(`SCALE REQUEST ${app}: ${elapsed.toFixed(2)}s`);
        }
        if(s.ready>=3&&scenario.thirdReadyAfterSeconds===undefined){
          scenario.thirdReadyAfterSeconds=elapsed;scenario.thirdReadyPods=s.pods.filter(p=>p.ready).map(p=>p.name);
          console.log(`THIRD READY ${app}: ${elapsed.toFixed(2)}s`);
        }
        scenario.maximumCpuPercent=Math.max(scenario.maximumCpuPercent||0,s.cpuPercent||0);
      }
    }catch(error){sampleErrors++;await appendFile(timelineFile,JSON.stringify({utc:new Date().toISOString(),app,rate,error:error.message})+'\n');}
    finally{sampling=false;}
  }
  console.log(`PREPARING ${app}: ${rate} RPS for 120s`);
  const child=spawn('powershell',['-NoProfile','-ExecutionPolicy','Bypass','-File','benchmarks/Run-ServiceSuite.ps1','-Rates',String(rate),'-Seconds','120','-Workloads',mapping[app]],
    {windowsHide:true,env:{...process.env,SUITE_AUTOSCALE_PROBE:'1'}});
  const capture=data=>{
    const text=data.toString();output+=text;buffer+=text;
    let end;while((end=buffer.indexOf('\n'))>=0){
      const line=buffer.slice(0,end).trim();buffer=buffer.slice(end+1);
      if(line.startsWith('AUTOSCALE_START ')){
        scenario.loadStart=JSON.parse(line.slice('AUTOSCALE_START '.length));
        console.log(`LOAD START ${app}: ${scenario.loadStart.utc}`);
      }
    }
  };
  child.stdout.on('data',capture);child.stderr.on('data',capture);
  const monitor=setInterval(()=>void sample(),5000);
  const exit=await new Promise((resolve,reject)=>{child.on('error',reject);child.on('close',resolve);});
  childDone=true;clearInterval(monitor);while(sampling)await delay(50);await sample();
  await writeFile(scenario.logFile,output);
  scenario.childExit=exit;scenario.sampleErrors=sampleErrors;scenario.final=lastState;
  scenario.fixtureCleaned=output.includes('Fixture cleaned');
  if(scenario.loadStart){
    const workload=JSON.parse(await readFile(scenario.loadStart.summaryFile,'utf8'));
    scenario.workload=workload.results.find(r=>r.name===mapping[app]);
    scenario.consistency=workload.consistency;
    scenario.source= scenario.loadStart.summaryFile;
  }
  scenario.scaledToThree=!!scenario.loadStart&&scenario.thirdReadyAfterSeconds!==undefined;
  await writeFile(summaryFile,JSON.stringify(report,null,2));
  console.log(`FINISHED ${app}: thirdReady=${scenario.thirdReadyAfterSeconds??'not observed'}s, failed=${scenario.workload?.failed??'unknown'}, dropped=${scenario.workload?.dropped??'unknown'}`);
  return scenario;
}
try{
  for(const app of apps){
    try { await readFile('benchmarks/results/stop-autoscaling-test'); throw new Error('Test stopped at workload boundary'); }
    catch(error) { if(error.code!=='ENOENT')throw error; }
    if(!await baseline())throw new Error('Two-ready-Pod baseline was not reached; no further load was started');
    const first=await probe(app,600);
    if(!first.loadStart||!first.fixtureCleaned||!first.consistency?.passed)throw new Error(`${app}: preparation or fixture cleanup failed; no further load started`);
    // More traffic is useful only if CPU did not request a third replica.
    // A requested but unready third Pod is a readiness/capacity issue instead.
    if(!first.scaledToThree&&first.thirdRequestedAfterSeconds===undefined&&first.loadStart){
      if(!await baseline())throw new Error('Baseline not reached before higher-load attempt');
      await probe(app,1200);
    }
  }
}catch(error){report.error=error.message;console.error(error.message);}
report.settledBackToTwo=await baseline().catch(()=>false);
report.finishedUtc=new Date().toISOString();
report.passed=apps.every(app=>report.scenarios.some(s=>s.app===app&&s.scaledToThree&&s.fixtureCleaned&&s.consistency?.passed))&&!report.error;
await writeFile(summaryFile,JSON.stringify(report,null,2));
const lines=['# Automatic third-Pod timing verification','',`Started: ${report.startedUtc}. Finished: ${report.finishedUtc}.`,
  '',`Scaling outcome: **${report.passed?`ALL ${apps.length} REQUESTED APPLICATIONS REACHED THREE READY PODS`:'NOT ALL APPLICATIONS VERIFIED'}**.`,
  '', 'Each application starts with two ready replicas. Real REST load runs sequentially for 120 seconds at 600 requests/second. A 1200 RPS retry is used only if the first workload never requested a third Pod. HPA remains enabled; no manual scaling or synthetic CPU stress is used. Product and gateway may scale to five replicas; other applications may scale to three. User/order workloads use isolated authenticated fixtures.',
  '', '| Application | Offered RPS | Third requested after s | Third ready after s | Max observed CPU/request | Requests | HTTP failures | Generator drops | Load p95 ms |',
  '|---|---:|---:|---:|---:|---:|---:|---:|---:|'];
for(const s of report.scenarios)lines.push(`| ${s.app} | ${s.rate} | ${s.thirdRequestedAfterSeconds?.toFixed(2)??'not observed'} | ${s.thirdReadyAfterSeconds?.toFixed(2)??'not observed'} | ${s.maximumCpuPercent??'unknown'}% | ${s.workload?.requests??'n/a'} | ${s.workload?.failed??'n/a'} | ${s.workload?.dropped??'n/a'} | ${s.workload?.latencyMs.p95.toFixed(2)??'n/a'} |`);
lines.push('',`Returned to two ready replicas on every application after the load: ${report.settledBackToTwo}.`,
  '', 'Timings are sampled approximately every five seconds from the emitted load-start timestamp; they are first observations, not exact internal controller timestamps. CPU percentages are relative to each Pod request (250m), not the whole node. A requested replica is not ready capacity. Scaling success does not imply latency/error thresholds passed; failed and dropped requests remain visible above.',
  '', 'This sequential test does not establish capacity for all fifteen application Pods under simultaneous peak load. Fixtures and temporary direct-service routes are cleaned by the service-suite wrapper.',
  '',`Raw summary: ${summaryFile}. Timeline: ${timelineFile}. Individual load results and logs are referenced in the raw summary.`);
if(report.error)lines.push('',`Run error: ${report.error}`);
await writeFile('benchmarks/AUTOSCALING_TIMINGS.md',lines.join('\n')+'\n');
console.log('Saved benchmarks/AUTOSCALING_TIMINGS.md');
if(!report.passed)process.exitCode=1;
