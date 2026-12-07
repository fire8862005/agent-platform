"""Compile the two current (possibly mutated) sources into private output, then run the real behavior suite."""
from pathlib import Path
import os
import json
import hashlib
import uuid
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

ROOT = Path.cwd()
RUN = Path(__file__).resolve().parent
REPOSITORY = RUN.parents[1]
report = REPOSITORY / 'samples/mds-assistant/target/surefire-reports/TEST-quick.start.boot.mdsassistant.MdsCnImpactOverviewTest.xml'
properties = {n.attrib['name']:n.attrib['value'] for n in ET.parse(report).findall('./properties/property')}
classpath = properties['java.class.path']
launcher = Path(r'D:/m2/org/junit/platform/junit-platform-launcher/6.0.3/junit-platform-launcher-6.0.3.jar')
if not launcher.is_file():
    raise RuntimeError('Matching JUnit Platform launcher missing')
classpath += os.pathsep + str(launcher)
java_home = Path(os.environ['JAVA_HOME'])
with tempfile.TemporaryDirectory(prefix='cn-impact-', dir=RUN) as output:
    sources = [ROOT / 'samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant' / name
               for name in ('MdsCnImpactOverview.java','MdsCnImpactReport.java')]
    sources.append(RUN/'CnImpactMutationTestRunner.java')
    options = Path(output)/'compile.args'
    def quote(value):
        return '"'+str(value).replace('\\','/')+'"'
    options.write_text('-encoding UTF-8 -cp '+quote(classpath)+' -d '+quote(output)+'\n'+'\n'.join(map(quote,sources)), encoding='utf-8')
    compiled = subprocess.run([str(java_home/'bin/javac.exe'),'-J-Dstdout.encoding=UTF-8','-J-Dstderr.encoding=UTF-8','@'+str(options)], capture_output=True, encoding='utf-8')
    if compiled.returncode:
        print('MUTATION_COMPILE_ERROR\n'+compiled.stdout+compiled.stderr)
        sys.exit(2)
    result = subprocess.run([str(java_home/'bin/java.exe'),'-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',str(output)+os.pathsep+classpath,'CnImpactMutationTestRunner'], capture_output=True, encoding='utf-8')
    print(result.stdout + result.stderr)
    audit = RUN/'mutation-audit'
    audit.mkdir(exist_ok=True)
    record = dict(cwd=str(ROOT), compile_exit=compiled.returncode, test_exit=result.returncode,
                  source_sha256={str(p.relative_to(ROOT)):hashlib.sha256(p.read_bytes()).hexdigest() for p in sources[:2]},
                  output=result.stdout+result.stderr)
    (audit/(uuid.uuid4().hex+'.json')).write_text(json.dumps(record,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    sys.exit(result.returncode)
