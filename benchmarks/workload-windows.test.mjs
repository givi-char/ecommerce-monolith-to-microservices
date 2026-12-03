import test from 'node:test';
import assert from 'node:assert/strict';
import {WorkloadWindows} from './workload-windows.mjs';
test('late completion remains in its scheduled arrival cohort',()=>{
  const windows=new WorkloadWindows(2,25);
  windows.complete(20,10,false); // A later arrival finishes first.
  windows.complete(0,12000,false);
  windows.drop(19);
  const result=windows.summary();
  assert.equal(result[0].latencyMs.max,12000);
  assert.equal(result[0].dropped,1);
  assert.equal(result[1].latencyMs.max,10);
  assert.equal(result[2].planned,10);
});
test('cohorts retain every completion, HTTP failure and generator drop',()=>{
  const windows=new WorkloadWindows(1,12);
  windows.complete(0,1,false);windows.complete(10,40,true);windows.complete(11,2,false);
  for(let i=1;i<10;i++)windows.drop(i);
  const rows=windows.summary();
  assert.equal(rows.reduce((n,r)=>n+r.planned,0),12);
  assert.equal(rows.reduce((n,r)=>n+r.requests,0),3);
  assert.equal(rows.reduce((n,r)=>n+r.failed,0),1);
  assert.equal(rows.reduce((n,r)=>n+r.dropped,0),9);
});
