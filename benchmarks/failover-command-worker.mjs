// Keep Windows process spawning out of the measured HTTP generator event loop.
import {parentPort} from 'node:worker_threads';
import {execFile} from 'node:child_process';
import {promisify} from 'node:util';
const run=promisify(execFile);
parentPort.on('message',async ({id,command,args,options})=>{
  try{
    if(!['kubectl','docker'].includes(command))throw new Error('Unsupported diagnostic command');
    const result=await run(command,args,options);
    parentPort.postMessage({id,result});
  }catch(error){parentPort.postMessage({id,error:error.message});}
});
