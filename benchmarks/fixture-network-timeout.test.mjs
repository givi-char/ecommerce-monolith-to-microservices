import test from 'node:test';
import assert from 'node:assert/strict';
import net from 'node:net';
import {execFile} from 'node:child_process';
import {promisify} from 'node:util';
import {join} from 'node:path';
import {access} from 'node:fs/promises';

test('fixture exits on a silent database handshake without waiting indefinitely', {timeout:30000}, async()=>{
  const jar=process.env.DIAGNOSTIC_JDBC_JAR || join(process.env.USERPROFILE,
    '.m2/repository/com/mysql/mysql-connector-j/9.7.0/mysql-connector-j-9.7.0.jar');
  await access(jar);
  const connections=new Set();
  const server=net.createServer(socket=>{
    connections.add(socket);socket.on('error',()=>{});
    socket.on('close',()=>connections.delete(socket));
    // Intentionally send no MySQL greeting. This is not a database and cannot
    // execute SQL or mutate any real account/product.
  });
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  let failure;
  try {
    await promisify(execFile)('java',['--class-path',jar,'scripts/Benchmark-Fixture.java','seed','1'],{
      timeout:25000,windowsHide:true,maxBuffer:1024*1024,
      env:{...process.env,DIAGNOSTIC_JDBC_URL:`jdbc:mysql://127.0.0.1:${server.address().port}/ecommerce?sslMode=DISABLED`,
        DIAGNOSTIC_DB_PASSWORD:'dummy-timeout-test-only'}
    });
  } catch(error) { failure=error; }
  finally {
    for(const socket of connections)socket.destroy();
    await new Promise(resolve=>server.close(resolve));
  }
  assert.ok(failure,'A silent, non-MySQL server must not be accepted');
  assert.notEqual(failure.killed,true,'The JDBC deadline must exit before the outer process timeout');
  assert.match(failure.stderr,/Communications link failure|Read timed out/);
});
