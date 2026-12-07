"""Recheck this delivery without model or MDS calls; preserve the existing worktree."""
import difflib
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from urllib.parse import unquote
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[3]
EVIDENCE = Path(__file__).resolve().parent
RUN = ROOT / 'target/mds-history-closeout-20261206'
assert EVIDENCE.is_relative_to(ROOT) and RUN.resolve().is_relative_to(ROOT)

def read(p):
    return p.read_text(encoding='utf-8-sig')

def write_json(p, value):
    p.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')

def sha(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()

baseline = json.loads(read(RUN / 'baseline-sha256.json'))
changed_docs = []
patch = []
for name, expected in baseline.items():
    original, current = RUN / 'baseline' / name, ROOT / name
    assert sha(original) == expected, 'Baseline drift: ' + name
    if sha(current) != expected:
        assert name.endswith('.md'), 'Unexpected source/test edit: ' + name
        changed_docs.append(name)
        patch.extend(difflib.unified_diff(read(original).splitlines(True), read(current).splitlines(True),
                                        fromfile='before/' + name, tofile='after/' + name))
(EVIDENCE / 'continuation-change.patch').write_text(''.join(patch), encoding='utf-8', newline='\n')
assert len(changed_docs) == 4
source_files = [name for name in baseline if not name.endswith('.md')]
assert len(source_files) == 10 and all(sha(ROOT / name) == baseline[name] for name in source_files)

regression = read(EVIDENCE / 'full-regression.log')
assert 'BUILD SUCCESS' in regression
counts = re.findall(r'\[(?:INFO|WARNING)\] Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)\s*$', regression, re.M)
total, failures, errors, skipped = map(int, counts[-1])
assert (total, failures, errors, skipped) == (398, 0, 0, 7)
suites = []
for m in re.finditer(r'Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+),.*? -- in (quick\.start\.boot\.mdsassistant\.\w+)', regression):
    n, fail, error, skip = map(int, m.groups()[:4])
    suites.append(dict(name=m[5], tests=n, passed=n-fail-error-skip, failures=fail, errors=error, skipped=skip))
assert sum(s['tests'] for s in suites) == total
assert next(s for s in suites if s['name'].endswith('.MdsRouteHistoryTest'))['passed'] == 79
assert next(s for s in suites if s['name'].endswith('.MdsRelatedSummaryTest'))['passed'] == 9
fixture_log = read(EVIDENCE / 'fixture-export.log')
assert 'BUILD SUCCESS' in fixture_log
assert re.search(r'Tests run: 1, Failures: 0, Errors: 0, Skipped: 0', fixture_log)
frontend = read(EVIDENCE / 'frontend.log')
assert re.search(r'(?:#|\u2139) pass 7\b', frontend) and re.search(r'(?:#|\u2139) fail 0\b', frontend)
fixture = json.loads(read(EVIDENCE / 'planner-fixture.json'))
catalog = next(m['content'] for m in fixture['messages'] if m['content'].startswith('可用能力：'))
ids = re.findall(r'^([a-z]+(?:\.[a-z]+)+):', catalog, re.M)
business_ids = [v for v in ids if v not in ('assistant.capabilities', 'knowledge.qa')]
assert len(business_ids) == len(set(business_ids)) == 26
assert 'route.history' in business_ids and 'assistant.capabilities' in ids
assert not any('diff' in v for v in business_ids)
fixture_sha = sha(EVIDENCE / 'planner-fixture.json')
assert fixture_sha == 'afd37c16fe0cb5e3f665503a78e9317aaaa78779649c1620e2a8187cf1cfa99f'
assert sha(ROOT / 'samples/mds-assistant/target/mds-proposal-eval/planner-fixture.json') == fixture_sha

crap = []
for m in re.finditer(r'^(\w+)\s+(quick\.start\.boot\.mdsassistant\.\S+)\s+(\d+)\s+([\d.]+)%\s+([\d.]+)\s*$', read(EVIDENCE / 'crapper.log'), re.M):
    crap.append(dict(method=m[1], namespace=m[2], complexity=int(m[3]), coverage=float(m[4]), crap=float(m[5])))
assert crap and max(v['crap'] for v in crap) < 10
summary = next(v for v in crap if v['method'] == 'summarizeRelated')
assert summary['crap'] == 7 and summary['coverage'] == 100
history_crap = [v for v in crap if v['namespace'].endswith('.MdsRouteHistory')]
assert history_crap and max(v['crap'] for v in history_crap) == 7
assert 'No duplicate candidates found.' in read(EVIDENCE / 'dryer.log')
coverage = ET.parse(EVIDENCE / 'jacoco.xml').getroot()
history_class = next(c for c in coverage.findall('.//class') if c.attrib['name'].endswith('/MdsRouteHistory'))
coverage_counts = {c.attrib['type']: {k:int(c.attrib[k]) for k in ('missed','covered')} for c in history_class.findall('counter')}
assert coverage_counts['INSTRUCTION']['missed'] == coverage_counts['BRANCH']['missed'] == 0
mutator_log = read(EVIDENCE / 'mutator.log')
mutation_lines = re.findall(r'^(KILLED|SURVIVED|ERROR|UNCOVERED)\s+(.+)$', mutator_log, re.M)
assert len(mutation_lines) == 26 and all(status == 'KILLED' for status, _ in mutation_lines)
assert 'Scan: 49 mutation sites' in read(EVIDENCE / 'mutator-scan.log')
outcomes = []
for m in re.finditer(r'("(?:[^"\\]|\\.)*")\s+:(killed|survived|uncovered)\b', read(EVIDENCE / 'mutations.edn')):
    raw = json.loads(m[1])
    if raw.startswith('['):
        descriptor = json.loads(raw)
        content = (ROOT / descriptor[0]).read_bytes()
        assert content[descriptor[3]:descriptor[4]].decode('utf-8') == descriptor[5]
        outcomes.append(m[2])
assert len(outcomes) == 26 and all(v == 'killed' for v in outcomes)

def anchors(target):
    content = read(target)
    result = set(re.findall(r'<a\s+(?:id|name)=["\x27]([^"\x27]+)', content))
    counts = {}
    fenced = False
    for line in content.splitlines():
        if line.startswith(('~~~', chr(96)*3)):
            fenced = not fenced
            continue
        if fenced:
            continue
        match = re.match(r'^#{1,6}\s+(.+)', line)
        if match:
            heading = re.sub(r'\[([^\]]+)\]\([^)]*\)', r'\1', match[1])
            heading = re.sub(r'[^\w\-\s\u3400-\u9fff]', '', heading.lower()).replace(' ', '-')
            n = counts.get(heading, 0)
            result.add(heading + (f'-{n}' if n else ''))
            counts[heading] = n+1
    return result

docs = [ROOT / n for n in baseline if n.endswith('.md')] + [EVIDENCE / 'README.md']
links, link_failures = [], []
generated_outputs = {EVIDENCE/n for n in ('checks.json', 'links.json', 'encoding.log', 'diff-check.log')}
anchor_cache = {}
for doc in docs:
    content = re.sub(r'(?ms)^(?:~~~|\x60{3}).*?^(?:~~~|\x60{3})[^\n]*', '', read(doc))
    for m in re.finditer(r'(?<!!)\[[^\]\n]+\]\(([^)]+)\)', content):
        link = m[1].strip().strip('<>')
        if re.match(r'^[a-zA-Z]+://|^mailto:', link):
            continue
        address, _, fragment = link.partition('#')
        target = (doc.parent / unquote(address)).resolve() if address else doc
        error = None
        if not target.exists() and target not in generated_outputs:
            error = 'missing_file'
        elif fragment and target.suffix == '.md':
            if target not in anchor_cache:
                anchor_cache[target] = anchors(target)
            if unquote(fragment) not in anchor_cache[target]:
                error = 'missing_anchor'
        row = dict(document=str(doc.relative_to(ROOT)).replace('\\','/'), target=link, error=error)
        links.append(row)
        if error:
            link_failures.append(row)
write_json(EVIDENCE / 'links.json', dict(documents=len(docs), checked=len(links), failures=link_failures))
assert not link_failures, json.dumps(link_failures, ensure_ascii=False)

checks = dict(mds_regression=dict(tests=total, passed=total-failures-errors-skipped, skipped=skipped, failures=failures, errors=errors),
              mds_suites=suites, related_summary_tests=9, route_history_tests=79, frontend_passed=7,
              fixture_export_passed=1, fixture_business_capability_count=len(business_ids), fixture_business_ids=business_ids, fixture_sha256=fixture_sha,
              quality=dict(threshold=10, maximum_crap=max(v['crap'] for v in crap), summarize_related=summary, history_methods=history_crap,
                           history_coverage=coverage_counts, dryer_threshold=0.8, duplicate_candidates=0),
              mutation=dict(scanned=49, executed=26, killed=26, not_executed=23, rerun_in_closeout=False, byte_offsets_match_current_source=True),
              links_checked=len(links), link_failures=link_failures,
              closeout_changed_docs=changed_docs, source_and_test_files_unchanged=source_files,
              source_sha256={n:sha(ROOT/n) for n in source_files}, checked_docs_sha256={str(d.relative_to(ROOT)).replace('\\','/'):sha(d) for d in docs},
              real_model_requested=False, real_mds_requested=False, staged=False, committed=False, pushed=False, deployed=False)
write_json(EVIDENCE / 'checks.json', checks)
result = subprocess.run(['git','diff','--check'], cwd=ROOT, capture_output=True, text=True, encoding='utf-8')
assert result.returncode == 0, result.stdout + result.stderr
white_files = [ROOT/n for n in changed_docs] + [EVIDENCE/'README.md', Path(__file__)]
violations = [f'{p.relative_to(ROOT)}:{i}' for p in white_files for i,l in enumerate(read(p).splitlines(),1) if l.rstrip(' \t') != l]
assert not violations, violations
(EVIDENCE / 'diff-check.log').write_text('git diff --check: exit 0\nnew/changed document and script whitespace violations: 0\n', encoding='utf-8', newline='\n')
actions_path = EVIDENCE/'action-log.json'
actions = [a for a in json.loads(read(actions_path)) if a.get('action') != 'closeout-delivery-checks']
actions.append(dict(action='closeout-delivery-checks', reason='检查脚本复核完整回归、fixture 指纹、CRAP/JaCoCo、dryer 与继承变异的源码字节偏移，核对 7 份文档本地文件/锚点和本次收口差异；10 个相关源码及测试保持接手时内容。运行全局 encoding_guard，所有证据另做严格 UTF-8 解码；不删除有未提交工作的目录。', linksChecked=len(links), changedDocs=changed_docs))
write_json(actions_path, actions)
encoding_files = [ROOT/n for n in changed_docs] + sorted(p for p in EVIDENCE.rglob('*') if p.is_file() and p.name != 'encoding.log')
command = [sys.executable, str(Path.home()/'.agents/tools/encoding_guard/encoding_guard.py'), '--check-question-runs'] + [str(p) for p in encoding_files]
env = dict(os.environ, PYTHONIOENCODING='utf-8')
enc = subprocess.run(command, cwd=ROOT, capture_output=True, encoding='utf-8', env=env)
(EVIDENCE/'encoding.log').write_text('command: '+subprocess.list2cmdline(command)+'\n'+enc.stdout+enc.stderr+f'\nexit: {enc.returncode}\n', encoding='utf-8', newline='\n')
assert enc.returncode == 0, enc.stdout + enc.stderr
strict_files = [ROOT/n for n in changed_docs] + sorted(p for p in EVIDENCE.rglob('*') if p.is_file())
for p in strict_files:
    p.read_bytes().decode('utf-8-sig')
assert all(p.is_file() for p in generated_outputs), 'Missing generated evidence'
checks['utf8_strict_file_count'] = len(strict_files)
checks['encoding_guard_exit'] = enc.returncode
checks['git_diff_check_exit'] = result.returncode
write_json(EVIDENCE/'checks.json', checks)
print(json.dumps({k:checks[k] for k in ('mds_regression','fixture_business_capability_count','fixture_sha256','mutation','links_checked','link_failures','utf8_strict_file_count','encoding_guard_exit','git_diff_check_exit')}, ensure_ascii=False, indent=2))
