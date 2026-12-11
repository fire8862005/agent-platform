"""从模块图示目录生成可编辑的明暗 SVG；不依赖图形服务。"""
from pathlib import Path
from html import escape
import argparse
import json
import unicodedata
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT / 'site/static/images/architecture'
CATALOG = ROOT / 'site/data/architecture/modules.json'
COLORS = {'teal': ('#16786a', '#78d1bd'), 'blue': ('#376ab2', '#8eb9fa'),
          'amber': ('#9a651e', '#edbd73'), 'violet': ('#7755ad', '#bea5ed')}


def text_width(text, size):
    return sum(1 if unicodedata.east_asian_width(c) in 'WF' else .56 for c in text) * size


def wrap(text, width, size):
    lines, line = [], ''
    for character in text:
        if line and text_width(line + character, size) > width:
            lines.append(line)
            line = ''
        line += character
    if line:
        lines.append(line)
    return lines


class Drawing:
    def __init__(self, title, description, width, height, dark=False):
        self.dark = dark
        self.width, self.height = width, height
        self.bg = '#101e24' if dark else '#f4f8f7'
        self.card = '#192c33' if dark else '#ffffff'
        self.ink = '#e6f2ee' if dark else '#183c37'
        self.muted = '#a5bbb8' if dark else '#607d77'
        self.border = '#344b50' if dark else '#d6e4df'
        self.accent = COLORS['teal'][dark]
        self.parts = [f'<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" viewBox="0 0 {width} {height}" role="img" aria-labelledby="title desc">',
                      f'<title id="title">{escape(title)}</title><desc id="desc">{escape(description)}</desc>',
                      f'<defs><marker id="arrow" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse"><path d="M 0 0 L 10 5 L 0 10 z" fill="{self.accent}"/></marker></defs>',
                      f'<rect width="{width}" height="{height}" rx="24" fill="{self.bg}"/>',
                      '<g font-family="Microsoft YaHei, PingFang SC, Noto Sans CJK SC, sans-serif">']

    def rect(self, x, y, w, h, fill=None, stroke=None, radius=16, dash=False):
        self.parts.append(f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{radius}" fill="{fill or self.card}" stroke="{stroke or self.border}" stroke-width="1.5"' + (' stroke-dasharray="6 5"' if dash else '') + '/>')

    def text(self, x, y, text, size=20, color=None, weight=400):
        self.parts.append(f'<text x="{x}" y="{y}" font-size="{size}" font-weight="{weight}" fill="{color or self.ink}">{escape(str(text))}</text>')

    def lines(self, x, y, text, width, size=20, color=None, gap=None):
        for index, line in enumerate(wrap(text, width, size)):
            self.text(x, y + index * (gap or size * 1.5), line, size, color)

    def arrow(self, coordinates, dashed=False):
        points = ' '.join(f'{x},{y}' for x, y in coordinates)
        self.parts.append(f'<polyline points="{points}" fill="none" stroke="{self.accent}" stroke-width="2" stroke-linejoin="round" marker-end="url(#arrow)"' + (' stroke-dasharray="6 5"' if dashed else '') + '/>')

    def end(self):
        return '\n'.join(self.parts + ['</g></svg>']) + '\n'


def module_diagram(item, index, dark):
    drawing = Drawing(item['title'] + '架构', item['role'] + item['boundary'], 1200, 865, dark)
    accent = COLORS[item['color']][dark]
    drawing.text(50, 43, f'MODULE {index:02d}  /  {item["en"]}', 17, accent, 600)
    drawing.text(50, 103, item['title'], 42, weight=700)
    drawing.text(50, 146, 'agent-platform-' + item['id'], 22, drawing.muted)
    drawing.rect(1018, 48, 132, 47, fill=drawing.bg, stroke=accent, radius=23)
    drawing.text(1040, 79, '模块详解', 20, accent, 600)
    drawing.text(50, 204, item['lane'], 20, accent, 600)
    for column, (title, symbol, body) in enumerate(item['flow']):
        x = 50 + column * 377
        drawing.rect(x, 233, 346, 185, stroke=accent if column == 1 else None)
        drawing.text(x + 23, 261, f'0{column+1}', 15, accent, 700)
        drawing.text(x + 23, 298, title, 25, weight=600)
        code_size = min(19, 300 / max(text_width(symbol, 1), 1))
        drawing.text(x + 23, 331, symbol, code_size, accent, 500)
        drawing.lines(x + 23, 368, body, 298, 19, drawing.muted, 28)
        if column < 2:
            drawing.arrow([(x + 350, 324), (x + 370, 324)])
    drawing.text(50, 477, '配套能力', 20, accent, 600)
    drawing.text(170, 477, '围绕主流程组合使用', 18, drawing.muted)
    for column, (title, symbol, body) in enumerate(item['supports']):
        x = 50 + column * 377
        drawing.rect(x, 504, 346, 183)
        drawing.text(x + 23, 547, title, 24, weight=600)
        code_size = min(18, 300 / max(text_width(symbol, 1), 1))
        drawing.text(x + 23, 580, symbol, code_size, accent)
        drawing.lines(x + 23, 621, body, 298, 19, drawing.muted, 28)
    drawing.rect(50, 728, 1100, 86, fill=drawing.bg, dash=True)
    drawing.text(72, 758, '接入边界', 17, accent, 600)
    drawing.lines(72, 791, item['boundary'], 1056, 18, drawing.muted, 26)
    drawing.text(50, 842, '阅读顺序  01 → 02 → 03     ·     具体依赖与接线见模块正文', 16, drawing.muted)
    return drawing.end()


def overview(dark):
    d = Drawing('Agent Platform 系统总览', '业务应用、可信身份、执行治理、公开交付、会话、知识、任务、核心契约与 MCP 连接的协作关系。', 1200, 1210, dark)
    d.text(40, 45, 'THE ARCHITECTURE AT A GLANCE', 17, d.accent, 600)
    d.text(40, 104, '一条执行主线，按需组合能力。', 40, weight=700)
    d.text(40, 146, '先看业务与执行，再展开模块内部结构。', 22, d.muted)
    d.rect(40, 183, 1120, 132)
    d.text(64, 222, '01  业务应用与装配', 25, weight=600)
    d.text(64, 260, 'app / samples', 22, d.accent, 600)
    d.text(460, 225, '登录与资源授权 · Prompt 与工具 · 领域流程', 23)
    d.text(460, 265, '应用选择执行方式，并装配所需的可选模块', 20, d.muted)
    d.arrow([(600, 316), (600, 359)])
    d.arrow([(160, 316), (160, 359)], True)
    d.arrow([(1040, 316), (1040, 359)], True)
    d.rect(40, 366, 240, 170)
    d.text(60, 404, '可信身份', 26, weight=600)
    d.text(60, 441, 'identity', 22, d.accent)
    d.text(60, 479, 'OIDC · 业务账号', 19, d.muted)
    d.text(60, 510, '下游会话租约', 19, d.muted)
    d.rect(330, 366, 540, 170, stroke=d.accent)
    d.text(354, 404, '02  执行与治理', 27, weight=700)
    d.text(354, 442, 'spring-ai', 23, d.accent, 600)
    d.text(354, 479, 'AgentClient / AgentRuntime → ChatClient', 20)
    d.text(354, 511, '请求准备 · 预算 · 模型 · 受管工具 · 生命周期', 19, d.muted)
    d.rect(920, 366, 240, 170)
    d.text(940, 404, '03  公开交付', 25, weight=600)
    d.text(940, 441, 'web', 22, d.accent)
    d.text(940, 479, '结果投影 · HTTP', 19, d.muted)
    d.text(940, 510, 'SSE · 任务回放', 19, d.muted)
    d.arrow([(283, 450), (323, 450)])
    d.arrow([(873, 450), (913, 450)])
    d.text(40, 590, '按需能力', 22, d.accent, 600)
    d.text(180, 590, '由应用装配，共同参与一次请求或业务流程', 20, d.muted)
    optional = [('会话与历史', 'conversation', '完整文本轮次 · 版本提交'), ('知识发布与检索', 'knowledge-pgvector', '不可变版本 · 发布 CAS · 身份过滤'), ('任务与人工确认', 'task-state', '状态 CAS · 审批 · 幂等 · 事件')]
    for col, (title, name, body) in enumerate(optional):
        x = 40 + col * 377
        d.rect(x, 617, 366 if col == 2 else 346, 143, dash=True)
        d.text(x + 20, 657, title, 24, weight=600)
        d.text(x + 20, 693, name, 21, d.accent)
        d.text(x + 20, 730, body, 17, d.muted)
    d.rect(40, 802, 1120, 95)
    d.text(62, 841, '共享核心契约', 25, weight=600)
    d.text(62, 874, 'core', 21, d.accent, 600)
    d.text(365, 839, '执行关联与事件 · 证据 · 查询目录 · 固定计划 · 有界循环', 22)
    d.text(365, 874, '纯 Java 核心；上层按实际需要使用共同契约', 19, d.muted)
    d.text(40, 949, '外部工具路径', 22, d.accent, 600)
    d.text(230, 949, 'Agent 执行可按请求准备 MCP 工具', 20, d.muted)
    external = [('mcp-client', '按执行连接 · 发现与筛选工具'), ('原生 MCP / mcp-adapter', '独立服务 · 认证与凭据委托'), ('业务 API', '下游授权 · 数据范围 · 业务审计')]
    for col, (title, body) in enumerate(external):
        x = 40 + col * 377
        d.rect(x, 978, 366 if col == 2 else 346, 112)
        d.text(x + 20, 1021, title, 24, weight=600)
        d.text(x + 20, 1061, body, 18, d.muted)
        if col < 2:
            d.arrow([(x + 350, 1034), (x + 370, 1034)])
    d.text(40, 1145, '实线：主调用与交付路径     虚线：应用按场景接入', 19, d.muted)
    d.text(40, 1179, '运行协作视图；Maven 直接依赖在各模块页单独列出。', 17, d.muted)
    return d.end()


def hero(dark):
    d = Drawing('Agent Platform 模块总览', '从业务装配到执行治理、可选机制与外部工具的模块阅读地图。', 640, 660, dark)
    d.text(36, 45, 'AGENT PLATFORM  /  READING MAP', 15, d.accent, 600)
    d.text(36, 90, '先看主线，再读模块。', 30, weight=700)
    rows = [(124, 96, '业务应用', 'app / samples', '登录授权 · 领域流程 · Prompt 与工具'),
            (251, 115, '执行与治理', 'spring-ai', 'AgentClient / AgentRuntime → ChatClient'),
            (397, 94, '共享与交付', 'core · identity · web', '核心契约 · 可信身份 · HTTP / SSE'),
            (519, 99, '按需组合', 'conversation · knowledge-pgvector · task-state', '外部工具：mcp-client → 原生 MCP / mcp-adapter')]
    for y, h, title, code, body in rows:
        d.rect(36, y, 568, h, stroke=d.accent if y == 251 else None)
        d.text(55, y + 31, title, 22, weight=600)
        d.text(55, y + 58, code, 17, d.accent)
        d.text(55, y + 83, body, 15, d.muted)
    for y in (222, 368, 493):
        d.arrow([(320, y), (320, y + 23)], y == 493)
    d.text(36, 646, '总览 → 模块架构 → 场景实践', 15, d.muted)
    return d.end()


def logic_documents(modules):
    """从统一图示数据生成正文片段，保留片段之外的现有内容。"""
    logic = json.loads((ROOT / 'site/data/architecture/logic.json').read_text(encoding='utf-8'))
    if set(logic['modules']) != {item['id'] for item in modules}:
        raise ValueError('逻辑图目录与 Maven 模块不一致')
    begin = '<!-- ARCHITECTURE_LOGIC_START -->'
    end = '<!-- ARCHITECTURE_LOGIC_END -->'
    pages = [(ROOT / 'site/content/docs/architecture/_index.md', logic['overview'], '## 抓住一条主线')]
    pages.extend((ROOT / f'site/content/docs/architecture/modules/{item["id"]}.md',
                  logic['modules'][item['id']], '## 主流程') for item in modules)
    outputs = {}
    for path, entry, anchor in pages:
        parts = [begin, '## 逻辑流程与调用时序', entry.get('intro', ''),
                 '### ' + entry.get('flowTitle', '逻辑流程：分支与校验点'), entry.get('flowIntro', ''),
                 '~~~mermaid' + '\n' + entry['flow'] + '\n~~~',
                 '### ' + entry.get('sequenceTitle', '调用时序：组件怎样交接'), entry.get('seqIntro', ''),
                 '~~~mermaid' + '\n' + entry['sequence'] + '\n~~~']
        if 'extra' in entry:
            parts.extend(['### ' + entry['extraTitle'], entry['extraIntro'],
                          '~~~mermaid' + '\n' + entry['extra'] + '\n~~~'])
        parts.extend([entry['after'], end])
        block = '\n\n'.join(part for part in parts if part) + '\n\n'
        current = path.read_text(encoding='utf-8')
        if begin in current:
            start = current.index(begin)
            finish = current.index(end, start) + len(end)
            updated = current[:start] + block + current[finish:].lstrip('\n')
        else:
            if anchor not in current:
                raise ValueError(f'逻辑图插入位置不存在：{path}')
            updated = current.replace(anchor, block + anchor, 1)
        outputs[path] = updated
    return outputs


def render():
    modules = json.loads(CATALOG.read_text(encoding='utf-8'))
    actual = {p.name.removeprefix('agent-platform-') for p in ROOT.glob('agent-platform-*') if (p / 'pom.xml').exists()}
    if actual != {item['id'] for item in modules}:
        raise ValueError('模块图示目录与当前 Maven 模块不一致')
    outputs = {}
    for dark in (False, True):
        suffix = '-dark' if dark else ''
        outputs[OUTPUT / f'overview{suffix}.svg'] = overview(dark)
        outputs[OUTPUT.parent / f'system-map{suffix}.svg'] = hero(dark)
        for index, item in enumerate(modules, 1):
            outputs[OUTPUT / f'{item["id"]}{suffix}.svg'] = module_diagram(item, index, dark)
    outputs.update(logic_documents(modules))
    return outputs


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check', action='store_true', help='检查 SVG 是否与图示目录一致，不写文件')
    args = parser.parse_args()
    outputs = render()
    stale = []
    for destination, content in outputs.items():
        if destination.suffix == '.svg':
            ET.fromstring(content)
        if args.check:
            if not destination.exists() or destination.read_text(encoding='utf-8') != content:
                stale.append(str(destination.relative_to(ROOT)))
        else:
            destination.parent.mkdir(parents=True, exist_ok=True)
            destination.write_text(content, encoding='utf-8', newline='\n')
    if stale:
        raise SystemExit('图示需要更新：' + ', '.join(stale))
    svg_count = sum(path.suffix == '.svg' for path in outputs)
    page_count = len(outputs) - svg_count
    print(f'{svg_count} SVG + {page_count} diagram pages: ' + ('consistent' if args.check else 'generated'))
