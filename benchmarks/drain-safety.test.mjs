import test from 'node:test';
import assert from 'node:assert/strict';
import {execFile} from 'node:child_process';
import {promisify} from 'node:util';
import {mkdir, mkdtemp, writeFile, readFile, rm} from 'node:fs/promises';
import {resolve, join, dirname} from 'node:path';
const run = promisify(execFile);
test('stale load evidence cannot trigger a Pod deletion', async () => {
  await mkdir('benchmarks/results', {recursive: true});
  const directory = await mkdtemp(resolve('benchmarks/results/drain-safety-'));
  const log = join(directory, 'stale.log'), report = join(directory, 'evidence.json');
  try {
    await writeFile(log, '2000-01-01T00:00:00.000Z START order-history 300 RPS 120s\n');
    // No cluster executable is available even if the prerequisite regresses.
    await assert.rejects(run(process.execPath, ['benchmarks/verify-user-drain.mjs', log, report],
      {timeout: 5000, windowsHide: true, env: {...process.env, PATH: directory}}),
      error => error.code === 1);
    const evidence = JSON.parse(await readFile(report, 'utf8'));
    assert.match(evidence.error, /Load start is stale/);
    assert.equal(evidence.completed, false);
    assert.deepEqual(evidence.snapshots, []);
    assert.equal(evidence.victim, undefined);
  } finally {
    assert.equal(dirname(resolve(directory)), resolve('benchmarks/results'));
    await rm(directory, {recursive: true, force: true});
  }
});
