from pathlib import Path
from html.parser import HTMLParser
from urllib.parse import urlsplit, unquote, urljoin
import json
import argparse

ROOT = Path(__file__).resolve().parents[1]
PUBLIC = ROOT / 'site/public'
parser = argparse.ArgumentParser(description='检查 OINK 生产产物中的站内链接、锚点与搜索输出。')
parser.add_argument('--base-url', default='https://fire8862005.github.io/agent-platform/')
args = parser.parse_args()
BASE = args.base_url.rstrip('/') + '/'
PREFIX = urlsplit(BASE).path

class Page(HTMLParser):
    def __init__(self):
        super().__init__()
        self.ids = set()
        self.links = []
        self.images = []
        self.search = []
    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if attrs.get('id'):
            self.ids.add(attrs['id'])
        for key in ('href', 'src', 'data-td-index-src'):
            if attrs.get(key):
                self.links.append((tag, key, attrs[key]))
        if tag == 'img':
            self.images.append(attrs)
        if attrs.get('data-td-index-src'):
            self.search.append(attrs['data-td-index-src'])

pages = {}
for file in PUBLIC.rglob('*.html'):
    parser = Page()
    parser.feed(file.read_text(encoding='utf-8'))
    pages[file.resolve()] = parser
missing = []
anchors = []
for file, page in pages.items():
    relative = file.relative_to(PUBLIC.resolve()).as_posix()
    current_url = BASE + relative
    for tag, key, link in page.links:
        full = urlsplit(urljoin(current_url, link))
        if full.scheme not in ('http', 'https') or full.netloc != urlsplit(BASE).netloc:
            continue
        pathname = unquote(full.path)
        if not pathname.startswith(PREFIX):
            missing.append({'page': relative, 'link': link, 'reason': 'escaped-project-prefix'})
            continue
        target = PUBLIC / pathname.removeprefix(PREFIX)
        if target.is_dir():
            target /= 'index.html'
        if not target.exists():
            missing.append({'page': relative, 'link': link, 'reason': 'not-found'})
        elif full.fragment and target.resolve() in pages and unquote(full.fragment) not in pages[target.resolve()].ids:
            anchors.append({'page': relative, 'link': link, 'reason': 'missing-anchor'})
checks = {
    'html_files': len(pages),
    'content_pages': len(list((ROOT / 'site/content').rglob('*.md'))),
    'image_references': sum(len(p.images) for p in pages.values()),
    'search_index_urls': sorted({u for p in pages.values() for u in p.search}),
    'missing_links': missing,
    'missing_anchors': anchors,
    'llms_index': (PUBLIC / 'llms.txt').exists(),
    'full_text': (PUBLIC / 'docs/llms-full.txt').exists(),
    'navigation_json': (PUBLIC / 'navigation.json').exists(),
}
report = ROOT / 'target/site-validation.json'
report.parent.mkdir(parents=True, exist_ok=True)
report.write_text(json.dumps(checks, ensure_ascii=False, indent=2), encoding='utf-8')
print(json.dumps(checks, ensure_ascii=False, indent=2))
if missing or anchors or not all(checks[key] for key in ('llms_index', 'full_text', 'navigation_json', 'search_index_urls')):
    raise SystemExit(1)
