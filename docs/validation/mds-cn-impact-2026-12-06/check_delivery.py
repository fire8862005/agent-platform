import json, re, sys, difflib, hashlib, xml.etree.ElementTree as ET
from pathlib import Path
from urllib.parse import unquote
ROOT = next(p for p in Path(__file__).resolve().parents if (p/'pom.xml').is_file() and (p/'samples/mds-assistant').is_dir())
RUN = ROOT / 'target/mds-cn-impact-2026-12-06'
EVIDENCE = ROOT / 'docs/validation/mds-cn-impact-2026-12-06'
manifest = json.loads((EVIDENCE/'action-log.json').read_text(encoding='utf-8'))[0]['baselineSha256']
files = [*manifest, 'samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCnImpactOverview.java', 'samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsCnImpactOverviewTest.java', 'samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCnImpactReport.java']
patch = []
for name in files:
    original = RUN / 'before' / name
    raw = original.read_bytes() if original.exists() else b''
    if name in manifest and hashlib.sha256(raw).hexdigest() != manifest[name]:
        raise RuntimeError('baseline drift: '+name)
    patch.extend(difflib.unified_diff(raw.decode('utf-8').splitlines(True), (ROOT/name).read_text(encoding='utf-8').splitlines(True), fromfile='before/'+name,tofile='after/'+name))
(EVIDENCE/'change.patch').write_text(''.join(patch),encoding='utf-8',newline='\n')

def anchors(target):
    content = target.read_text(encoding='utf-8')
    result = set(re.findall(r'<a\s+(?:id|name)=["\x27]([^"\x27]+)',content))
    counts = {}; fenced = False
    for line in content.splitlines():
        if line.startswith(('~~~','\x60\x60\x60')): fenced = not fenced
        if fenced: continue
        match = re.match(r'^#{1,6}\s+(.+)',line)
        if not match: continue
        heading = re.sub(r'\[([^\]]+)\]\([^)]*\)',r'\1',match[1])
        heading = re.sub(r'[^\w\-\s\u3400-\u9fff]','',heading.lower()).replace(' ','-')
        n=counts.get(heading,0); result.add(heading+(f'-{n}' if n else '')); counts[heading]=n+1
    return result
links=[]; failures=[]
for name in [n for n in files if n.endswith('.md')] + [str((EVIDENCE/'README.md').relative_to(ROOT)).replace('\\','/')]:
    doc=ROOT/name
    for match in re.finditer(r'(?<!!)\[[^\]\n]+\]\(([^)]+)\)',doc.read_text(encoding='utf-8')):
        link=match[1].strip().strip('<>')
        if re.match(r'^[a-zA-Z]+://|^mailto:',link): continue
        address,_,fragment=link.partition('#')
        target=(doc.parent/unquote(address)).resolve() if address else doc
        error=None
        if not target.exists(): error='missing_file'
        elif fragment and target.suffix=='.md' and unquote(fragment) not in anchors(target): error='missing_anchor'
        row={'document':name,'target':link,'error':error}; links.append(row)
        if error: failures.append(row)
(EVIDENCE/'links.json').write_text(json.dumps({'checked':len(links),'failures':failures},ensure_ascii=False,indent=2)+'\n',encoding='utf-8',newline='\n')
xml=ET.parse(EVIDENCE/'surefire-reports/TEST-quick.start.boot.mdsassistant.MdsCnImpactOverviewTest.xml').getroot()
new_tests={k:int(xml.attrib[k]) for k in ('tests','failures','errors','skipped')}
regression=(EVIDENCE/'full-regression.log').read_text(encoding='utf-8-sig')
counts=re.findall(r'\[(?:INFO|WARNING)\] Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)\s*$',regression,re.M)
total,failed,errors,skipped=map(int,counts[-1])
fixture=json.loads((EVIDENCE/'planner-fixture.json').read_text(encoding='utf-8'))
catalog=next(m['content'] for m in fixture['messages'] if m['content'].startswith('可用能力：'))
ids=re.findall(r'^([a-z]+(?:\.[a-z]+)+):',catalog,re.M)
business_ids=[x for x in ids if x not in ('assistant.capabilities','knowledge.qa')]
mutator=(EVIDENCE/'mutator.log').read_text(encoding='utf-8-sig')
mutations=re.findall(r'^(KILLED|SURVIVED|ERROR|UNCOVERED)\s+(.+)$',mutator,re.M)
strict_files=files+[str(p.relative_to(ROOT)).replace('\\','/') for p in EVIDENCE.rglob('*') if p.is_file()]
for name in strict_files:
    (ROOT/name).read_bytes().decode('utf-8-sig')
frontend=(EVIDENCE/'frontend.log').read_text(encoding='utf-8-sig')
frontend_passed=int(re.search(r'pass (\d+)',frontend)[1])
checks={'new_tests':new_tests,'mds_regression':{'tests':total,'passed':total-failed-errors-skipped,'skipped':skipped,'failures':failed,'errors':errors},'frontend_passed':frontend_passed,'fixture_business_capability_count':len(business_ids),'fixture_sha256':hashlib.sha256((EVIDENCE/'planner-fixture.json').read_bytes()).hexdigest(),'mutations_executed':len(mutations),'mutations_killed':sum(s=='KILLED' for s,_ in mutations),'mutations':mutations,'links_checked':len(links),'link_failures':failures,'utf8_strict_file_count':len(strict_files),'global_encoding_guard_log':'encoding.log','diff_check_log':'diff-check.log','changed_files':files,'source_sha256':{n:hashlib.sha256((ROOT/n).read_bytes()).hexdigest() for n in files}}
(EVIDENCE/'checks.json').write_text(json.dumps(checks,ensure_ascii=False,indent=2)+'\n',encoding='utf-8',newline='\n')
assert 'BUILD SUCCESS' in regression
assert new_tests == {'tests':104,'failures':0,'errors':0,'skipped':0}
assert total==502 and skipped==7 and failed==errors==0
assert frontend_passed==7
assert len(business_ids)==len(set(business_ids))==27 and 'cn.impact.overview' in business_ids
assert len(mutations)>0 and all(s=='KILLED' for s,_ in mutations)
assert (EVIDENCE/'encoding.log').read_text(encoding='utf-8').rstrip().endswith('exit: 0')
assert 'git diff --check: exit 0' in (EVIDENCE/'diff-check.log').read_text(encoding='utf-8')
assert 'violations: 0' in (EVIDENCE/'diff-check.log').read_text(encoding='utf-8')

# Verify the final mutation harness ran real tests, not compilation or entry failures.
audit = json.loads((EVIDENCE/'mutation-audit-summary.json').read_text(encoding='utf-8'))
assert audit['scanned']==57 and audit['selected']==28 and audit['unexecuted']==29
assert audit['audits']==29 and audit['baseline']==1 and audit['killed']==28
assert audit['compileErrors']==0 and audit['allStarted104']
audit_files = list((EVIDENCE/'mutation-audit').glob('*.json'))
assert len(audit_files)==29
for item in audit_files:
    record = json.loads(item.read_text(encoding='utf-8'))
    assert record['compile_exit']==0 and re.search(r'\[\s*104 tests started\s*\]',record['output'])
assert len(mutations)==28
checks['mutation_audit']=audit
for n,digest in audit['baselineSourceSha256'].items():
    assert hashlib.sha256((ROOT/n.replace('\\','/')).read_bytes()).hexdigest()==digest
coverage=ET.parse(EVIDENCE/'jacoco.xml')
checks['new_production_coverage']={}
for item in coverage.findall('.//class'):
    if item.get('name').endswith(('MdsCnImpactOverview','MdsCnImpactReport')):
        counters={c.get('type'):{'missed':int(c.get('missed')),'covered':int(c.get('covered'))} for c in item.findall('counter')}
        assert counters['INSTRUCTION']['missed']==counters['BRANCH']['missed']==0
        checks['new_production_coverage'][item.get('name')]=counters
assert len(checks['new_production_coverage'])==2
contracts = json.loads((EVIDENCE/'action-log.json').read_text(encoding='utf-8'))[1]
external = Path(contracts['externalReadOnlyRoot'])
checks['external_contracts_unchanged'] = all(hashlib.sha256((external/n).read_bytes()).hexdigest()==digest for n,digest in contracts['contractSha256'].items())
assert checks['external_contracts_unchanged']
(EVIDENCE/'checks.json').write_text(json.dumps(checks,ensure_ascii=False,indent=2)+'\n',encoding='utf-8',newline='\n')
print(json.dumps({k:checks[k] for k in ('new_tests','mds_regression','fixture_business_capability_count','mutations_executed','mutations_killed','links_checked','link_failures','utf8_strict_file_count')},ensure_ascii=False,indent=2))
sys.exit(bool(failures))
