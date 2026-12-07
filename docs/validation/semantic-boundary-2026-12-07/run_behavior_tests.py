"""Compile isolated current sources and run real JUnit behavior suites; never count compile errors as kills."""
from pathlib import Path
import os, json, subprocess, sys, tempfile, uuid, hashlib
import xml.etree.ElementTree as ET
RUN=Path(__file__).resolve().parent
REPO=RUN.parents[1]
ROOT=Path.cwd()
SOURCES=json.loads((RUN/'sources.json').read_text(encoding='utf-8'))
GROUPS={
 'validator':['quick.start.boot.agentplatform.state.TaskStatePatchProposalValidatorTest','quick.start.boot.agentplatform.state.TaskStatePatchToolSupportTest'],
 'sse':['quick.start.boot.agentplatform.demo.BookingSseEventMapperTest'],
 'prepared':['quick.start.boot.agentplatform.demo.PreparationExampleTest'],
 'routing':['quick.start.boot.agentplatform.demo.DemoProfilesTest'],
 'rag':['quick.start.boot.agentplatform.demo.config.DemoRagConfigurationTest'],
 'mds':['quick.start.boot.mdsassistant.MdsPlannerAuthorizationScopeTest']}
REPORTS=[('agent-platform-app','quick.start.boot.agentplatform.demo.PreparationExampleTest'),('agent-platform-task-state','quick.start.boot.agentplatform.state.TaskStatePatchProposalValidatorTest'),('samples/mds-assistant','quick.start.boot.mdsassistant.MdsPlannerAuthorizationScopeTest'),('samples/booking-agent','quick.start.boot.agentplatform.sample.booking.BookingServiceTest')]
cp=[]
for module,suite in REPORTS:
 report=REPO/module/'target/surefire-reports'/('TEST-'+suite+'.xml')
 props={p.attrib['name']:p.attrib['value'] for p in ET.parse(report).findall('./properties/property')}
 for entry in props['java.class.path'].split(os.pathsep):
  if entry and entry not in cp: cp.append(entry)
launcher=Path('D:/m2/org/junit/platform/junit-platform-launcher/6.0.3/junit-platform-launcher-6.0.3.jar')
if not launcher.is_file(): raise RuntimeError('JUnit launcher missing')
cp.append(str(launcher))
java=Path(os.environ['JAVA_HOME'])/'bin'
def run(group,mutation=None):
 with tempfile.TemporaryDirectory(prefix='semantic-mutant-',dir=RUN) as output:
  output=Path(output)
  sources=[ROOT/p for p in SOURCES]
  if mutation:
   file,old,new=mutation
   text=(REPO/file).read_text(encoding='utf-8')
   if old not in text: raise RuntimeError('mutation target missing: '+old)
   replacement=output/Path(file).name
   replacement.write_text(text.replace(old,new),encoding='utf-8',newline='\n')
   sources=[replacement if str(p).replace(chr(92),'/').endswith(file) else p for p in sources]
  def quote(p): return '"'+str(p).replace(chr(92),'/')+'"'
  args=output/'compile.args'
  args.write_text('-encoding UTF-8 -cp '+quote(os.pathsep.join(cp))+' -d '+quote(output)+'\n'+'\n'.join(quote(p) for p in sources+[RUN/'SemanticMutationRunner.java']),encoding='utf-8',newline='\n')
  compiled=subprocess.run([str(java/'javac.exe'),'@'+str(args)],capture_output=True,encoding='utf-8',errors='replace')
  result=None
  if compiled.returncode==0:
   result=subprocess.run([str(java/'java.exe'),'-Dfile.encoding=UTF-8','-cp',str(output)+os.pathsep+os.pathsep.join(cp),'SemanticMutationRunner',*GROUPS[group]],capture_output=True,encoding='utf-8',errors='replace')
  record={'group':group,'mutation':mutation,'cwd':str(ROOT),'compile_exit':compiled.returncode,'test_exit':None if result is None else result.returncode,'output':compiled.stdout+compiled.stderr+(result.stdout+result.stderr if result else '')}
  audit=RUN/'mutation-audit';audit.mkdir(exist_ok=True)
  (audit/(uuid.uuid4().hex+'.json')).write_text(json.dumps(record,ensure_ascii=False,indent=2),encoding='utf-8',newline='\n')
  print(record['output'])
  return 2 if result is None else result.returncode
if __name__=='__main__':
 sys.exit(run(sys.argv[1]))
