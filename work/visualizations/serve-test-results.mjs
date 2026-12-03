import {createServer} from 'node:http';
import {readFile} from 'node:fs/promises';
const port=Number(process.env.TEST_RESULTS_PORT||8765);
if(!Number.isInteger(port)||port<1024||port>65535)throw new Error('Invalid local port');
const page=new URL('./test-results-browser.html',import.meta.url);
const server=createServer(async(req,res)=>{
  if(!['GET','HEAD'].includes(req.method)){res.writeHead(405);res.end();return;}
  if(req.url==='/health'){
    res.writeHead(200,{'Content-Type':'application/json','Cache-Control':'no-store'});
    res.end(JSON.stringify({service:'ecommerce-thesis-test-results',port,pid:process.pid}));return;
  }
  if(!['/','/test-results.html'].includes(req.url)){res.writeHead(404);res.end();return;}
  try{
    const content=await readFile(page);
    res.writeHead(200,{'Content-Type':'text/html; charset=utf-8','Cache-Control':'no-store','Content-Length':content.length});
    res.end(req.method==='HEAD'?undefined:content);
  }catch{res.writeHead(500);res.end('Cannot read the test dashboard');}
});
server.listen(port,'127.0.0.1',()=>console.log(`http://127.0.0.1:${port}/`));
