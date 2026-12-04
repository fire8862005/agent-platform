import fs from 'node:fs/promises';
import crypto from 'node:crypto';
import path from 'node:path';
const [runDir, fixtureDir, phase='core'] = process.argv.slice(2);
if (!runDir || !fixtureDir) throw new Error('Usage: node retest.mjs <private-run-dir> <private-fixture-dir> [core|timeouts]');
const requestedRun=path.resolve(runDir);
const forbidden=['D:/code/ai/lianghua/runtime_data/warehouse','D:/code/ai/lianghua/runtime_data/warehouse_reconstructed'].map(p=>path.resolve(p).toLowerCase());
if(forbidden.some(p=>requestedRun.toLowerCase()===p||requestedRun.toLowerCase().startsWith(p+path.sep)))throw new Error('Read-only warehouse cannot be a run workspace');
const resolvedRun=await fs.realpath(requestedRun);
if(forbidden.some(p=>resolvedRun.toLowerCase()===p||resolvedRun.toLowerCase().startsWith(p+path.sep)))throw new Error('Resolved workspace is a read-only warehouse');
const allowedTarget=await fs.realpath(path.resolve('samples/mds-assistant/target'));
if(!resolvedRun.toLowerCase().startsWith(allowedTarget.toLowerCase()+path.sep))throw new Error('Run from repository root and use an independent directory under samples/mds-assistant/target');

const read = async p => JSON.parse((await fs.readFile(p,'utf8')).replace(/^\uFEFF/,''));
const tokens=await read(path.join(runDir,'tokens-private.json'));
const fixture=await read(path.join(fixtureDir,'fixture-private.json'));
const sessions=await read(path.join(runDir,'sessions-private.json'));
const endpoint='http://127.0.0.1:8098/mcp', proxy='http://127.0.0.1:18083';
let seq=0; const results=[]; const failures=[];
const secretValues=[...Object.values(tokens),...Object.values(sessions).map(s=>s.token),'LEAK_TOKEN_STAGE0','RAW_STAGE0_SECRET'];
const clean=s=>secretValues.filter(Boolean).reduce((v,k)=>v.replaceAll(k,'[REDACTED]'),s);
const control=async(mode=null)=>{const r=await fetch(proxy+'/_control',{method:'POST',body:JSON.stringify({reset:true,mode})});if(!r.ok)throw new Error('Proxy control failed');};
const counts=async()=> (await (await fetch(proxy+'/_counts')).json()).requests;
async function rpc(method,params,user='a') {const start=Date.now();const r=await fetch(endpoint,{method:'POST',headers:{'Content-Type':'application/json','Accept':'application/json, text/event-stream',...(user?{Authorization:'Bearer '+(tokens[user]||user)}:{})},body:JSON.stringify({jsonrpc:'2.0',id:++seq,method,params}),signal:AbortSignal.timeout(35000)});const raw=await r.text();let body;try{body=JSON.parse(raw);}catch{body={nonJson:raw.slice(0,500)};}return {http:r.status,body,durationMs:Date.now()-start};}
const textOf=r=>(r.body.result?.content||[]).filter(c=>c.type==='text').map(c=>c.text).join('\n');
const projection=r=>{try{return JSON.parse(textOf(r));}catch{return null;}};
function check(ok,message){if(!ok)failures.push(message);return !!ok;}
function summarize(r){const p=projection(r);if(p?.rows)return {http:r.http,isError:r.body.result?.isError??false,projection:{capability:p.capability,source:p.source,displayMode:p.displayMode,total:p.total,rowCount:p.rows.length,rowsSha256:crypto.createHash('sha256').update(JSON.stringify(p.rows)).digest('hex')},durationMs:r.durationMs};return {http:r.http,response:JSON.parse(clean(JSON.stringify(r.body))),durationMs:r.durationMs};}
async function one(id,tool,args,user,expected,mode=null) {await control(mode);const r=await rpc('tools/call',{name:tool,arguments:args},user);const requests=await counts();const p=projection(r);const checks={};if(expected.code)checks.error=check(r.body.result?.isError===true&&p?.code===expected.code,id+': expected JSON '+expected.code);if(expected.success)checks.success=check(r.http===200&&!r.body.result?.isError&&p?.capability===tool&&Array.isArray(p.rows),id+': expected successful projection');if(expected.total!==undefined)checks.total=check(p?.total===expected.total,id+': total mismatch');if(expected.calls!==undefined)checks.calls=check(requests.length===expected.calls,id+': downstream count '+requests.length);if(expected.http)checks.http=check(r.http===expected.http,id+': HTTP '+r.http);if(expected.sdk)checks.sdk=check(r.body.result?.isError===true,id+': SDK validation missing');if(expected.rpcCode)checks.rpc=check(r.body.error?.code===expected.rpcCode,id+': JSON-RPC mismatch');checks.redaction=check(!secretValues.some(v=>v&&JSON.stringify(r.body).includes(v))&&!textOf(r).includes('MPERM_OP_ID'),id+': response secret leak');results.push({id,user:user||'anonymous',tool,...summarize(r),requests,checks});return r;}
if(phase==='core'){
 await control(); const listed=await rpc('tools/list',{});const tools=listed.body.result?.tools||[];check(JSON.stringify(tools.map(t=>t.name).sort())===JSON.stringify(['equipment.master','flow.step.overview']),'L-01 whitelist');check(tools.every(t=>t.inputSchema.type==='object'&&t.inputSchema.additionalProperties===false&&Object.values(t.inputSchema.properties).every(p=>p.type==='string')),'L-01 schemas');results.push({id:'L-01',http:listed.http,tools,requests:await counts()});
 await one('L-02','flow.detail',{ident:fixture.flow},'a',{rpcCode:-32602,calls:0});
 for(const [name,args]of Object.entries({missing:{},number:{ident:123},long:{ident:'X'.repeat(129)},extra:{ident:fixture.equipment,path:'/api/arbitrary'},pattern:{ident:'../etc'}}))await one('L-03-'+name,'equipment.master',args,'a',{sdk:true,calls:0});
 await one('L-04-anonymous','equipment.master',{ident:fixture.equipment},null,{http:401,calls:0});
 await one('L-04-invalid','equipment.master',{ident:fixture.equipment},'invalid-token',{http:401,calls:0});
 const delegationPath=path.join(runDir,'delegations-private.json');const entries=await read(delegationPath);try{const expired=structuredClone(entries);expired[0].expiresAt='2026-01-01T00:00:00Z';await fs.writeFile(delegationPath,JSON.stringify(expired));await one('L-05-transport-expired','equipment.master',{ident:fixture.equipment},'a',{http:401,calls:0});}finally{await fs.writeFile(delegationPath,JSON.stringify(entries));}
 await one('L-06-A','equipment.master',{ident:fixture.equipment},'a',{success:true,total:1,calls:1});
 for(const user of ['b','c'])await one('L-06-'+user.toUpperCase(),'equipment.master',{ident:fixture.equipment},user,{code:'ACCESS_DENIED',calls:1});
 await one('L-10-A','flow.step.overview',{ident:fixture.flow},'a',{success:true,calls:2});
 await one('L-07-B','flow.step.overview',{ident:fixture.flow},'b',{code:'ACCESS_DENIED',calls:2});
 await one('L-07-C','flow.step.overview',{ident:fixture.flow},'c',{code:'ACCESS_DENIED',calls:1});
 await one('L-09-missing-equipment','equipment.master',{ident:fixture.missingEquipment},'a',{success:true,total:0,calls:1});
 await one('L-10-missing-parent','flow.step.overview',{ident:fixture.missingFlow},'a',{success:true,total:0,calls:1});
 for(const code of [401,403,500])await one('L-11-http200-'+code,'equipment.master',{ident:fixture.equipment},'a',{code:code===500?'INTERNAL_ERROR':'ACCESS_DENIED',calls:1},{status:200,body:{code,message:'Bearer LEAK_TOKEN_STAGE0 MPERM_OP_ID RAW_STAGE0_SECRET'}});
 await one('L-11-http503','equipment.master',{ident:fixture.equipment},'a',{code:'INTERNAL_ERROR',calls:1},{status:503,body:{debug:'Bearer LEAK_TOKEN_STAGE0 MPERM_OP_ID RAW_STAGE0_SECRET'}});
 await control();const concurrent=await Promise.all(Array.from({length:32},(_,i)=>rpc('tools/call',{name:i%2?'flow.step.overview':'equipment.master',arguments:{ident:i%2?fixture.flow:fixture.equipment}},i%2?'b':'a')));const reqs=await counts();check(concurrent.every((r,i)=>i%2?r.body.result?.isError===true&&projection(r)?.code==='ACCESS_DENIED':r.body.result?.isError!==true&&projection(r)?.total===1),'L-08 result isolation');check(reqs.length===48&&reqs.filter(r=>r.user==='a').length===16&&reqs.filter(r=>r.user==='b').length===32,'L-08 request isolation');results.push({id:'L-08',concurrency:32,requests:reqs,success:concurrent.filter(r=>!r.body.result?.isError).length,denied:concurrent.filter(r=>projection(r)?.code==='ACCESS_DENIED').length});
 const metrics=await(await fetch('http://127.0.0.1:9098/actuator/prometheus')).text();const lines=metrics.split('\n').filter(l=>l.startsWith('mds_assistant_'));check(lines.some(l=>l.startsWith('mds_assistant_queries_total{')&&l.includes('capability="equipment.master"')&&l.includes('outcome="succeeded"')),'L-13 success metric');check(lines.some(l=>l.startsWith('mds_assistant_queries_total{')&&l.includes('capability="flow.step.overview"')&&l.includes('outcome="denied"')),'L-13 denied metric');check(!secretValues.some(v=>v&&metrics.includes(v))&&!lines.some(l=>/s0qa_|Bearer|MPERM_OP_ID|ident=|username=/.test(l)),'L-13 metric redaction');results.push({id:'L-13',metricLines:lines});await fs.writeFile(path.join(runDir,'metrics-after-core.prom'),metrics);
}else if(phase==='timeouts'){
 await one('L-12-atomic-read-timeout','equipment.master',{ident:fixture.equipment},'a',{code:'INTERNAL_ERROR',calls:1},{delayMs:21500,status:200,body:{code:0,body:{ident:fixture.equipment}}});
 await one('L-12-composite-deadline','flow.step.overview',{ident:fixture.flow},'a',{code:'DEADLINE_EXCEEDED',calls:1},{delayMs:21500,status:200,body:{code:0,body:null}});
}else throw new Error('Unknown phase');
await control();const output={phase,at:new Date().toISOString(),endpoint,identityMode:'LOCAL; real per-user MDS sessions; no production identity claim',failures,results};await fs.writeFile(path.join(runDir,phase+'-results.json'),JSON.stringify(output,null,2)+'\n');console.log(JSON.stringify({phase,cases:results.length,failures},null,2));if(failures.length)process.exitCode=1;
