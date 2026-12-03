// Use the visualize skill's bundled standalone assets.
import {readFile,writeFile} from 'node:fs/promises';
import {execFileSync} from 'node:child_process';
import {resolve} from 'node:path';
const skillPath=process.env.VISUALIZE_SKILL_PATH;
if(!skillPath)throw new Error('Set VISUALIZE_SKILL_PATH to the visualize skill directory containing assets/ and scripts/. The prebuilt test-results-browser.html can be served without it.');
const skill=resolve(skillPath);
const fragment=await readFile(new URL('./test-results.html',import.meta.url),'utf8');
try {
  const checked=execFileSync(process.execPath,[resolve(skill,'scripts/chart_check.mjs'),'--stdin'],
    {input:fragment,encoding:'utf8',windowsHide:true,maxBuffer:4000000,stdio:['pipe','pipe','pipe']});
  process.stdout.write(checked);
} catch(error) {
  if(!String(error.stderr).includes('spawnSync python3 ENOENT'))throw error;
  console.log('Bundled checker requires unavailable Python; retaining the payload checks from the builder.');
}
const assets=async file=>readFile(resolve(skill,'assets',file),'utf8');
const css=await assets('visualize.css');
const kit=(await assets('visualize.html')).replace('<!--__INLINE_VISUALIZATION_FRAGMENT__-->',fragment);
const bridge=(await assets('standalone-host-bridge.js')).replaceAll('</script','<'+String.fromCharCode(92)+'/script');
const shell=(await assets('standalone-shell.js')).replaceAll('</script','<'+String.fromCharCode(92)+'/script');
const allowed="blob: data: https://cdnjs.cloudflare.com https://cdn.jsdelivr.net https://esm.sh https://fonts.bunny.net https://fonts.googleapis.com https://fonts.gstatic.com https://unpkg.com";
const component='https://persistent.oaistatic.com/plugins/visualize/';
const csp=["default-src 'none'",`script-src 'unsafe-inline' 'unsafe-eval' 'wasm-unsafe-eval' ${allowed} ${component}`,
  `style-src 'unsafe-inline' ${allowed} ${component}charts/`,`img-src ${allowed}`,`font-src ${allowed}`,
  `media-src ${allowed}`,"worker-src blob:","connect-src blob: data:","frame-src 'none'","object-src 'none'","base-uri 'none'","form-action 'none'"].join('; ');
const escape=text=>text.replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;').replaceAll('"','&quot;').replaceAll("'",'&#x27;');
const frame=(await readFile(new URL('./export-frame.template.html',import.meta.url),'utf8'))
  .replace('@@CSP@@',csp).replace('@@CSS@@',css).replace('@@BRIDGE@@',bridge).replace('@@KIT@@',kit);
const document=(await readFile(new URL('./export-shell.template.html',import.meta.url),'utf8'))
  .replace('@@CSP@@',csp.replace("frame-src 'none'","frame-src 'self'"))
  .replace('@@FRAME@@',escape(frame)).replace('@@SHELL@@',shell);
if(document.includes('@@'))throw new Error('Unresolved export placeholder');
await writeFile(new URL('./test-results-browser.html',import.meta.url),document);
console.log('Exported standalone test-results-browser.html');
