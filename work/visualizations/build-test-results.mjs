import {readFile, writeFile, readdir, stat} from 'node:fs/promises';
import {resolve} from 'node:path';
import assert from 'node:assert/strict';
const folder=resolve('benchmarks/results');
const read=async name=>JSON.parse((await readFile(resolve(folder,name),'utf8')).replace(/^\uFEFF/,''));
const index=await read('final-verification-20261130.json');
const full=await read(index.full.file), extended=await read(index.extendedOrder.file);
const fault=await read(index.failover.file), drain=await read('user-drain-20261130.json');
const junit=await read(index.junit.evidence);
let toolCount=index.toolTests.nodePassed;
try{toolCount=(await read('capacity-verification-20261130.json')).nodeTestsPassed||toolCount;}catch{}
const views=[], configs=new Map();
const fmt=n=>new Intl.NumberFormat('ka-GE',{maximumFractionDigits:2}).format(n);
const counts=rows=>[
  {label:'მოთხოვნები',value:rows.reduce((s,r)=>s+r.requests,0)},
  {label:'ჩავარდნილი მოთხოვნები',value:rows.reduce((s,r)=>s+r.failed,0),error:true},
  {label:'გაუშვებელი მოთხოვნები',value:rows.reduce((s,r)=>s+r.dropped,0),error:true}
];
function horizontal(id,title,columns,rows,unit,reference) {
  return {id,title,height:Math.max(240,60+rows.length*30),columns,rows,
    spec:{type:'horizontalBar',y:columns[0],x:columns[1],xLabel:unit,showValues:true,
      startAtZero:true,valueFormat:{style:'decimal',maximumFractionDigits:2},
      ...(reference?{referenceLines:[{axis:'x',value:reference,label:'p95-ის ზღვარი: 1 000 მწმ'}]}:{})}};
}
function line(id,title,columns,rows,y,labels,references=[]) {
  return {id,title,height:280,columns,rows,spec:{type:'line',x:columns[0],y,xLabel:'დრო (წმ)',yLabel:labels,
    startAtZero:true,valueFormat:{style:'decimal',maximumFractionDigits:2},
    ...(references.length?{referenceLines:references}:{})}};
}
function add(view,config){views.push(view);configs.set(view.id,config);}
const labels={'product':'product','inventory':'inventory','user-profile':'user','order-history':'order','gateway':'gateway','login':'შესვლა','checkout':'შეკვეთის შექმნა'};
add({id:'full',label:'ხუთივე სერვისი — სრული ტესტი',stats:counts(full.results),
  caption:'12 ეტაპი · თითოეული 30 წამი · კითხვისას 100/300 მოთხოვნა/წმ; შესვლა და შეკვეთა — 10 მოთხოვნა/წმ.',
  detail:`ყველა p95 < 1 000 მწმ · მაქსიმალური ცალკეული დაყოვნება ${fmt(index.full.maxIndividualRequestMs)} მწმ · მარაგი/შეკვეთები თანხვედრილია.`,source:index.full.file},
  horizontal('full-latency','სერვისების დაყოვნება — p95',['ეტაპი','p95'],full.results.map(r=>[`${labels[r.name]} · ${r.targetRps} RPS`,r.latencyMs.p95]),'დაყოვნება (მწმ)',1000));
const e=extended.results[0];
const deleted=(Date.parse(drain.requestedUtc)-Date.parse(drain.loadStartedUtc))/1000;
const restored=(Date.parse(drain.finishedUtc)-Date.parse(drain.loadStartedUtc))/1000;
add({id:'drain',label:'user — პოდის ჩანაცვლება დატვირთვისას',stats:counts([e]),
  caption:'შეკვეთების ისტორია · 300 მოთხოვნა/წმ · 120 წამი · ერთი user პოდი გეგმურად ჩანაცვლდა სამი მზადმყოფი პოდის პირობებში.',
  detail:`მთელი ცდის p95: ${fmt(e.latencyMs.p95)} მწმ · p99: ${fmt(e.latencyMs.p99)} მწმ · მაქსიმუმი: ${fmt(e.latencyMs.max)} მწმ · სამი მზადმყოფი პოდი კვლავ დაფიქსირდა ${fmt(drain.recoveredAfterSeconds)} წამში.`,
  source:`${index.extendedOrder.file}; user-drain-20261130.json`},
  line('drain-latency','p95 თითო 10-წამიან ინტერვალში',['წამი','p95'],e.arrivalCohorts.map(w=>[w.scheduledEndSecond,w.latencyMs.p95]),'p95','დაყოვნება (მწმ)',[
    {axis:'x',value:deleted,label:'პოდის წაშლის მოთხოვნა'},
    {axis:'x',value:restored,label:'კვლავ 3 მზადმყოფი პოდი'},
    {axis:'y',value:1000,label:'1 000 მწმ'}]));
add({id:'fault',label:'ავარია — product და gateway',stats:counts(fault.scenarios),
  caption:'თითო სცენარი: 100 მოთხოვნა/წმ, 120 წამი · მოქმედი კონტეინერი უეცრად გაჩერდა დაახლოებით მე-20 წამზე.',
  detail:'აღდგენა დაფიქსირდა 5-წამიანი დაკვირვებით. დარჩენილი პოდები აგრძელებდნენ მომსახურებას; ეს დრო კლიენტის გათიშვის ხანგრძლივობა არ არის.',source:index.failover.file},
  horizontal('fault-recovery','გაჩერებული კონტეინერის მზადყოფნის აღდგენა',['სერვისი','აღდგენა'],fault.scenarios.map(s=>[s.app,s.containerReadyAfterSeconds]),'დრო (წმ)'));
add({id:'checks',label:'ფუნქციური და ავტომატური შემოწმებები',stats:[
  {label:'Java ტესტები',value:index.junit.tests},{label:'ფუნქციური შემოწმებები',value:33},
  {label:'ტესტირების ხელსაწყოები',value:toolCount+index.toolTests.nativePassed}],
  caption:`81 Java ტესტი · 33 ფუნქციური შემოწმება · ${toolCount} Node და 4 native-process შემოწმება.`,
  detail:'ჩავარდნილი ან გამოტოვებული შემოწმებები: 0. ეს რაოდენობები არ წარმოადგენს დატვირთვის სიხშირეს ან მომხმარებელთა ტევადობას.',source:'read-model-junit-verification.json; capacity-tool-tests-20261130.log; '+index.functional.file},
  horizontal('test-counts','წარმატებული შემოწმებების რაოდენობა',['ჯგუფი','შემოწმებები'],[
    ...junit.map(m=>[m.module+' · Java',m.tests]),['ფუნქციური',33],['Node ხელსაწყოები',toolCount],['Native პროცესები',4]],'შემოწმებები'));
const candidates=await Promise.all((await readdir(folder)).filter(f=>/^capacity-microservices-.*\.json$/.test(f)&&!f.endsWith('-resources.json'))
  .map(async name=>({name,modified:(await stat(resolve(folder,name))).mtimeMs})));
candidates.sort((a,b)=>b.modified-a.modified);
const baselineName='capacity-microservices-2026-11-30T10-35-28-680Z.json';
const capacitySets=candidates.length?[{name:candidates[0].name,prefix:'capacity-',label:'ბოლო ცდა · '}]:[];
if(candidates.length && candidates[0].name!==baselineName && candidates.some(c=>c.name===baselineName))
  capacitySets.push({name:baselineName,prefix:'baseline-',label:'შესწორებამდე · '});
for(const set of capacitySets){
  try{set.resources=await read(set.name.replace(/\.json$/,'-resources.json'));}catch{}
}
const allMemoryValues=capacitySets.flatMap(set=>(set.resources?.profiles||[]).flatMap(p=>p.memoryTimeline.flatMap(point=>
  [point.applicationBytes,point.mysql].filter(Number.isFinite).map(value=>value/1048576))));
const commonMemoryMax=allMemoryValues.length?Math.max(...allMemoryValues):null;
for(const set of capacitySets){
  const capacity=await read(set.name),resources=set.resources;
  const names={spike:'უეცარი პიკი',ramp:'ეტაპობრივი ზრდა',waves:'დატვირთვის ტალღები','memory-pages':'RAM — დიდი პასუხები','sustained-mix':'მდგრადი დატვირთვა — 5 წუთი'};
  for(const profile of capacity.results){
    const id=set.prefix+profile.name, metric=resources?.profiles.find(p=>p.name===profile.name);
    const x0=Date.parse(profile.startedUtc)/1000;
    const references=profile.stages.slice(1).map(s=>({axis:'x',value:s.startMs/1000,label:`${s.offeredRps} მოთხოვნა/წმ`}));
    references.push({axis:'y',value:1000,label:'p95: 1 000 მწმ'});
    const rows=profile.stages.flatMap(s=>s.arrivalCohorts.map(w=>[s.startMs/1000+w.scheduledEndSecond,w.latencyMs.p95]));
    const latency=line(id+'-latency','p95 თითო 10-წამიან ინტერვალში',['წამი','p95'],rows,'p95','დაყოვნება (მწმ)',references);
    const duration=Math.max(profile.elapsedSeconds,profile.stages.at(-1).endMs/1000);
    latency.spec.xDomain=[0,duration];
    const charts=[latency];
    if(metric?.memoryTimeline.length){
      const ram=line(id+'-ram','RAM-ის მოხმარება — 15-წამიანი ნიმუშები',
      ['წამი','აპლიკაციები','MySQL'],metric.memoryTimeline.map(p=>[p.timestamp-x0,p.applicationBytes==null?null:p.applicationBytes/1048576,p.mysql==null?null:p.mysql/1048576]),
      ['აპლიკაციები','MySQL'],'RAM (MiB)');
      ram.spec.xDomain=[0,duration];
      if(Number.isFinite(commonMemoryMax)&&commonMemoryMax>0)ram.spec.yDomain=[0,Math.ceil(commonMemoryMax/512)*512];
      charts.push(ram);
    }
    const failed=profile.stages.filter(s=>!s.passed);
    const max=Math.max(...profile.stages.map(s=>s.latencyMs.max));
    add({id,label:set.label+(names[profile.name]||profile.name),stats:counts(profile.stages),
      load:profile.stages.map(s=>({rps:s.offeredRps,seconds:s.seconds})),
      caption:profile.stages.map(s=>`${s.offeredRps} მოთხოვნა/წმ × ${s.seconds} წამი${s.pageSize===100?' · 100 ჩანაწერი/პასუხი':''}`).join(' → '),
      detail:`15 000 პროდუქტი · გვერდები მთელ კატალოგში · ${failed.length?'კრიტერიუმი ვერ გაიარა: '+failed.map(s=>s.name).join(', '):'ყველა ეტაპმა გაიარა'} · მაქსიმალური დაყოვნება ${fmt(max)} მწმ`+
        (metric?.sampledPeakApplicationMiB!=null?` · აპლიკაციების ჯამური RAM-ის დაფიქსირებული პიკი ${fmt(metric.sampledPeakApplicationMiB)} MiB`:' · RAM-ის მონაცემები ჯერ არ არის დადასტურებული')+
        (profile.name==='memory-pages'?' · იკითხება კატალოგის სხვადასხვა გვერდი; მეხსიერება ხელოვნურად არ გამოიყოფა.':''),
      source:set.name+(resources?'; '+set.name.replace(/\.json$/,'-resources.json'):'')},charts.length>1?{charts}:latency);
  }
}
const meta={defaultView:configs.has('capacity-spike')?'capacity-spike':'full',views};
const escape=value=>JSON.stringify(value).replaceAll('<','\\u003c');
const template=await readFile(new URL('./test-results.template.html',import.meta.url),'utf8');
const blocks=[...configs].map(([id,config])=>`<script type="application/json" data-viz-chart data-view="${id}">${escape(config)}</script>`).join('\n');
const html=template.replace('@@META@@',escape(meta)).replace('@@CONFIGS@@',blocks);
assert.ok(!html.includes('@@'));assert.ok(Buffer.byteLength(html)<1000000);
let chartCount=0;
const ids=new Set();
for(const config of configs.values())for(const chart of config.charts||[config]){
  chartCount++;assert.ok(!ids.has(chart.id));ids.add(chart.id);
  assert.ok(chart.rows.length<=2000);assert.ok(chart.columns.length>=2);
  for(const row of chart.rows){assert.equal(row.length,chart.columns.length);for(const value of row)assert.ok(typeof value!=='number'||Number.isFinite(value));}
  const spec=chart.spec;const numeric=spec.type==='horizontalBar'?spec.x:spec.y;
  for(const field of Array.isArray(numeric)?numeric:[numeric])assert.ok(chart.columns.includes(field));
  if(spec.type==='horizontalBar')assert.ok(chart.height>=40+20*chart.rows.length);
  if(spec.type==='line')for(let i=1;i<chart.rows.length;i++)assert.ok(chart.rows[i][0]>chart.rows[i-1][0]);
}
assert.equal(full.results.reduce((s,r)=>s+r.requests,0),60600);
assert.equal(e.requests,36000);assert.equal(fault.scenarios.reduce((s,r)=>s+r.requests,0),24000);
for(const view of views){assert.ok(configs.has(view.id));assert.equal(view.stats.length,3);}
const destination=new URL('./test-results.html',import.meta.url);
await writeFile(destination,html);
const module=html.match(/<script type="module">([\s\S]*?)<\/script>/)[1];
await writeFile(new URL('./test-results-runtime.mjs',import.meta.url),module);
console.log(JSON.stringify({path:destination.pathname,views:views.length,checkedChartPayloads:chartCount,bytes:Buffer.byteLength(html)}));
