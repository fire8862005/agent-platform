"""在隔离编译输出执行真实行为测试，记录每次编译及实际启动数量。"""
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
report = REPOSITORY / 'samples/mds-assistant/target/surefire-reports/TEST-quick.start.boot.mdsassistant.MdsQueryContractTest.xml'
properties = {n.attrib['name']: n.attrib['value'] for n in ET.parse(report).findall('./properties/property')}
classpath = properties['java.class.path']
launcher = Path('D:/m2/org/junit/platform/junit-platform-launcher/6.0.3/junit-platform-launcher-6.0.3.jar')
if not launcher.is_file():
    raise RuntimeError('Matching JUnit Platform launcher missing')
classpath += os.pathsep + str(launcher)
java_home = Path(os.environ['JAVA_HOME'])
names = ['MdsQueryContract', 'MdsCapabilityCatalog', 'MdsObjectType', 'MdsMasterData']
sources = [ROOT / ('samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/'+name+'.java') for name in names]
with tempfile.TemporaryDirectory(prefix='contract-mutation-', dir=RUN) as output:
    options = Path(output) / 'compile.args'
    def quote(value):
        return '"' + str(value).replace(chr(92), '/') + '"'
    options.write_text('-encoding UTF-8 -cp ' + quote(classpath) + ' -d ' + quote(output) + '\n' + '\n'.join(map(quote, sources+[RUN/'ContractMutationTestRunner.java'])), encoding='utf-8', newline='\n')
    compiled = subprocess.run([str(java_home/'bin/javac.exe'), '-J-Dstdout.encoding=UTF-8', '-J-Dstderr.encoding=UTF-8', '@'+str(options)], capture_output=True, encoding='utf-8')
    result = None
    if compiled.returncode == 0:
        result = subprocess.run([str(java_home/'bin/java.exe'), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', str(output)+os.pathsep+classpath, 'ContractMutationTestRunner'], capture_output=True, encoding='utf-8')
    audit = RUN / 'mutation-audit'
    audit.mkdir(exist_ok=True)
    record = dict(cwd=str(ROOT), expected_suite_size=1241, compile_exit=compiled.returncode,
                  test_exit=None if result is None else result.returncode,
                  source_sha256={p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in sources},
                  output=compiled.stdout+compiled.stderr+(result.stdout+result.stderr if result else ''))
    (audit/(uuid.uuid4().hex+'.json')).write_text(json.dumps(record, ensure_ascii=False, indent=2)+'\n', encoding='utf-8', newline='\n')
    print(record['output'])
    sys.exit(2 if result is None else result.returncode)
