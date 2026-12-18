#!/usr/bin/env python3
"""将仓库内明确列出的接入文档生成同源静态阅读页；仅支持本项目使用的 Markdown 子集。

不执行 Markdown 中的 HTML、脚本或代码，不访问网络。--check 校验生成页与来源一致。
"""
import argparse
import hashlib
import subprocess
import xml.etree.ElementTree as ET
import html
import json
from html.parser import HTMLParser
import re
from pathlib import Path
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'validation-console/src/main/resources/console-assets/docs'
ASSETS = OUT.parent
def load_catalog():
    """目录为显式发布白名单；校验重复、越界及遗漏的专题。"""
    catalog = json.loads((ROOT / 'docs/catalog.json').read_text())
    paths, names = set(), set()
    for group in catalog['groups'] + catalog['moduleGroups']:
        for item in group['items']:
            path = (ROOT / item['path']).resolve()
            if not path.is_relative_to(ROOT) or path.suffix != '.md' or not path.is_file():
                raise ValueError('非法文档来源：' + item['path'])
            if path != ROOT / 'README.md' and path.parent != ROOT / 'docs' and path.name != 'README.md':
                raise ValueError('只发布专题和模块 README：' + item['path'])
            if not re.fullmatch(r'[a-z0-9-]+', item['slug']):
                raise ValueError('非法页面名称：' + item['slug'])
            if path in paths or item['slug'] in names:
                raise ValueError('重复目录项：' + item['path'])
            for field in ('title', 'summary', 'keywords'):
                if not isinstance(item[field], str): raise ValueError('目录字段必须是字符串')
            paths.add(path); names.add(item['slug'])
    missing = set((ROOT / 'docs').glob('*.md')) - paths
    missing |= set(ROOT.glob('validation-*/README.md')) - paths
    if missing: raise ValueError('文档未登记：' + ', '.join(str(p.relative_to(ROOT)) for p in sorted(missing)))
    return catalog

CATALOG = load_catalog()
# 图片也使用固定发布清单；只允许 docs/images 下已提交的 PNG，不读取 URL 指定文件。
IMAGE_SOURCES = {}
for item in CATALOG.get('images', []):
    path = (ROOT / item['path']).resolve()
    if (not path.is_relative_to(ROOT / 'docs/images') or path.suffix != '.png'
            or not re.fullmatch(r'[a-z0-9-]+\.png', item['name'])
            or not path.is_file() or not path.read_bytes().startswith(b'\x89PNG\r\n\x1a\n')):
        raise ValueError('非法文档图片：' + item['path'])
    if path in IMAGE_SOURCES or item['name'] in IMAGE_SOURCES.values():
        raise ValueError('重复文档图片：' + item['path'])
    IMAGE_SOURCES[path] = item['name']
META, SOURCES = {}, {}
for group in CATALOG['groups'] + CATALOG['moduleGroups']:
    for item in group['items']:
        path = ROOT / item['path']
        META[path] = dict(item, group=group['title'])
        SOURCES[path] = item['slug'] + '.html'
        for example in sorted((path.parent / 'docs/examples').glob('*.java')):
            SOURCES[example] = item['slug'] + '-example-' + example.stem.lower() + '.html'
# 仅公开接入文档明确提供的样例，不允许从 URL 拼接读取项目文件。
for path in sorted((ROOT / 'docs/examples/limit-onboarding').iterdir()):
    if path.suffix in {'.java', '.json', '.xml'}:
        SOURCES[path] = 'example-' + path.name.replace('.', '-').lower() + '.html'
for relative in [
    'validation-examples/src/main/java/io/reconcile/examples/BusinessIngressExamples.java',
    'validation-examples/src/main/resources/plans/limit-single.json',
    'validation-sdk-python/docs/examples/limit_capture.py',
    'validation-sdk-python/docs/examples/reconcile.json',
    'validation-sdk-go/docs/examples/limit_go.go',
    'validation-sdk-python/docs/examples/limit_rpc.py',
    'validation-sdk-python/docs/examples/registry_rpc.py',
    'validation-transport-go-rpc/docs/examples/registry/registry_rpc_go.go',
    'validation-transport-go-rpc/docs/examples/limit_rpc_go.go',
    'validation-sdk-go/docs/examples/reconcile-go.json',
]:
    path = ROOT / relative
    SOURCES[path] = 'example-' + path.name.replace('.', '-').lower() + '.html'

def escape(value):
    return html.escape(value, quote=True)

def slug(text):
    text = re.sub(r'[`*_]', '', text).strip().lower()
    text = re.sub(r'[^\w\-\s\u4e00-\u9fff]', '', text)
    return re.sub(r'\s+', '-', text)

def inline(text, source):
    """转义所有正文，只允许代码、强调和安全的本地文档链接。"""
    tokens = []
    pattern = r'`([^`]+)`|\[([^\]]+)\]\(([^)]+)\)|\*\*([^*]+)\*\*'
    pos = 0
    for match in re.finditer(pattern, text):
        tokens.append(escape(text[pos:match.start()]))
        code, label, ref, strong = match.groups()
        if code is not None:
            tokens.append('<code>' + escape(code) + '</code>')
        elif strong is not None:
            tokens.append('<strong>' + escape(strong) + '</strong>')
        else:
            url = urlsplit(ref)
            target = (source.parent / unquote(url.path)).resolve() if url.path else source
            if ref in {"/contracts/openapi.json", "/contracts/evidence.schema.json", "/contracts/conformance-vectors.json"}:
                tokens.append('<a href="' + escape(ref) + '">' + escape(label) + '</a>')
            elif not url.scheme and not url.netloc and target in SOURCES:
                href = SOURCES[target] + ('#' + unquote(url.fragment) if url.fragment else '')
                tokens.append('<a href="' + escape(href) + '">' + escape(label) + '</a>')
            else:
                # 未发布的源文件和外链不作为可点击的死链接/不受信脚本 URL。
                tokens.append(escape(label) + ' <span class="source-ref">（' + escape(ref) + '）</span>')
        pos = match.end()
    tokens.append(escape(text[pos:]))
    return ''.join(tokens)

def codeblock(code, language):
    return '<div class="code-label">' + escape(language or '文本') + '</div><pre tabindex="0"><code>' + escape(code) + '</code></pre>'

DIAGRAMS = {}
DIAGRAM_SOURCES = {}
DIAGRAM_CODES = {}

def prepare_diagrams():
    """批量渲染目录白名单中的 Mermaid；渲染失败阻止发布，不降级为纯源码。"""
    if DIAGRAMS: return
    requests = []
    for source, page_name in SOURCES.items():
        if source.suffix != '.md': continue
        blocks = re.findall(r'^```mermaid\s*\n(.*?)^```', source.read_text(), re.M | re.S)
        for number, block in enumerate(blocks, 1):
            code = block.rstrip('\n')
            digest = hashlib.sha256(code.encode()).hexdigest()[:12]
            stem = page_name[:-5] + '-' + str(number)
            name = 'diagram-' + stem + '-' + digest + '.svg'
            DIAGRAM_CODES[code] = name
            DIAGRAM_SOURCES[stem + '.mmd'] = code + '\n'
            requests.append(dict(name=name, code=code))
    process = subprocess.run(['node', str(ROOT / 'validation-console/scripts/render-doc-diagrams.mjs')],
                             input=json.dumps(requests), text=True, capture_output=True, timeout=120)
    if process.returncode:
        raise ValueError('图表构建失败，请先 npm ci --prefix validation-console：\n' + process.stderr)
    for name, svg in json.loads(process.stdout).items():
        if '@import' in svg or re.search(r'url\(\s*[\"\']?(?:https?:|//|data:)', svg):
            raise ValueError('图表含外部资源：' + name)
        root = ET.fromstring(svg)
        if root.tag != '{http://www.w3.org/2000/svg}svg': raise ValueError('图表不是 SVG：' + name)
        for node in root.iter():
            if node.tag.split('}')[-1] in {'script', 'foreignObject', 'iframe', 'image', 'a'}:
                raise ValueError('图表含不允许的内容：' + name)
            for key, value in node.attrib.items():
                attr = key.split('}')[-1].lower()
                if attr.startswith('on') or (attr == 'href' and not value.startswith('#')):
                    raise ValueError('图表含不允许的引用：' + name)
        DIAGRAMS[name] = svg

def sequence(code):
    """时序图与流程图直接展示 SVG；保留完整源码供复制，点击图片查看大图。"""
    prepare_diagrams()
    name = DIAGRAM_CODES[code]
    label = '交互时序图' if code.strip().startswith('sequenceDiagram') else '架构流程图'
    return ('<figure class="architecture-figure mermaid-figure"><a href="' + name
            + '" target="_blank" rel="noopener" aria-label="查看大图：' + label
            + '"><img src="' + name + '" alt="' + label + '" loading="lazy"></a><figcaption>'
            + label + ' · 点击查看大图，可使用浏览器缩放</figcaption></figure>'
            + '<details><summary>查看图表源码（Mermaid）</summary>' + codeblock(code, 'mermaid') + '</details>')

def markdown(text, source):
    lines = text.splitlines()
    out, toc = [], []
    counts = {}
    i = 0
    while i < len(lines):
        line = lines[i]
        if not line.strip():
            i += 1
            continue
        if line.startswith('```'):
            lang = line[3:].strip()
            i += 1
            body = []
            while i < len(lines) and not lines[i].startswith('```'):
                body.append(lines[i]); i += 1
            code = '\n'.join(body)
            out.append(sequence(code) if lang == 'mermaid' else codeblock(code, lang))
            i += 1
            continue
        diagram = re.fullmatch(r'!\[([^\]]*)\]\(([^)]+)\)', line.strip())
        if diagram:
            label, ref = diagram.groups()
            url = urlsplit(ref)
            target = (source.parent / unquote(url.path)).resolve()
            if url.scheme or url.netloc or url.query or url.fragment or target not in IMAGE_SOURCES:
                raise ValueError('图片未登记：' + str(source.relative_to(ROOT)) + ' → ' + ref)
            name = IMAGE_SOURCES[target]
            out.append('<figure class="architecture-figure"><a href="' + name
                       + '" target="_blank" rel="noopener" aria-label="查看大图：' + escape(label)
                       + '"><img src="' + name + '" alt="' + escape(label)
                       + '" loading="lazy"></a><figcaption>'
                       + escape(label) + ' · 点击查看大图</figcaption></figure>')
            i += 1
            continue
        heading = re.match(r'^(#{1,6})\s+(.+)', line)
        if heading:
            level, title = len(heading[1]), heading[2]
            key = slug(title)
            occurrence = counts.get(key, 0); counts[key] = occurrence + 1
            if occurrence: key += '-' + str(occurrence)
            out.append(f'<h{level} id="{escape(key)}">{inline(title, source)}</h{level}>')
            if level in (2, 3): toc.append((level, key, title))
            i += 1
            continue
        if line.startswith('|') and i+1 < len(lines) and re.match(r'^\|[\s:|\-]+\|?$', lines[i+1]):
            def cells(row): return [inline(x.strip(), source) for x in row.strip().strip('|').split('|')]
            heads = cells(line); i += 2
            rows = []
            while i < len(lines) and lines[i].startswith('|'):
                rows.append('<tr>' + ''.join('<td>'+c+'</td>' for c in cells(lines[i])) + '</tr>'); i += 1
            out.append('<div class="table-wrap"><table><thead><tr>'+''.join('<th>'+c+'</th>' for c in heads)+'</tr></thead><tbody>'+''.join(rows)+'</tbody></table></div>')
            continue
        match = re.match(r'^\s*(?:[-*]|\d+\.)\s+(.+)', line)
        if match:
            ordered = bool(re.match(r'^\s*\d+\.', line)); tag = 'ol' if ordered else 'ul'
            items = []
            while i < len(lines):
                m = re.match(r'^\s*(?:[-*]|\d+\.)\s+(.+)', lines[i])
                if not m: break
                items.append('<li>'+inline(m[1], source)+'</li>'); i += 1
            out.append('<'+tag+'>'+''.join(items)+'</'+tag+'>')
            continue
        if re.match(r'^[-*]{3,}\s*$', line):
            out.append('<hr>'); i += 1; continue
        paragraph = [line]; i += 1
        while i < len(lines) and lines[i].strip() and not re.match(r'^(#|```|\||\s*[-*] |\s*\d+\. )', lines[i]):
            paragraph.append(lines[i]); i += 1
        out.append('<p>'+inline('\n'.join(paragraph), source)+'</p>')
    return '\n'.join(out), toc

def navigation(source):
    """阅读导航按任务和组件折叠，当前专题所在分组默认展开。"""
    nav = '<a href="index.html">文档首页</a><a href="quickstart.html">首次使用：快速开始</a>'
    for family, caption in [('groups', '使用指南'), ('moduleGroups', '模块配置参考')]:
        nav += '<p class="nav-caption">' + caption + '</p>'
        for group in CATALOG[family]:
            active = any(ROOT / item['path'] == source for item in group['items'])
            links = ''.join('<a ' + ('aria-current="page" ' if ROOT / item['path'] == source else '')
                            + 'href="' + item['slug'] + '.html">' + escape(item['title']) + '</a>'
                            for item in group['items'])
            nav += '<details class="module-nav"' + (' open' if active else '') + '><summary>' + escape(group['title']) + '</summary>' + links + '</details>'
    return nav


def reading_links(source):
    """同组按操作顺序阅读；模块页回到总接入流程，避免参考资料成为孤岛。"""
    for group in CATALOG['groups']:
        items = group['items']
        for index, item in enumerate(items):
            if ROOT / item['path'] != source: continue
            links = []
            for position, label in [(index - 1, '上一篇'), (index + 1, '下一篇')]:
                if 0 <= position < len(items):
                    neighbor = items[position]
                    links.append('<a href="' + neighbor['slug'] + '.html">' + label + '：' + escape(neighbor['title']) + '</a>')
            return '<nav class="reading-links" aria-label="继续阅读">' + ''.join(links) + '</nav>'
    return '<nav class="reading-links" aria-label="继续阅读"><a href="onboarding.html">业务接入总流程</a><a href="reporting-modules.html">选择上报通道</a></nav>'


def homepage_cards():
    cards = []
    for name, action in [('quickstart', '第一次使用'), ('onboarding', '接入业务应用'), ('rules', '配置比对规则'),
                         ('results', '查看与处理问题'), ('deployment', '部署平台'), ('architecture', '理解架构')]:
        item = next(item for item in META.values() if item['slug'] == name)
        cards.append('<a class="task-card" href="' + name + '.html"><strong>' + action + '</strong><span>' + escape(item['summary']) + '</span></a>')
    return '<section class="task-cards" aria-label="我要做什么">' + ''.join(cards) + '</section>'


def page(source):
    meta = META.get(source, {'title': source.name, 'summary': '完整代码样例；复制后替换业务标识与环境参数。', 'group': '代码示例'})
    title = meta['title']
    if source.suffix == '.md':
        body, toc = markdown(source.read_text(), source)
    else:
        language = {'.java':'java', '.json':'json', '.xml':'xml', '.py':'python', '.go':'go'}[source.suffix]
        body = '<h1>'+escape(title)+'</h1>'+codeblock(source.read_text(),language)
        toc = []
    sections = ''.join('<a class="level-'+str(level)+'" href="#'+escape(key)+'">'+escape(title)+'</a>' for level,key,title in toc)
    intro = '<div class="breadcrumb"><a href="index.html">文档中心</a> / ' + escape(meta['group']) + '</div><p class="page-summary">' + escape(meta['summary']) + '</p>'
    if SOURCES[source] == 'index.html': intro += homepage_cards()
    search = '<section class="doc-search" aria-label="搜索文档"><label for="doc-query">搜索文档</label><input id="doc-query" type="search" placeholder="如 Spring、缺边、RocketMQ" autocomplete="off" aria-controls="search-results"><p id="search-status" role="status"></p><div id="search-results" hidden></div></section>'
    return '<!doctype html>\n<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>'+escape(title)+' · 对账平台文档</title><link rel="stylesheet" href="docs.css"><script type="module" src="docs.js"></script></head><body><a class="skip" href="#content">跳到正文</a><header><a class="brand" href="index.html">◈ 文档中心</a><span>实时对账平台</span><a href="/studio-vue/" target="_blank" rel="noopener">打开工作台 ↗</a></header><div class="layout"><aside>'+search+'<nav aria-label="文档导航">'+navigation(source)+'</nav><details open><summary>本页目录</summary><nav aria-label="本页目录">'+sections+'</nav></details></aside><main id="content">'+intro+body+reading_links(source)+'<footer>来源：'+escape(str(source.relative_to(ROOT)))+' · 随平台构建更新 · <a href="index.html">返回文档首页</a></footer></main></div></body></html>\n'


class PageLinks(HTMLParser):
    """检查发布页面内部链接，包含中文锚点和重复标题。"""
    def __init__(self, content):
        super().__init__(); self.ids = set(); self.refs = []; self.images = []
        self.feed(content)

    def handle_starttag(self, tag, attrs):
        attributes = dict(attrs)
        if 'id' in attributes: self.ids.add(attributes['id'])
        if tag == 'a' and 'href' in attributes: self.refs.append(attributes['href'])
        if tag == 'img': self.images.append(attributes)


def validate_links(generated):
    pages = {name: PageLinks(content) for name, content in generated.items() if name.endswith('.html')}
    errors = []
    for name, page_links in pages.items():
        # 正文图和查看大图入口都必须来自同一份发布清单，不能只校验超链接。
        for image in page_links.images:
            ref = image.get('src', '')
            if ref not in set(IMAGE_SOURCES.values()) | set(DIAGRAMS) or not image.get('alt', '').strip():
                errors.append(name + ' → 图片未发布或缺少说明：' + ref)
        for ref in page_links.refs:
            url = urlsplit(ref)
            if url.scheme or url.netloc or url.path.startswith('/'): continue
            target = url.path or name
            if (target in IMAGE_SOURCES.values() or target in DIAGRAMS) and not url.fragment: continue
            if target not in pages:
                errors.append(name + ' → ' + ref)
            elif url.fragment and unquote(url.fragment) not in pages[target].ids:
                errors.append(name + ' → ' + ref)
    if errors: raise ValueError('文档链接失效：\n' + '\n'.join(errors))


def validate_source_links():
    """Markdown 引用失效或漏登时直接失败，不悄悄降级为不可点击的说明。"""
    errors = []
    for source in SOURCES:
        if source.suffix != '.md': continue
        text = re.sub(r'^```[^\n]*\n.*?^```[^\n]*$', '', source.read_text(), flags=re.M | re.S)
        for ref in re.findall(r'(?<!!)\[[^\]]+\]\(([^)]+)\)', text):
            url = urlsplit(ref)
            if url.scheme or url.netloc or not url.path.endswith('.md'): continue
            target = (source.parent / unquote(url.path)).resolve()
            if target not in SOURCES:
                errors.append(str(source.relative_to(ROOT)) + ' → ' + ref)
    if errors: raise ValueError('Markdown 引用未发布或不存在：\n' + '\n'.join(errors))


def search_index():
    """索引仅含白名单文档元信息和标题；不收录配置或代码中的凭据。"""
    entries = []
    for source, name in SOURCES.items():
        meta = META.get(source, {'title': source.name, 'summary': '完整代码样例', 'keywords': source.stem, 'group': '代码示例'})
        toc = markdown(source.read_text(), source)[1] if source.suffix == '.md' else []
        entries.append(dict(title=meta['title'], summary=meta['summary'], group=meta['group'], href=name,
                            terms=meta.get('keywords', '') + ' ' + ' '.join(title for _, _, title in toc)))
    return '/* 自动生成：修改 docs/catalog.json 和 Markdown 后运行 build-docs.py。 */\nexport const searchIndex = ' + json.dumps(entries, ensure_ascii=False, indent=2) + ';\n'

def build(check=False):
    validate_source_links()
    generated = {name:page(source) for source,name in SOURCES.items()}
    validate_links(generated)
    generated['search-index.js'] = search_index()
    generated.update(DIAGRAMS)
    for name, content in DIAGRAM_SOURCES.items():
        target = ROOT / 'docs/diagrams' / name
        if check:
            if not target.exists() or target.read_text() != content:
                raise SystemExit('图表源文件需更新：' + name)
        else:
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(content)
    for name,content in generated.items():
        target = OUT/name
        if check:
            if not target.exists() or target.read_text()!=content: raise SystemExit('文档页面需更新：运行 python3 scripts/build-docs.py；'+name)
        else:
            OUT.mkdir(parents=True,exist_ok=True); target.write_text(content)
    for source, name in IMAGE_SOURCES.items():
        target = OUT / name
        if check:
            if not target.exists() or target.read_bytes() != source.read_bytes():
                raise SystemExit('文档图片需更新：' + name)
        else:
            target.write_bytes(source.read_bytes())
    # 仅清理本构建器生成的旧图，避免内容哈希变更后继续公开失效图片。
    for old in OUT.glob('diagram-*.svg'):
        if old.name not in DIAGRAMS:
            if check: raise SystemExit('旧图需清理：运行 python3 scripts/build-docs.py；' + old.name)
            old.unlink()
    manifest = ASSETS/'public-assets.txt' 
    names = sorted(str(p.relative_to(ASSETS)) for p in ASSETS.rglob('*') if p.suffix in {'.html','.css','.js','.png','.svg'})
    content = '\n'.join(names)+'\n'
    if check:
        if manifest.read_text()!=content: raise SystemExit('静态清单不同步')
    else: manifest.write_text(content)
    print('接入文档 '+('校验' if check else '生成')+'通过：'+str(len(SOURCES))+' 个阅读页')

if __name__ == '__main__':
    parser=argparse.ArgumentParser();parser.add_argument('--check',action='store_true');build(parser.parse_args().check)
