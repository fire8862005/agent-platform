import fs from 'node:fs/promises';
import path from 'node:path';
import crypto from 'node:crypto';
const [runArg, fixtureArg] = process.argv.slice(2);
if (!runArg || !fixtureArg) throw new Error('Usage: credential-stage0-retest.mjs <runDir> <fixtureDir>');
const runDir = await fs.realpath(path.resolve(runArg));
const target = await fs.realpath(path.resolve('samples/mds-assistant/target'));
const root = await fs.realpath(process.cwd());
const forbidden = ['D:/code/ai/lianghua/runtime_data/warehouse', 'D:/code/ai/lianghua/runtime_data/warehouse_reconstructed'].map(p => path.resolve(p).toLowerCase());
if (!runDir.toLowerCase().startsWith(target.toLowerCase() + path.sep) || forbidden.some(p => runDir.toLowerCase() === p || runDir.toLowerCase().startsWith(p + path.sep))) throw new Error('Use an independent project target workspace');
const read = async file => JSON.parse((await fs.readFile(file, 'utf8')).replace(/^\uFEFF/, ''));
const fixture = await read(path.join(path.resolve(fixtureArg), 'fixture-private.json'));
const tokens = await read(path.join(runDir, 'mcp-tokens-private.json'));
const delegations = await read(path.join(runDir, 'delegations-private.json'));
const sha = value => crypto.createHash('sha256').update(value).digest('hex');
const canonical = value => JSON.stringify(normalize(value));
function normalize(value) { if (Array.isArray(value)) return value.map(normalize); if (value && typeof value === 'object') return Object.fromEntries(Object.keys(value).sort().map(key => [key, normalize(value[key])])); return value; }
const projection = value => ({capability:value.capability,source:value.source,displayMode:value.displayMode,total:value.total,rows:value.rows});
const summary = value => value ? {capability:value.capability,source:value.source,displayMode:value.displayMode,total:value.total,rowCount:value.rows.length,rowsSha256:sha(canonical(value.rows))} : null;
const results = [], failures = [], cleanup = [];
let rpcId = 0;
function client() { const jar = {}; return {jar, request: async (url, options = {}) => { const origin = new URL(url).origin; const headers = {...(jar[origin] ? {Cookie:Object.entries(jar[origin]).map(([key,value]) => key+'='+value).join('; ')} : {}), ...(options.headers || {})}; const response = await fetch(url,{...options,headers,redirect:'manual'}); for (const cookie of response.headers.getSetCookie()) { const pair=cookie.split(';')[0], index=pair.indexOf('='); jar[origin] ||= {}; jar[origin][pair.slice(0,index)] = pair.slice(index+1); } return response; }}; }
async function save() { const safe = {at:new Date().toISOString(),scope:'Real MaxKey/OIDC MDS-ticket issuance and real MDS/MCP per-user authorization; Web planner result comparison remains blocked by the 90-second timeout',failures,results,cleanup}; await fs.writeFile(path.join(runDir,'credential-stage0-results.json'),JSON.stringify(safe,null,2)+'\n',{encoding:'utf8',mode:0o600}); }
async function writeDelegations(value) { const file=path.join(runDir,'delegations-private.json'), temp=file+'.tmp'; await fs.writeFile(temp,JSON.stringify(value,null,2)+'\n',{encoding:'utf8',mode:0o600}); await fs.rename(temp,file); }
async function proxyControl() { const response=await fetch('http://127.0.0.1:18083/_control',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({reset:true})}); if(!response.ok) throw new Error('Proxy control unavailable'); }
for (const [index,user] of fixture.users.entries()) {
 const browser=client(); let ticket=null, webSession=false; const userResult={user:user.key,checks:{}};
 try {
  const web='http://127.0.0.1:8095', maxkey='http://127.0.0.1:8096';
  const launch=await browser.request(web+'/oauth2/authorization/mds');
  const authUrl=launch.headers.get('location'); if(launch.status!==302||!authUrl) throw new Error('MDS OIDC launch failed');
  const init=await(await browser.request(maxkey+'/sign/login/get')).json();
  const login=await(await browser.request(maxkey+'/sign/login/signin',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({username:user.username,password:user.password,authType:'normal',state:init.data.state})})).json();
  if(!login.data?.token) throw new Error('MaxKey login failed');
  await browser.request(authUrl); browser.jar[maxkey].congress=login.data.token;
  const authorized=await browser.request(authUrl); if(authorized.status!==200) throw new Error('MDS OIDC authorization failed');
  const approval=await(await browser.request(maxkey+'/sign/authz/oauth/v20/authorize/approval',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:new URLSearchParams({user_oauth_approval:'true','scope.openid':'true','scope.profile':'true'}).toString()})).json();
  if(typeof approval.data!=='string') throw new Error('MDS OIDC approval failed');
  const callback=await browser.request(approval.data); if(callback.status!==302) throw new Error('MDS OIDC callback failed'); webSession=true;
  const issue=await browser.request(web+'/mds/session',{method:'POST',headers:{Origin:'http://127.0.0.1:3000','Content-Type':'application/json'},body:'{}'});
  const issued=await issue.json(); ticket=issued.access_token;
  if(issue.status!==200||typeof ticket!=='string'||!ticket) throw new Error('Web MDS ticket issuance failed');
  const ticketHash=sha('Bearer '+ticket); userResult.login={loginCode:login.code,authorizedHttp:authorized.status,callbackHttp:callback.status,ticketHttp:issue.status,ticketHash:ticketHash};
  for (const kind of ['equipment','flow']) {
   await proxyControl();
   const localEntries=structuredClone(delegations); localEntries[index].resource='mds-stage0-retest'; localEntries[index].headers={...(localEntries[index].headers||{}),Authorization:'Bearer '+ticket}; localEntries[index].expiresAt=new Date(Date.now()+10*60*1000).toISOString(); await writeDelegations(localEntries);
   const tool=kind==='equipment'?'equipment.master':'flow.step.overview'; const ident=kind==='equipment'?fixture.equipment:fixture.flow;
   const mcpResponse=await fetch('http://127.0.0.1:8098/mcp',{method:'POST',headers:{'Content-Type':'application/json','Accept':'application/json, text/event-stream',Authorization:'Bearer '+tokens[user.key]},body:JSON.stringify({jsonrpc:'2.0',id:++rpcId,method:'tools/call',params:{name:tool,arguments:{ident}}})});
   const mcp=await mcpResponse.json(); const text=mcp.result?.content?.find(value=>typeof value.text==='string')?.text; let data=null; try{data=JSON.parse(text);}catch{}
   const counts=await(await fetch('http://127.0.0.1:18083/_counts')).json(); const requests=counts.requests.filter(request=>request.path!=='/internal/maxkey/session');
   const expectedCalls=user.key==='c'&&kind==='flow'?1:kind==='flow'?2:1;
   const expectedSuccess=user.key==='a';
   const credentialPass=requests.length===expectedCalls&&requests.every(request=>request.user===user.key&&request.authorizationSha256===ticketHash);
   const outcomePass=expectedSuccess?!mcp.result?.isError&&data?.capability===tool:user.key==='b'&&kind==='flow'?Boolean(mcp.result?.isError)&&data?.code==='ACCESS_DENIED':Boolean(mcp.result?.isError)&&data?.code==='ACCESS_DENIED';
   const record={id:'CREDENTIAL-'+user.key+'-'+kind,user:user.key,kind,webTicketBound:true,expectedCalls,requests:requests.map(request=>({path:request.path,user:request.user,permission:request.permission,authorizationSha256:request.authorizationSha256})),mcp:{http:mcpResponse.status,isError:mcp.result?.isError===true,errorCode:mcp.result?.isError?data?.code||null:null,projection:mcp.result?.isError?null:summary(data)},checks:{sameWebCredential:credentialPass,expectedOutcome:outcomePass}};
   if(!credentialPass) failures.push(record.id+' credential/identity/request-count mismatch'); if(!outcomePass) failures.push(record.id+' authorization outcome mismatch'); results.push(record); userResult.checks[kind]=record.checks; console.log(JSON.stringify({id:record.id,checks:record.checks,requestCount:requests.length})); await save();
  }
 } catch(error) { failures.push('User '+user.key+':'+error.name); console.log(JSON.stringify({user:user.key,error:error.name,code:error.cause?.code||error.code||null})); }
 finally {
  let logoutHttp=null, revokedHttp=null;
  if(webSession) { try { const logout=await browser.request('http://127.0.0.1:8095/logout',{method:'POST'}); logoutHttp=logout.status; await logout.text(); } catch {} }
  if(ticket) { try { const response=await fetch('http://127.0.0.1:8082/api/EQ01/SvcGetObjectInfo',{method:'POST',headers:{'Content-Type':'application/json',Authorization:'Bearer '+ticket,MPERM_OP_ID:'Equipment_Search'},body:JSON.stringify({ident:fixture.equipment})}); revokedHttp=response.status; await response.text(); } catch {} }
  cleanup.push({user:user.key,logoutHttp,revokedTicketHttp:revokedHttp}); await save();
 }
}
await writeDelegations([]);
if(results.length!==fixture.users.length*2) failures.push('Expected two credential checks per existing test principal');
await save(); console.log(JSON.stringify({cases:results.length,failures})); if(failures.length) process.exitCode=1;
