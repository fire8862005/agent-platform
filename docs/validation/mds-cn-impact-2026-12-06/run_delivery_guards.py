import json, subprocess, sys, re, difflib
from pathlib import Path
ROOT = next(p for p in Path(__file__).resolve().parents if (p/'pom.xml').is_file() and (p/'samples/mds-assistant').is_dir())
PROOF=ROOT/'docs/validation/mds-cn-impact-2026-12-06'
manifest=json.loads((PROOF/'action-log.json').read_text(encoding='utf-8'))[0]['baselineSha256']
new=['samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCnImpactOverview.java','samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCnImpactReport.java','samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsCnImpactOverviewTest.java']
files=list(manifest)+new
result=subprocess.run(['git','diff','--check'],cwd=ROOT,capture_output=True,encoding='utf-8')
violations=[]
for name in files:
    original=ROOT/'target/mds-cn-impact-2026-12-06/before'/name
    before=original.read_text(encoding='utf-8').splitlines() if original.exists() else []
    after=(ROOT/name).read_text(encoding='utf-8').splitlines()
    for tag,i1,i2,j1,j2 in difflib.SequenceMatcher(a=before,b=after).get_opcodes():
        if tag in ('replace','insert'):
            for index,line in enumerate(after[j1:j2],j1+1):
                if line.rstrip()!=line: violations.append(f'{name}:{index}: trailing whitespace')
staged=subprocess.run(['git','diff','--cached','--name-only'],cwd=ROOT,capture_output=True,encoding='utf-8',check=True).stdout
(PROOF/'diff-check.log').write_text(f'git diff --check: exit {result.returncode}\n'+result.stdout+result.stderr+f'new/changed-line whitespace violations: {len(violations)}\n'+'\n'.join(violations)+'\nstaged files: '+(staged.strip() or '(none)')+'\n',encoding='utf-8',newline='\n')
assert result.returncode==0 and not violations and not staged.strip()
files.extend(str(p.relative_to(ROOT)) for p in PROOF.rglob('*') if p.is_file() and p.name not in ('encoding.log',))
command=[sys.executable,str(Path.home()/'.agents/tools/encoding_guard/encoding_guard.py'),'--check-question-runs',*files]
result=subprocess.run(command,cwd=ROOT,capture_output=True,encoding='utf-8')
(PROOF/'encoding.log').write_text(result.stdout+result.stderr+f'\nexit: {result.returncode}\n',encoding='utf-8',newline='\n')
print(f'encoding_guard exit={result.returncode}, requested files={len(files)}, whitespace violations={len(violations)}')
sys.exit(result.returncode)
