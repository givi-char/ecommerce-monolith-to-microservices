// Sequential, independently addressed service workloads. No credentials in results.
import http from 'node:http';
import {performance} from 'node:perf_hooks';
import {setTimeout as delay} from 'node:timers/promises';
import {mkdir, writeFile, readFile} from 'node:fs/promises';
import {execFileSync,execFile} from 'node:child_process';
import {promisify} from 'node:util';
import {randomBytes,randomUUID} from 'node:crypto';
import {freemem,totalmem} from 'node:os';
import {TimingContinuity} from './timing-continuity.mjs';
import {WorkloadWindows} from './workload-windows.mjs';
import {verifyClockDrift} from './clock-calibration.mjs';

const ports={product:18081,inventory:18082,user:18083,order:18084,gateway:18090};
const agent=new http.Agent({keepAlive:true,maxSockets:1000,maxFreeSockets:100});
const startedUtc=new Date().toISOString();
const stamp=startedUtc.replace(/[:.]/g,'-');
const folder='benchmarks/results';
await mkdir(folder,{recursive:true});
const results=[]; const users=[]; const faultChecks={}; const outcome={}; let product, orderId, token, admin, adminToken, ambiguousWrites=false;
let previousStageClock;
const password=`Test!${randomBytes(6).toString('hex')}A1`;
// Observe lock owners and wait durations without recording SQL text, credentials
// or customer data. One bounded query at a time avoids observer backlogs.
let stopDiagnostics=false;
const diagnosticSnapshots=[];
const diagnosticFile=`${folder}/runtime-${stamp}-diagnostics.json`;
if(process.env.SUITE_DIAGNOSTICS==='1')outcome.diagnosticFile=diagnosticFile;
const diagnosticLoop=process.env.SUITE_DIAGNOSTICS==='1'?(async()=>{
  const run=promisify(execFile);
  const sql="SELECT 'transaction',trx_mysql_thread_id,trx_state,TIMESTAMPDIFF(SECOND,trx_started,NOW()),trx_rows_locked,trx_rows_modified FROM information_schema.innodb_trx; SELECT 'wait',REQUESTING_THREAD_ID,BLOCKING_THREAD_ID FROM performance_schema.data_lock_waits; SELECT 'lock',THREAD_ID,OBJECT_NAME,INDEX_NAME,LOCK_TYPE,LOCK_MODE,LOCK_STATUS FROM performance_schema.data_locks WHERE LOCK_STATUS='WAITING'; SELECT 'connection',USER,COMMAND,TIME,STATE FROM information_schema.processlist WHERE COMMAND<>'Sleep' AND ID<>CONNECTION_ID();";
  while(!stopDiagnostics){
    const snapshot={utc:new Date().toISOString(),hostMemory:{freeBytes:freemem(),totalBytes:totalmem()}};
    try {
      const quotedSql="'"+sql.replaceAll("'","'\\''")+"'";
      const {stdout}=await run('kubectl',['--context=minikube','--request-timeout=8s','-n','default','exec','mysql-0','--','sh','-c','MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B -e '+quotedSql],{timeout:12000,windowsHide:true,maxBuffer:1024*1024});
      snapshot.database=stdout;
      const pressure=await run('docker',['exec','minikube','sh','-c','cat /proc/pressure/memory; cat /proc/pressure/cpu; cat /proc/pressure/io'],{timeout:8000,windowsHide:true});
      snapshot.pressure=pressure.stdout;
      const groups=await run('docker',['exec','minikube','sh','-c',
        'for p in /sys/fs/cgroup /sys/fs/cgroup/kubepods.slice/kubepods-burstable.slice/kubepods-burstable-pod*.slice /sys/fs/cgroup/kubepods/burstable/pod*; do [ -d "$p" ] || continue; for d in "$p" "$p"/*; do [ -d "$d" ] || continue; for n in cpu.max cpu.stat memory.current memory.stat memory.swap.current memory.events memory.pressure; do f="$d/$n"; [ -f "$f" ] || continue; printf "FILE %s\\n" "$f"; while IFS= read -r line; do printf "%s\\n" "$line"; done < "$f"; done; done; done'],
        {timeout:8000,windowsHide:true,maxBuffer:2*1024*1024});
      snapshot.cgroups=groups.stdout;
      const pods=await run('kubectl',['--context=minikube','--request-timeout=8s','-n','default','get','pods','-o','json'],{timeout:10000,windowsHide:true,maxBuffer:3*1024*1024});
      snapshot.pods=JSON.parse(pods.stdout).items.map(p=>({name:p.metadata.name,uid:p.metadata.uid,created:p.metadata.creationTimestamp,
        deleting:!!p.metadata.deletionTimestamp,phase:p.status.phase,reason:p.status.reason,
        ready:p.status.conditions?.some(c=>c.type==='Ready'&&c.status==='True'),
        containers:p.status.containerStatuses?.map(c=>({name:c.name,restarts:c.restartCount,ready:c.ready,
          state:Object.keys(c.state||{})[0],reason:c.state?.terminated?.reason,exitCode:c.state?.terminated?.exitCode,
          lastReason:c.lastState?.terminated?.reason,lastExitCode:c.lastState?.terminated?.exitCode}))}));
      const proxy=await run('docker',['inspect','ecommerce-benchmark-direct','--format','{{json .State}}'],{timeout:8000,windowsHide:true,maxBuffer:1024*1024});
      snapshot.proxyState=JSON.parse(proxy.stdout);
      const proxyGroups=await run('docker',['exec','ecommerce-benchmark-direct','sh','-c',
        'for f in /sys/fs/cgroup/cpu.stat /sys/fs/cgroup/memory.current /sys/fs/cgroup/memory.events /proc/net/sockstat; do [ -f "$f" ] || continue; printf "FILE %s\\n" "$f"; cat "$f"; done'],{timeout:8000,windowsHide:true,maxBuffer:1024*1024});
      snapshot.proxyCgroup=proxyGroups.stdout;
    } catch(error){snapshot.error=error.message;}
    diagnosticSnapshots.push(snapshot);
    await writeFile(diagnosticFile,JSON.stringify(diagnosticSnapshots,null,2));
    await delay(2000);
  }
})():Promise.resolve();
function fixture(mode,extra=[]) {
    execFileSync('java',['--class-path',process.env.DIAGNOSTIC_JDBC_JAR,'scripts/Benchmark-Fixture.java',mode,String(product),...(mode==='clean'?[admin,...users].filter(Boolean).map(u=>String(u.id)):extra)],{stdio:['ignore','pipe','pipe'],timeout:45000,windowsHide:true});
}
function fixtureUser(mode,id){execFileSync('java',['--class-path',process.env.DIAGNOSTIC_JDBC_JAR,'scripts/Benchmark-Fixture.java',mode,String(id)],{stdio:['ignore','pipe','pipe'],timeout:45000,windowsHide:true});}
function request(service,route,{method='GET',body,auth,headers={}}={}) {
  if(service==='product'&&method!=='GET'&&!auth)auth=adminToken;
  if((service==='inventory'||service==='fault')&&method!=='GET')headers={...headers,'X-Service-Key':process.env.SUITE_INTERNAL_SERVICE_KEY||''};
  if((service==='order'||service==='gateway')&&method==='POST'&&route==='/api/v1/orders'&&!headers['Idempotency-Key'])headers={...headers,'Idempotency-Key':randomUUID()};
  const start=performance.now();
  return new Promise(resolve=>{
    let done=false;
    const finish=(status,payload,error='')=>{if(done)return;done=true;clearTimeout(timer);if(status===0&&method!=='GET'&&service!=='fault')ambiguousWrites=true;resolve({status,payload,error,ms:performance.now()-start});};
    const data=body?JSON.stringify(body):null;
    const req=http.request({hostname:'127.0.0.1',port:ports[service],path:route,method,agent,
      headers:{...headers,...(auth?{Authorization:`Bearer ${auth}`} : {}),...(data?{'Content-Type':'application/json','Content-Length':Buffer.byteLength(data)}:{})}},res=>{
      let text='';res.on('data',c=>text+=c);res.on('end',()=>{let payload;try{payload=JSON.parse(text);}catch{}finish(res.statusCode,payload);});
      res.on('error',e=>finish(0,null,e.code||e.message));res.on('aborted',()=>finish(0,null,'aborted'));
    });
    const timer=setTimeout(()=>req.destroy(new Error('10s deadline')),10000);
    req.on('error',e=>finish(0,null,e.code||e.message));req.end(data);
  });
}
async function expect(service,route,options,status=200) {
  const r=await request(service,route,options);if(r.status!==status)throw new Error(`Setup ${service} ${route}: HTTP ${r.status}, ${r.error}, ${JSON.stringify(r.payload)}`);return r.payload;
}
async function measure(name,service,rate,seconds,make,valid) {
  previousStageClock?.checkpoint('between workload stages');
  if(process.env.SUITE_AUTOSCALE_PROBE==='1') {
    const app={product:'product-service',inventory:'inventory-service',user:'user-service',order:'order-service',gateway:'api-gateway'}[service];
    const inspect=promisify(execFile);let baseline=false,stable=0;
    const deadline=performance.now()+180000;
    for(let attempt=0;performance.now()<deadline;attempt++) {
      let stdout;
      try { ({stdout}=await inspect('kubectl',['--context=minikube','--request-timeout=5s','-n','default','get','deployments','-o','json'],{timeout:9000,windowsHide:true})); }
      catch(error) { stable=0;console.log('AUTOSCALE_BASELINE_RETRY '+JSON.stringify({utc:new Date().toISOString(),error:error.message}));await delay(3000);continue; }
      const deployments=JSON.parse(stdout).items;
      const names=['product-service','inventory-service','user-service','order-service','api-gateway'];
      const allReady=names.every(name=>deployments.some(d=>d.metadata.name===name&&d.spec.replicas===2&&d.status.readyReplicas===2));
      stable=allReady?stable+1:0;
      if(stable>=6){baseline=true;break;}
      await delay(3000);
    }
    if(!baseline)throw new Error(`${app}: two-ready-Pod baseline was not reached`);
    console.log('AUTOSCALE_START '+JSON.stringify({app,name,rate,seconds,utc:new Date().toISOString(),summaryFile:`${folder}/services-${stamp}.json`}));
  }
  console.log(`${new Date().toISOString()} START ${name} ${rate} RPS ${seconds}s`);
  const samples=[],statuses={},errors={},failureSamples=[],dropSamples=[],slowSamples=[];let failed=0,dropped=0,inflight=0,issued=0,maxObservedInflight=0;
  const started=performance.now(),planned=rate*seconds;
  const windows=new WorkloadWindows(rate,seconds);
  let diagnostics=Promise.resolve();
  const diagnosticTimer=process.env.SUITE_DIAGNOSTICS==='1'&&name==='user-profile'&&rate>=100?setTimeout(()=>{
    const run=promisify(execFile);
    diagnostics=(async()=>{
      const {stdout}=await run('kubectl',['--context=minikube','get','pods','-l','app=user-service','-o','json']);
      const pods=JSON.parse(stdout).items.filter(p=>p.status.phase==='Running');
      await Promise.all(pods.map(async pod=>{
        const podName=pod.metadata.name;
        await run('kubectl',['--context=minikube','exec',podName,'--','kill','-3','1']);
        const log=await run('kubectl',['--context=minikube','logs',podName,'--since=20s','--tail=20000'],{maxBuffer:8*1024*1024});
        await writeFile(`${folder}/${stamp}-${rate}-${podName}-threads.log`,log.stdout);
      }));
    })().catch(e=>console.error('Diagnostics: '+e.message));
  },10000):null;
  const timing=new TimingContinuity();
  await new Promise((resolve,reject)=>{const tick=setInterval(()=>{
    try{timing.checkpoint(`timed ${name} workload`);}catch(error){
      clearInterval(tick);clearTimeout(diagnosticTimer);
      if(inflight>0&&(name==='login'||name==='checkout'))ambiguousWrites=true;
      reject(error);return;
    }
    const elapsed=performance.now()-started;
    while(issued<planned&&issued*1000/rate<=elapsed){
      const i=issued++;if(inflight>=1000||elapsed-i*1000/rate>200){dropped++;windows.drop(i);if(dropSamples.length<20)dropSamples.push({elapsedMs:elapsed,inflight,schedulingLagMs:elapsed-i*1000/rate});continue;}
      const {route,options}=make(i);inflight++;maxObservedInflight=Math.max(maxObservedInflight,inflight);
      request(service,route,options).then(r=>{
        samples.push(r.ms);statuses[r.status]=(statuses[r.status]||0)+1;
        if(r.ms>=1000&&slowSamples.length<20)slowSamples.push({elapsedMs:performance.now()-started,route,status:r.status,requestMs:r.ms});
        const failedRequest=!valid(r);windows.complete(i,r.ms,failedRequest);
        if(failedRequest){failed++;if(r.error)errors[r.error]=(errors[r.error]||0)+1;if(failureSamples.length<20)failureSamples.push({elapsedMs:performance.now()-started,route,status:r.status,error:r.error,requestMs:r.ms});}
        inflight--;
      });
    }
    if(issued===planned&&inflight===0){clearInterval(tick);resolve();}
  },2);});
  clearTimeout(diagnosticTimer);
  samples.sort((a,b)=>a-b);const p=n=>samples[Math.floor((samples.length-1)*n)]||0;
  const result={name,service,targetRps:rate,seconds,planned,requests:samples.length,failed,dropped,statuses,errors,failureSamples,dropSamples,slowSamples,maxObservedInflight,
    successfulRps:(samples.length-failed)/((performance.now()-started)/1000),latencyMs:{p50:p(.5),p95:p(.95),p99:p(.99),max:samples.at(-1)||0},
    zeroFailures:failed===0&&dropped===0,arrivalCohorts:windows.summary()};
  result.passed=result.zeroFailures&&result.latencyMs.p95<1000;
  results.push(result);await save();console.log(JSON.stringify(result));await diagnostics;
  previousStageClock=new TimingContinuity();return result;
}
async function save(extra={}){Object.assign(outcome,extra);await writeFile(`${folder}/services-${stamp}.json`,JSON.stringify({startedUtc,diagnosticsEnabled:process.env.SUITE_DIAGNOSTICS==='1',scope:'Sequential deployment read tests; login and checkout tested separately; localhost HAProxy -> NodePort -> service pods',fixtureProduct:product,fixtureAdminUserId:admin?.id,fixtureUserIds:users.map(u=>u.id),results,faultChecks,...outcome},null,2));}
try {
  outcome.runtimeClock=JSON.parse((await readFile(`${folder}/runtime-clock.json`,'utf8')).replace(/^\uFEFF/,''));
  const calibrated=outcome.runtimeClock.samples?.at(-1);
  if(!calibrated||Date.now()-Date.parse(calibrated.utc)>120000)
    throw new Error('Run the PowerShell wrapper to obtain a fresh node/host clock calibration');
  // Capture the running configuration before timing, not the mutable source
  // manifests. This keeps comparisons attributable to the actual JVM profile.
  const deployments=JSON.parse(execFileSync('kubectl',['--context=minikube','--request-timeout=10s','get','deployments','-o','json'],{encoding:'utf8',windowsHide:true,maxBuffer:3000000}));
  outcome.runtime=deployments.items.filter(d=>['product-service','inventory-service','user-service','order-service','api-gateway'].includes(d.metadata.name)).map(d=>({
    application:d.metadata.name,replicas:d.spec.replicas,containers:d.spec.template.spec.containers.map(c=>({image:c.image,resources:c.resources,
      configuration:c.env?.filter(e=>['JDK_JAVA_OPTIONS','SPRING_PROFILES_ACTIVE','DB_POOL_MAX','DB_POOL_MIN','HTTP_THREADS_MAX','SERVER_TOMCAT_MAX_KEEP_ALIVE_REQUESTS','DB_NAME','DB_USER'].includes(e.name))}))}));
  outcome.writesViaGateway=process.env.SUITE_WRITE_VIA_GATEWAY==='1';
  const livePods=JSON.parse(execFileSync('kubectl',['--context=minikube','--request-timeout=10s','-n','default','get','pods','-o','json'],{encoding:'utf8',windowsHide:true,maxBuffer:3000000}));
  // VPA mutates Pods, not the Deployment fallback template. Retain both.
  outcome.runtimePods=livePods.items.filter(p=>outcome.runtime.some(d=>d.application===p.metadata.labels?.app)&&!p.metadata.deletionTimestamp)
    .map(p=>({application:p.metadata.labels.app,name:p.metadata.name,uid:p.metadata.uid,
      containers:p.spec.containers.map(c=>({name:c.name,resources:c.resources})),
      allocated:p.status.containerStatuses?.map(c=>({name:c.name,resources:c.resources,allocatedResources:c.allocatedResources}))}));
  await save();
  // Docker publishing and DNS may lag container startup. Readiness is setup,
  // not a retry policy for measured requests; every timed failure still counts.
  const routes=[
    ['product','/api/v1/products/1',r=>r.status===200&&r.payload?.id===1],
    ['inventory','/api/v1/inventory/1',r=>r.status===200&&r.payload?.productId===1],
    ['user','/api/v1/users/1',r=>[401,403].includes(r.status)],
    ['order','/api/v1/orders/user/1/paged?page=0&size=1',r=>[401,403].includes(r.status)],
    ['gateway','/api/v1/products/1',r=>r.status===200&&r.payload?.id===1]
  ];
  for(const [service,route,valid] of routes){
    const readyDeadline=performance.now()+60000;let stable=0,last;
    while(performance.now()<readyDeadline){
      last=await request(service,route);
      stable=valid(last)?stable+1:0;
      if(stable===2)break;
      await delay(500);
    }
    if(stable!==2)throw new Error(`Benchmark route ${service} was not ready within 60s: HTTP ${last?.status}, ${last?.error}`);
  }
  const source=await expect('product','/api/v1/products/1');
  admin=await expect('user','/api/v1/auth/register',{method:'POST',body:{email:`loadtest+${stamp}-admin@example.invalid`,password,fullName:'Load Test Administrator'}},201);
  await save();fixtureUser('authorize-user',admin.id);
  adminToken=(await expect('user','/api/v1/auth/login',{method:'POST',body:{email:admin.email,password}})).token;
  product=(await expect('product','/api/v1/products',{method:'POST',body:{name:'Load test fixture',sku:`loadtest-${stamp}`,price:{amount:1,currency:'USD'},status:'ACTIVE',categoryId:source.categoryId,brandId:source.brandId}},200)).id;
  await save(); fixture('seed');
  await expect('inventory',`/api/v1/inventory/${product}/increase`,{method:'PUT',body:{quantity:1}});
  await expect('inventory',`/api/v1/inventory/${product}/reduce`,{method:'PUT',body:{quantity:1}});
  // Stock failure injection is a separate resilience experiment. Autoscaling
  // probes use isolated fixtures and ordinary reads, with no preparatory burst
  // of 20 stock writes that would itself scale other services.
  if(process.env.SUITE_AUTOSCALE_PROBE!=='1') {
  const reservation=randomUUID();
  const reserveOptions={method:'PUT',body:{quantity:3},headers:{'Idempotency-Key':reservation}};
  // Forward the real operation, then destroy its response only after the
  // inventory service committed and returned 200. This reproduces an ambiguous
  // transport failure without changing production data or service code.
  const proxy=http.createServer((incoming,outgoing)=>{
    const upstream=http.request({hostname:'127.0.0.1',port:ports.inventory,path:incoming.url,method:incoming.method,headers:incoming.headers},response=>{
      response.resume();response.on('end',()=>{faultChecks.lostResponseAfterRemoteCommit=response.statusCode===200;outgoing.destroy();});
    });upstream.on('error',()=>outgoing.destroy());incoming.pipe(upstream);
  });
  await new Promise(resolve=>proxy.listen(0,'127.0.0.1',resolve));ports.fault=proxy.address().port;
  try {
    const lost=await request('fault',`/api/v1/inventory/${product}/reduce`,reserveOptions);
    faultChecks.clientObservedLostResponse=lost.status===0;
  } finally {await new Promise(resolve=>proxy.close(resolve));}
  const duplicates=await Promise.all(Array.from({length:20},()=>request('inventory',`/api/v1/inventory/${product}/reduce`,reserveOptions)));
  faultChecks.duplicateReserveExactlyOnce=duplicates.every(r=>r.status===200)&&(await expect('inventory',`/api/v1/inventory/${product}`)).quantity===99997;
  fixture('recover',[reservation]);
  for(let i=0;i<15;i++){
    if((await expect('inventory',`/api/v1/inventory/${product}`)).quantity===100000){faultChecks.durableRecoveryRestoredStock=true;break;}
    await delay(1000);
  }
  const cancelled=randomUUID();
  await expect('inventory',`/api/v1/inventory/${product}/reservations/${cancelled}/cancel`,{method:'PUT',body:{quantity:3}});
  const late=await request('inventory',`/api/v1/inventory/${product}/reduce`,{method:'PUT',body:{quantity:3},headers:{'Idempotency-Key':cancelled}});
  faultChecks.cancelBeforeReserveBlocksLateMutation=late.status===409&&(await expect('inventory',`/api/v1/inventory/${product}`)).quantity===100000;
  console.log('FAULT_CHECKS '+JSON.stringify(faultChecks));
  if(Object.values(faultChecks).some(value=>value!==true)||!faultChecks.durableRecoveryRestoredStock)throw new Error('Stock resilience verification failed');
  }
  for(let i=0;i<10;i++){
    const email=`loadtest+${stamp}-${i}@example.invalid`;
    const account=await expect('user','/api/v1/auth/register',{method:'POST',body:{email,password,fullName:'Load Test User'}},201);
    users.push({id:account.id,email});await save();
  }
  token=(await expect('user','/api/v1/auth/login',{method:'POST',body:{email:users[0].email,password}})).token;
  const tokenIssuedAt=performance.now();
  const order=await expect('order','/api/v1/orders',{method:'POST',auth:token,body:{items:[{productId:product,quantity:1,priceAmount:1,currency:'USD'}]}},201);orderId=order.id;
  const stages=(process.env.SUITE_RATES||'100,300').split(',').map(Number);
  const seconds=Number(process.env.SUITE_SECONDS||30);
  const writeSeconds=Number(process.env.SUITE_WRITE_SECONDS||30);
  const workloads=[
    ['product','product',i=>({route:i%5?`/api/v1/products/${1+i%15000}`:`/api/v1/products/paged?page=${Math.floor(i/5)%5}&size=20&sort=id,asc`}),r=>r.status===200&&(r.payload?.id>0||r.payload?.content?.length===20)],
    ['inventory','inventory',()=>({route:`/api/v1/inventory/${product}`}),r=>r.status===200&&r.payload?.productId===product],
    ['user-profile','user',()=>({route:`/api/v1/users/${users[0].id}`,options:{auth:token}}),r=>r.status===200&&r.payload?.id===users[0].id],
    ['order-history','order',()=>({route:`/api/v1/orders/user/${users[0].id}/paged?page=0&size=20`,options:{auth:token}}),r=>r.status===200&&r.payload?.content?.some(o=>o.id===orderId)],
    ['gateway','gateway',i=>({route:i%5?`/api/v1/products/${1+i%15000}`:`/api/v1/products/paged?page=${Math.floor(i/5)%5}&size=20&sort=id,asc`}),r=>r.status===200&&(r.payload?.id>0||r.payload?.content?.length===20)]
  ];
  for(const [name,service,make,valid] of workloads){
    if(process.env.SUITE_WORKLOADS&&!process.env.SUITE_WORKLOADS.split(',').includes(name))continue;
    for(const rate of stages){const r=await measure(name,service,rate,seconds,make,valid);await delay(r.passed?3000:15000);}
  }
  if(!process.env.SUITE_WORKLOADS||process.env.SUITE_WORKLOADS.split(',').includes('login'))
    await measure('login',outcome.writesViaGateway?'gateway':'user',10,writeSeconds,i=>({route:'/api/v1/auth/login',options:{method:'POST',body:{email:users[i%users.length].email,password}}}),r=>r.status===200&&typeof r.payload?.token==='string');
  // Extended read/soak runs can approach the normal 15-minute access-token
  // lifetime. Renew the fixture's credentials outside timed checkout, just as a
  // real client must; never retry a measured failed checkout or relax JWT expiry.
  if(performance.now()-tokenIssuedAt>600000){
    token=(await expect('user','/api/v1/auth/login',{method:'POST',body:{email:users[0].email,password}})).token;
    outcome.fixtureAccessTokenRenewed=true;
  }
  if(!process.env.SUITE_WORKLOADS||process.env.SUITE_WORKLOADS.split(',').includes('checkout'))
    await measure('checkout',outcome.writesViaGateway?'gateway':'order',10,writeSeconds,()=>({route:'/api/v1/orders',options:{method:'POST',auth:token,body:{items:[{productId:product,quantity:1,priceAmount:1,currency:'USD'}]}}}),r=>r.status===201&&r.payload?.userId===users[0].id);
  previousStageClock?.checkpoint('before final consistency snapshot');
  const probeStart=Date.now();
  const guest=execFileSync('docker',['exec','minikube','date','-u','+%s.%N'],{encoding:'utf8',timeout:8000,windowsHide:true});
  const probeEnd=Date.now();
  outcome.runtimeClockAfter={utc:new Date(probeEnd).toISOString(),
    offsetSeconds:Number(guest.trim())-(probeStart+probeEnd)/2000,roundTripSeconds:(probeEnd-probeStart)/1000};
  verifyClockDrift(outcome.runtimeClock.samples.at(-1),outcome.runtimeClockAfter);
  const stock=await expect('inventory',`/api/v1/inventory/${product}`);
  const history=await expect('order',`/api/v1/orders/user/${users[0].id}/paged?page=0&size=100`,{auth:token});
  const consistency={stock:stock.quantity,orders:history.totalElements,expectedStock:100000-history.totalElements,passed:stock.quantity===100000-history.totalElements};
  await save({consistency,completed:true});console.log('CONSISTENCY '+JSON.stringify(consistency));
  if(!consistency.passed||results.some(r=>!r.passed))process.exitCode=1;
} catch(error) {
  if(error.code==='BENCHMARK_ENVIRONMENT_INTERRUPTED')await save({environmentInterruption:error.details});
  await save({completed:false,runError:'Suite did not complete; inspect its console log.'});
  throw error;
} finally {
  stopDiagnostics=true;await diagnosticLoop;
  agent.destroy();
  if(product){try{
    // A client deadline does not cancel a server-side write. Let bounded REST,
    // proxy queues and SQL acquisition finish before deleting their fixture.
    if(ambiguousWrites){console.log('Draining timed-out fixture writes before cleanup');await delay(30000);}
    fixture('clean');
    await save({fixtureCleanupCompleted:true});console.log('Fixture cleaned');
  }catch(error){await save({fixtureCleanupCompleted:false});console.error('Fixture cleanup failed: '+error.message);process.exitCode=1;}}
  else if(admin||users.length){try{for(const user of [admin,...users].filter(Boolean))fixtureUser('clean-user',user.id);await save({fixtureCleanupCompleted:true});}catch(error){await save({fixtureCleanupCompleted:false});process.exitCode=1;}}
}
