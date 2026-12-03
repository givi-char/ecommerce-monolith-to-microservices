import {execFileSync} from 'node:child_process';
import {randomBytes,randomUUID} from 'node:crypto';
import {writeFile,mkdir} from 'node:fs/promises';
import {setTimeout as delay} from 'node:timers/promises';
const stamp=new Date().toISOString().replace(/[:.]/g,'-');
const report={startedUtc:new Date().toISOString(),checks:[],fixtureUsers:[],fixtureProducts:[]};
const path=`benchmarks/results/functional-${stamp}.json`;
const base=process.env.BASE_URL||'http://127.0.0.1:8090';
const password=`Test!${randomBytes(6).toString('hex')}A1`;
const users=[];const products=[];const attemptedEmails=[];let mainProduct;
let ambiguousWrite=false;
let lastResponse;
report.mode=process.env.FUNCTIONAL_REGISTRATION_ONLY==='true'?'registration':'full';
await mkdir('benchmarks/results',{recursive:true});
async function save(){await writeFile(path,JSON.stringify(report,null,2));}
function fixture(mode,id,ids=[]){execFileSync('java',['--class-path',process.env.DIAGNOSTIC_JDBC_JAR,'scripts/Benchmark-Fixture.java',mode,String(id),...ids.map(String)],{stdio:['ignore','pipe','pipe']});}
function check(name,value){report.checks.push({name,passed:!!value});console.log(`${value?'PASS':'FAIL'} ${name}`);if(!value){report.failedResponse=lastResponse;console.error('Failed response:',JSON.stringify(lastResponse));throw new Error(name);}}
async function call(method,route,body,token,headers={}){
    let response;
    try { response=await fetch(base+route,{method,headers:{...headers,...(token?{Authorization:`Bearer ${token}`} : {}),...(body?{'Content-Type':'application/json'}:{})},
        body:body?JSON.stringify(body):undefined,signal:AbortSignal.timeout(15000)}); }
    catch(error){if(method!=='GET')ambiguousWrite=true;lastResponse={method,route,status:0,error:error.name};throw error;}
    if(method!=='GET'&&response.status>=500)ambiguousWrite=true;
    let data;try{data=await response.json();}catch{}
    lastResponse={method,route,status:response.status,message:data?.message,error:data?.error,validationErrors:data?.validationErrors};
    return {status:response.status,data,headers:response.headers};
}
async function register(label,email){
    email ||= `loadtest+${stamp}-${label}@example.invalid`;
    attemptedEmails.push(email);
    const started=performance.now();
    const response=await call('POST','/api/v1/auth/register',{email,password,fullName:'Functional Test User'});
    (report.registrations ||= []).push({label,status:response.status,elapsedMs:Math.round(performance.now()-started)});
    const user=response.data?.id>0?{id:response.data.id,email}:undefined;
    if(user){users.push(user);report.fixtureUsers.push(user.id);}
    if(response.status!==201||!user){
        report.registrationFailure={status:response.status,message:response.data?.message,error:response.data?.error,validationErrors:response.data?.validationErrors};
        console.error('Registration failure:',JSON.stringify(report.registrationFailure));
    }
    await save();check(`${label} registered`,response.status===201&&!!user);return user;
}
async function login(user){const response=await call('POST','/api/v1/auth/login',{email:user.email,password});check('fixture login',response.status===200&&!!response.data?.token);return response.data.token;}
try {
    const storefront=await call('GET','/');
    check('microservice storefront is served',storefront.status===200);
    check('storefront has a restrictive content security policy',storefront.headers.get('content-security-policy')?.includes("default-src 'self'"));
    check('storefront script is available',(await call('GET','/shop.js')).status===200);
    if(report.mode==='registration'){
        for(let i=0;i<6;i++){
            const user=await register(`registration-${i}`);await login(user);
            const duplicate=await call('POST','/api/v1/auth/register',{email:user.email,password,fullName:'Functional Test User'});
            check('duplicate registration rejected',duplicate.status===409);
        }
    } else {
    const admin=await register('admin');fixture('authorize-user',admin.id);const adminToken=await login(admin);
    const buyer=await register('buyer');const buyerToken=await login(buyer);
    const source=await call('GET','/api/v1/products/1');check('catalog available',source.status===200);
    const body={name:'Functional test fixture',sku:`loadtest-${stamp}-functional`,price:{amount:1,currency:'USD'},status:'ACTIVE',categoryId:source.data.categoryId,brandId:source.data.brandId};
    check('anonymous product mutation rejected',(await call('POST','/api/v1/products',{})).status===401);
    check('ordinary user product mutation rejected',(await call('POST','/api/v1/products',{},buyerToken)).status===403);
    check('anonymous stock mutation rejected',(await call('PUT','/api/v1/inventory/1/increase',{})).status===401);
    check('gateway does not grant internal access from a forged header',(await call('PUT','/api/v1/inventory/1/increase',{},null,{'X-Service-Key':'forged'})).status===401);
    check('gateway strips even a valid internal credential from public requests',(await call('PUT','/api/v1/inventory/1/increase',{},null,{'X-Service-Key':process.env.FUNCTIONAL_INTERNAL_SERVICE_KEY})).status===401);
    const created=await call('POST','/api/v1/products',body,adminToken);
    if(created.data?.id){mainProduct=created.data.id;products.push(mainProduct);report.fixtureProducts.push(mainProduct);await save();}
    check('administrator creates product',created.status===200&&!!mainProduct);
    const search=await call('GET','/api/v1/products/filter?name=Functional%20test%20fixture&size=20&sort=priceAmount,asc');
    check('legacy filter name and price sorting aliases work',search.status===200&&search.data?.content?.some(p=>p.id===mainProduct));
    let stock;
    for(let i=0;i<30;i++){stock=await call('GET',`/api/v1/inventory/${mainProduct}`);if(stock.status===200)break;await delay(500);}
    check('new product inventory is provisioned without SQL seeding',stock?.status===200&&stock.data?.quantity===0);
    check('ordinary user cannot increase stock',(await call('PUT',`/api/v1/inventory/${mainProduct}/increase`,{quantity:10},buyerToken)).status===403);
    check('administrator increases stock',(await call('PUT',`/api/v1/inventory/${mainProduct}/increase`,{quantity:10},adminToken)).status===200);
    const request={items:[{productId:mainProduct,quantity:2,priceAmount:1,currency:'USD'}]};
    check('checkout requires idempotency key',(await call('POST','/api/v1/orders',request,buyerToken)).status===400);
    const key=randomUUID();const first=await call('POST','/api/v1/orders',request,buyerToken,{'Idempotency-Key':key});
    check('checkout created',first.status===201&&first.data?.id>0);
    const repeated=await Promise.all(Array.from({length:8},()=>call('POST','/api/v1/orders',request,buyerToken,{'Idempotency-Key':key})));
    check('replayed checkout returns the same order',repeated.every(r=>r.status===201&&r.data?.id===first.data.id));
    const changed={items:[{...request.items[0],quantity:3}]};
    check('changed payload cannot reuse checkout key',(await call('POST','/api/v1/orders',changed,buyerToken,{'Idempotency-Key':key})).status===409);
    stock=await call('GET',`/api/v1/inventory/${mainProduct}`);
    check('stock reduced exactly once',stock.status===200&&stock.data?.quantity===8);
    check('oversized order page rejected',(await call('GET',`/api/v1/orders/user/${buyer.id}/paged?size=2147483647`,undefined,buyerToken)).status===400);
    check('null order item rejected',(await call('POST','/api/v1/orders',{items:[null]},buyerToken,{'Idempotency-Key':randomUUID()})).status===400);
    check('administrator deactivates buyer',(await call('PUT',`/api/v1/admin/users/${buyer.id}/deactivate`,undefined,adminToken)).status===200);
    check('old token cannot access orders after deactivation',(await call('GET',`/api/v1/orders/${first.data.id}`,undefined,buyerToken)).status===401);
    const original=await register('original');const oldToken=await login(original);const previousEmail=original.email;
    original.email=`loadtest+${stamp}-renamed@example.invalid`;
    check('account email changed',(await call('PUT',`/api/v1/users/${original.id}`,{email:original.email},oldToken)).status===200);
    const replacement=await register('replacement',previousEmail);
    check('email reuse cannot transfer an old JWT',(await call('GET',`/api/v1/users/${replacement.id}`,undefined,oldToken)).status===401);
    check('legacy product-list alias works',(await call('GET','/api/v1/products?page=0&size=1&sort=id,asc')).status===200);
    }
    report.passed=true;
} catch(error){report.passed=false;report.error=error.message;process.exitCode=1;console.error(error.message);}
finally {
    try {
        if(ambiguousWrite){console.log('Draining unknown-outcome fixture writes before cleanup');await delay(30000);}
        if(mainProduct)fixture('clean',mainProduct,users.map(u=>u.id));
        else for(const user of users)fixture('clean-user',user.id);
        // A timed-out POST may still commit. Reconcile only this run's exact,
        // marked addresses, rather than leaving an unknown-ID fixture behind.
        for(const email of attemptedEmails)execFileSync('java',['--class-path',process.env.DIAGNOSTIC_JDBC_JAR,'scripts/Benchmark-Fixture.java','clean-user-email','0',email],{stdio:['ignore','pipe','pipe']});
        report.cleanupCompleted=true;
    }catch(error){report.cleanupCompleted=false;report.passed=false;report.cleanupError=error.message;process.exitCode=1;}
    report.finishedUtc=new Date().toISOString();await save();console.log(path);
}
