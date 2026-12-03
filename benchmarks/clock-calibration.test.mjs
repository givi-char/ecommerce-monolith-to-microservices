import test from 'node:test';
import assert from 'node:assert/strict';
import {verifyClockDrift} from './clock-calibration.mjs';
test('a stable known offset preserves correlation without claiming synchronized clocks',()=>{
  assert.doesNotThrow(()=>verifyClockDrift({offsetSeconds:34.1},{offsetSeconds:34.3,roundTripSeconds:.3}));
});
test('a changed offset or uncertain probe invalidates the measurement',()=>{
  assert.throws(()=>verifyClockDrift({offsetSeconds:34},{offsetSeconds:0,roundTripSeconds:.2}),
    {code:'BENCHMARK_ENVIRONMENT_INTERRUPTED'});
  assert.throws(()=>verifyClockDrift({offsetSeconds:34},{offsetSeconds:34,roundTripSeconds:5}),
    {code:'BENCHMARK_ENVIRONMENT_INTERRUPTED'});
});
