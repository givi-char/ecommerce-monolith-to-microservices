// Read existing Prometheus history; no load or application changes.
import {execFile} from 'node:child_process';
import {promisify} from 'node:util';
import {writeFile} from 'node:fs/promises';
const run=promisify(execFile);
const start=process.argv[2]||'2026-11-20T11:17:00Z';
const end=process.argv[3]||'2026-11-20T11:22:30Z';
const apps='app=~"order-service|user-service|api-gateway|product-service|inventory-service"';
const queries={
  gcPause:`jvm_gc_pause_seconds_max{${apps}}`,
  gcCount:`jvm_gc_pause_seconds_count{${apps}}`,
  gcTime:`jvm_gc_pause_seconds_sum{${apps}}`,
  cpu:`process_cpu_usage{${apps}}`,
  heap:`sum by (pod,app) (jvm_memory_used_bytes{${apps},area="heap"})`,
  liveHeap:`jvm_gc_live_data_size_bytes{${apps}}`,
  codeUsed:`jvm_memory_used_bytes{${apps},area="nonheap",id=~".*Code.*"}`,
  codeMax:`jvm_memory_max_bytes{${apps},area="nonheap",id=~".*Code.*"}`,
  codeCommitted:`jvm_memory_committed_bytes{${apps},area="nonheap",id=~".*Code.*"}`,
  nonHeap:`jvm_memory_used_bytes{${apps},area="nonheap"}`,
  clientLatency:`http_client_requests_seconds_max{${apps}}`,
  activeSql:`hikaricp_connections_active{${apps}}`,
  pendingSql:`hikaricp_connections_pending{${apps}}`,
  acquireSql:`hikaricp_connections_acquire_seconds_max{${apps}}`,
  sqlUse:`hikaricp_connections_usage_seconds_max{${apps}}`,
  throttling:'rate(container_cpu_cfs_throttled_seconds_total{namespace="default",container!=""}[30s])',
  containerCpu:'rate(container_cpu_usage_seconds_total{namespace="default",container!=""}[30s])',
  workingSet:'container_memory_working_set_bytes{namespace="default",container!=""}',
  latency:`http_server_requests_seconds_max{${apps},uri!~"/actuator.*"}`,
  throughput:`sum by (pod,app) (rate(http_server_requests_seconds_count{${apps},uri!~"/actuator.*"}[30s]))`
};
const report={start,end,queries:{}};
for(const [name,query] of Object.entries(queries)){
  const url='http://localhost:9090/api/v1/query_range?'+new URLSearchParams({query,start,end,step:'5s'});
  const {stdout}=await run('kubectl',['--context=minikube','--request-timeout=15s','-n','monitoring','exec','deployment/prometheus','--','wget','-qO-',url],{timeout:25000,windowsHide:true,maxBuffer:8*1024*1024});
  const response=JSON.parse(stdout);
  if(response.status!=='success')throw new Error(`Prometheus query failed: ${name}`);
  report.queries[name]=response.data.result;
  const peaks=response.data.result.map(series=>{
    const [timestamp,value]=series.values.reduce((best,v)=>Number(v[1])>Number(best[1])?v:best,series.values[0]);
    return {pod:series.metric.pod,app:series.metric.app,uri:series.metric.uri,peak:Number(value),utc:new Date(timestamp*1000).toISOString()};
  }).sort((a,b)=>b.peak-a.peak);
  console.log(JSON.stringify({name,series:peaks.length,peaks:peaks.slice(0,8)}));
}
const file=`benchmarks/results/latency-evidence-${new Date().toISOString().replace(/[:.]/g,'-')}.json`;
await writeFile(file,JSON.stringify(report,null,2));console.log(file);
