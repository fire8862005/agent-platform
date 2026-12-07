import fs from 'node:fs/promises';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawn} from 'node:child_process';
const here=path.dirname(fileURLToPath(import.meta.url));
const root=path.resolve(here,'../../..');
const output=path.join(root,'samples/mds-assistant/target/codex-routing-structural-fix-20261205/mutations');
const javaHome=process.argv[2] || process.env.JAVA_HOME;
if(!javaHome) throw new Error('Pass JDK 25 home as first argument.');
const xml=await fs.readFile(path.join(root,'samples/mds-assistant/target/surefire-reports/TEST-quick.start.boot.mdsassistant.MdsPlannerRoutingTest.xml'),'utf8');
const classpath=xml.match(/name="java.class.path" value="([^"]+)"/)[1].replaceAll('&amp;','&').replaceAll('&quot;','"');
const main='samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/';
const sourceNames=['MdsTurnContext.java','MdsBusinessQuery.java'];
const originals=Object.fromEntries(await Promise.all(sourceNames.map(async name=>[name,await fs.readFile(path.join(root,main,name),'utf8')])));
const mutations=[
 {id:'baseline'},
 {id:'drop-current-unresolved',file:sourceNames[0],from:'current.unresolved() || current.mentions().size() > 1',to:'current.mentions().size() > 1'},
 {id:'drop-history-unresolved',file:sourceNames[0],from:'parsed.unresolved() || parsed.mentions().size() != 1',to:'parsed.mentions().size() != 1'},
 {id:'cross-capability-global',file:sourceNames[0],from:'globalCapabilities.contains(capabilityId)',to:'true'},
 {id:'skip-global-authorization',file:sourceNames[1],from:'turnContext.authorizesGlobal(proposal.capability())',to:'true'},
 {id:'erase-target-roles',file:sourceNames[0],from:'TargetRole role = roleAt(text, start, end, allowModifier);',to:'TargetRole role = TargetRole.ACTIVE;'},
 {id:'skip-ident-authorization',file:sourceNames[1],from:'!turnContext.authorizesIdent(ident, proposal.capability(), arguments.get("objectType"))',to:'false'},
 {id:'drop-unresolved-bindings',file:sourceNames[0],from:'collectUnresolvedBindings(text, rule, facts, consumed);',to:'{}'}
];
function run(exe,args){return new Promise((resolve,reject)=>{const p=spawn(exe,args,{cwd:root,windowsHide:true});let text='';p.stdout.on('data',x=>text+=x);p.stderr.on('data',x=>text+=x);p.on('error',reject);p.on('close',code=>resolve({code,text}));});}
await fs.mkdir(output,{recursive:true});
const rows=[];
for(const mutation of mutations){
 const dir=path.join(output,mutation.id); const classes=path.join(dir,'classes'); await fs.mkdir(classes,{recursive:true});
 const files=[];
 for(const name of sourceNames){let source=originals[name];if(name===mutation.file){if(source.split(mutation.from).length!==2)throw new Error('Mutation anchor must be unique: '+mutation.id);source=source.replace(mutation.from,mutation.to);}const target=path.join(dir,name);await fs.writeFile(target,source,'utf8');files.push(target);}
 const compile=await run(path.join(javaHome,'bin/javac.exe'),['-encoding','UTF-8','-cp',classpath,'-d',classes,...files,path.join(root,'samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsQueryAuthorizationTest.java'),path.join(here,'AuthorizationContractRunner.java')]);
 await fs.writeFile(path.join(dir,'compile.log'),compile.text,'utf8');if(compile.code!==0)throw new Error('Invalid mutant: '+mutation.id);
 const result=await run(path.join(javaHome,'bin/java.exe'),['-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',classes+path.delimiter+classpath,'quick.start.boot.mdsassistant.AuthorizationContractRunner']);
 await fs.writeFile(path.join(dir,'run.log'),result.text,'utf8');
 const contracts=result.text.split(/\r?\n/).filter(x=>x.startsWith('CONTRACT\t')).map(x=>{const [,name,status,error]=x.split('\t');return {name,status,...(error?{error}:{})};});
 if(contracts.length!==9)throw new Error('Runner did not execute all contracts: '+mutation.id);
 const failures=contracts.filter(x=>x.status==='FAIL');
 if(mutation.id==='baseline' && (result.code!==0 || failures.length))throw new Error('Baseline failed.');
 const row={...mutation,exit:result.code,status:mutation.id==='baseline'?'PASS':failures.length?'KILLED':'SURVIVED',contracts};rows.push(row);console.log(row.id+' '+row.status);
 await fs.writeFile(path.join(output,'summary.json'),JSON.stringify({scope:'7 targeted authorization mutations; not a full mutation score',rows},null,2)+'\n','utf8');
}
if(rows.some(x=>x.status==='SURVIVED'))process.exitCode=1;
