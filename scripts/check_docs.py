"""检查站点唯一正文、仓库入口链接和模块架构覆盖。"""
from pathlib import Path
from urllib.parse import unquote, urlsplit
from html import unescape
import json
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
REMOTE = 'https://github.com/fire8862005/agent-platform/'
CONTENT = ROOT / 'site/content'
PAGES = sorted(CONTENT.rglob('*.md'))
MODULES = json.loads((ROOT / 'site/data/architecture/modules.json').read_text(encoding='utf-8'))


def prose_lines(text):
    fence = None
    for line in text.splitlines():
        marker = re.match(r'^\s*(' + chr(96) + r'{3,}|~{3,})', line)
        if marker:
            if fence is None:
                fence = marker.group(1)[0]
            elif fence == marker.group(1)[0]:
                fence = None
        elif fence is None:
            yield line


def anchors(file):
    text = file.read_text(encoding='utf-8')
    result = set(re.findall(r'\bid=["\']([^"\']+)', text))
    counts = {}
    for line in prose_lines(text):
        heading = re.match(r'^#{1,6}\s+(.+?)(?:\s+#+)?$', line)
        if not heading:
            continue
        title = re.sub(r'<[^>]*>', '', heading[1])
        title = re.sub(r'!?\[([^\]]+)\]\([^)]*\)', r'\1', title)
        title = unescape(title).lower().replace(chr(96), '').replace('*', '')
        slug = ''.join(c for c in title if c.isalnum() or c in '_- ')
        slug = slug.replace(' ', '-')
        count = counts.get(slug, 0)
        counts[slug] = count + 1
        result.add(slug + (f'-{count}' if count else ''))
    return result


sources = sorted({ROOT / 'README.md', *ROOT.glob('docs/**/*.md'),
                  *ROOT.glob('agent-platform-*/README.md'),
                  *ROOT.glob('samples/*/README.md'), *ROOT.glob('samples/*/evals/README.md'),
                  ROOT / 'AGENTS.md', ROOT / 'site/README.md', ROOT / 'site/AGENTS.md', *PAGES})
missing, bad_anchors = [], []
anchor_cache = {}
for source in sources:
    if not source.exists():
        continue
    relative = source.relative_to(ROOT).as_posix()
    historical = relative.startswith(('docs/session/', 'docs/validation/'))
    for line in prose_lines(source.read_text(encoding='utf-8')):
        for match in re.finditer(r'\]\(([^\s)]+)\)', line):
            raw = match[1]
            parsed = urlsplit(raw)
            if raw.startswith(REMOTE + 'blob/main/') or raw.startswith(REMOTE + 'tree/main/'):
                target = ROOT / unquote(parsed.path.split('/main/', 1)[1])
            elif parsed.scheme or raw.startswith(('/', '{{')):
                continue
            elif parsed.path:
                target = (source.parent / unquote(parsed.path)).resolve()
            else:
                target = source
            if not target.exists():
                missing.append({'source': relative, 'link': raw})
            elif parsed.fragment and target.suffix == '.md' and not historical:
                if target not in anchor_cache:
                    anchor_cache[target] = anchors(target)
                if unquote(parsed.fragment) not in anchor_cache[target]:
                    bad_anchors.append({'source': relative, 'link': raw})

problems = []
for document in ROOT.glob('docs/**/*.md'):
    relative = document.relative_to(ROOT).as_posix()
    if relative != 'docs/todo.md' and not relative.startswith(('docs/session/', 'docs/validation/')):
        problems.append('读者正文应放入 site/content/：' + relative)
for document in PAGES:
    body = document.read_text(encoding='utf-8')
    if re.search(r'/blob/main/docs/(session|validation)/', body):
        problems.append('内部过程记录不能进入读者站点：' + document.relative_to(ROOT).as_posix())
    if '源文档：' in body:
        problems.append('站点仍有重复来源页尾：' + document.relative_to(ROOT).as_posix())
for document in [ROOT / 'site/README.md', *ROOT.glob('agent-platform-*/README.md'), *ROOT.glob('samples/*/README.md'), *ROOT.glob('samples/*/evals/README.md')]:
    if len(document.read_text(encoding='utf-8').splitlines()) > 5:
        problems.append('模块或样例 README 只保留站点入口：' + document.relative_to(ROOT).as_posix())
for scenario in json.loads((ROOT / 'scripts/scenarios.json').read_text(encoding='utf-8')):
    guide = (ROOT / scenario['guide']).resolve()
    if not guide.is_relative_to(CONTENT.resolve()) or not guide.is_file():
        problems.append('场景验收入口应指向站点正文：' + scenario['id'])
actual = {p.name.removeprefix('agent-platform-') for p in ROOT.glob('agent-platform-*') if (p / 'pom.xml').is_file()}
if actual != {item['id'] for item in MODULES}:
    problems.append('模块架构目录与 Maven 模块不一致')
for item in MODULES:
    document = CONTENT / 'docs/architecture/modules' / (item['id'] + '.md')
    if not document.is_file():
        problems.append('缺少模块正文：' + item['id'])
        continue
    pom = ET.parse(ROOT / ('agent-platform-' + item['id']) / 'pom.xml')
    ns = {'m': 'http://maven.apache.org/POM/4.0.0'}
    body = document.read_text(encoding='utf-8')
    for dependency in pom.findall('./m:dependencies/m:dependency', ns):
        scope = dependency.find('m:scope', ns)
        if scope is not None and scope.text == 'test':
            continue
        artifact = dependency.find('m:artifactId', ns).text
        if artifact not in body:
            problems.append('模块正文缺少直接依赖：' + item['id'] + ': ' + artifact)
    for suffix in ('', '-dark'):
        image = ROOT / 'site/static/images/architecture' / (item['id'] + suffix + '.svg')
        if not image.is_file():
            problems.append('缺少模块图：' + image.name)
        else:
            ET.parse(image)

report = {'markdown_files': len(sources), 'site_pages': len(PAGES), 'modules': len(MODULES),
          'missing_links': missing, 'missing_anchors': bad_anchors, 'problems': problems}
output = ROOT / 'target/document-validation.json'
output.parent.mkdir(parents=True, exist_ok=True)
output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
print(json.dumps(report, ensure_ascii=False, indent=2))
if missing or bad_anchors or problems:
    raise SystemExit(1)
