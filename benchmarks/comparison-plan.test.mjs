import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import {validatePlan, buildSchedule, arrivalAt, requestShape, validPayload} from './comparison-plan.mjs';
const plan = validatePlan(JSON.parse(await readFile(new URL('./comparison-profiles.json', import.meta.url))));
test('spike arrivals change immediately, conserve offered traffic and have no hidden warmup gaps', () => {
  const stages = buildSchedule(plan.profiles.find(p => p.name === 'spike'));
  assert.equal(stages.reduce((sum, s) => sum + s.planned, 0), 41500);
  assert.equal(arrivalAt(stages[1], 0), 20000);
  assert.ok(Math.abs(arrivalAt(stages[1], 1) - arrivalAt(stages[1], 0) - 1000 / 600) < 1e-8);
  assert.equal(arrivalAt(stages[2], 0), 80000);
  assert.equal(stages[2].endMs, 170000);
});
test('both architectures receive the same deterministic mix, IDs and page sizes', () => {
  const stage = plan.profiles.find(p => p.name === 'ramp').stages[0];
  const shapes = Array.from({length: 100}, (_, i) => requestShape(plan, stage, i));
  assert.equal(shapes.filter(s => s.pageSize).length, 20);
  assert.deepEqual(shapes, Array.from({length: 100}, (_, i) => requestShape(plan, stage, i)));
  const heavy = plan.profiles.find(p => p.name === 'memory-pages').stages[1];
  assert.equal(requestShape(plan, heavy, 149).pageSize, 100);
  assert.match(requestShape(plan, heavy, 149).route, /page=149&size=100/);
});
test('database-detail profile bypasses the product cache with identical deterministic IDs', () => {
  const stage = plan.profiles.find(p => p.name === 'database-detail').stages[1];
  const first = requestShape(plan, stage, 0), second = requestShape(plan, stage, 1);
  assert.match(first.route, /^\/api\/v1\/products\/\d+\?fresh=true$/);
  assert.notEqual(first.expectedId, second.expectedId);
  assert.equal(validPayload(JSON.stringify({id:first.expectedId}), first), true);
  assert.equal(validPayload(JSON.stringify({data:{id:first.expectedId}}), first), true);
  assert.equal(validPayload(JSON.stringify({id:first.expectedId + 1}), first), false);
});
test('fast wrong responses fail and legacy envelopes preserve the same payload contract', () => {
  const shape = {expectedId: 7};
  assert.equal(validPayload('{"id":7}', shape), true);
  assert.equal(validPayload('{"data":{"id":7}}', shape), true);
  assert.equal(validPayload('{"id":8}', shape), false);
  assert.equal(validPayload('{"content":[{"id":1}]}', {pageSize: 100}), false);
  const invalid = structuredClone(plan); invalid.profiles[0].stages[0].pageSize = 1000;
  assert.throws(() => validatePlan(invalid));
});
