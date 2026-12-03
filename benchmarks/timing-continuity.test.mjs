import test from 'node:test';
import assert from 'node:assert/strict';
import {TimingContinuity} from './timing-continuity.mjs';

function clock() {
  let monotonic=0,wall=1700000000000;
  return {guard:new TimingContinuity({monotonic:()=>monotonic,wall:()=>wall}),
    advance:(ms)=>{monotonic+=ms;wall+=ms;},wallJump:(ms)=>{wall+=ms;}};
}
test('ordinary scheduling lag remains measurable rather than classified as an interruption',()=>{
  const c=clock();
  for(const delay of [2,250,2500,10000,15000]){c.advance(delay);assert.doesNotThrow(()=>c.guard.checkpoint('load'));}
});
test('a generator resumed after sleep aborts with explicit timing evidence',()=>{
  const c=clock();c.advance(7*60*60*1000);
  assert.throws(()=>c.guard.checkpoint('load'),e=>e.code==='BENCHMARK_ENVIRONMENT_INTERRUPTED'&&e.details.monotonicGapMs===25200000);
});
test('wall-clock discontinuities are detected even when the monotonic clock excludes sleep',()=>{
  const c=clock();c.advance(2);c.wallJump(3600000);
  assert.throws(()=>c.guard.checkpoint('load'),e=>e.code==='BENCHMARK_ENVIRONMENT_INTERRUPTED'&&e.details.wallGapMs===3600002);
});
test('a large backward wall-clock correction also invalidates chronology',()=>{
  const c=clock();c.wallJump(-3600000);
  assert.throws(()=>c.guard.checkpoint('load'),e=>e.code==='BENCHMARK_ENVIRONMENT_INTERRUPTED');
});
test('healthy stage boundaries allow recovery delays but reject overnight gaps',()=>{
  const c=clock();c.advance(15000);assert.doesNotThrow(()=>c.guard.checkpoint('between stages'));
  c.advance(9*60*60*1000);assert.throws(()=>c.guard.checkpoint('between stages'));
});
