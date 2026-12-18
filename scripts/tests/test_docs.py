"""离线文档发布验收：完整目录、链接、转义及索引发布边界。"""
import importlib.util
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location("build_docs", Path(__file__).resolve().parents[1] / "build-docs.py")
docs = importlib.util.module_from_spec(spec)
spec.loader.exec_module(docs)


class DocumentationTests(unittest.TestCase):
    def test_all_guides_and_module_readmes_are_registered(self):
        sources = set(docs.META)
        self.assertLessEqual(set((docs.ROOT / "docs").glob("*.md")), sources)
        self.assertLessEqual(set(docs.ROOT.glob("validation-*/README.md")), sources)
        self.assertEqual(len(docs.SOURCES), len(set(docs.SOURCES.values())))

    def test_every_published_page_and_fragment_resolves(self):
        docs.validate_source_links()
        docs.validate_links({name: docs.page(source) for source, name in docs.SOURCES.items()})
        with self.assertRaisesRegex(ValueError, "文档链接失效"):
            docs.validate_links({"a.html": '<a href="b.html#missing">broken</a>', "b.html": '<h1 id="other">b</h1>'})

    def test_untrusted_markdown_stays_text_and_examples_keep_format(self):
        source = docs.ROOT / "docs/README.md"
        rendered, _ = docs.markdown('<script>alert(1)</script>\n\n[x](javascript:alert)\n\n```sql\nSELECT "<tag>";\n-- [ignored](missing.md)\n```', source)
        self.assertNotIn('<script>', rendered)
        self.assertNotIn('href="javascript:', rendered)
        self.assertIn('&lt;script&gt;', rendered)
        self.assertIn('SELECT &quot;&lt;tag&gt;&quot;;\n-- [ignored](missing.md)', rendered)

    def test_chinese_duplicate_headings_keep_unique_link_targets(self):
        rendered, _ = docs.markdown('## 一、准备\n\n## 一、准备', docs.ROOT / 'docs/README.md')
        self.assertEqual({'一准备', '一准备-1'}, docs.PageLinks(rendered).ids)

    def test_guides_and_modules_have_distinct_navigation(self):
        home = docs.page(docs.ROOT / 'docs/README.md')
        sdk = docs.page(docs.ROOT / 'validation-sdk/README.md')
        self.assertIn('aria-label="我要做什么"', home)
        self.assertIn('href="quickstart.html"', home)
        self.assertIn('aria-current="page" href="report-http.html"', sdk)
        self.assertIn('aria-label="继续阅读"', sdk)
        self.assertIn('src="docs.js"', sdk)

    def test_diagram_is_published_and_unknown_image_is_rejected(self):
        source = docs.ROOT / 'docs/README.md'
        rendered, _ = docs.markdown('![流程](images/reconciliation-flow.png)', source)
        self.assertIn('<img src="reconciliation-flow.png"', rendered)
        self.assertIn('alt="流程"', rendered)
        for ref in ('images/not-listed.png', '../../config/private.png', 'https://example.com/image.png'):
            with self.assertRaisesRegex(ValueError, '图片未登记'):
                docs.markdown('![流程](' + ref + ')', source)
        self.assertIn('reconciliation-flow.png', docs.page(source))
        self.assertIn('reconciliation-flow.png', docs.page(docs.ROOT / 'docs/整体设计与接入指南.md'))

    def test_mermaid_is_rendered_as_offline_svg_with_original_source(self):
        import xml.etree.ElementTree as ET
        page = docs.page(docs.ROOT / 'docs/监控平台接入.md')
        self.assertGreaterEqual(page.count('class="architecture-figure mermaid-figure"'), 5)
        self.assertIn('alt="交互时序图"', page)
        self.assertIn('alt="架构流程图"', page)
        self.assertIn('查看图表源码', page)
        self.assertNotIn('<ol class="flow"', page)
        for name, svg in docs.DIAGRAMS.items():
            self.assertEqual('{http://www.w3.org/2000/svg}svg', ET.fromstring(svg).tag, name)
            self.assertNotIn('@import', svg, name)
            self.assertNotIn('<script', svg, name)
            self.assertNotIn('<foreignObject', svg, name)

    def test_all_document_diagrams_have_images_and_open_original_links(self):
        import re
        for source in docs.META:
            with self.subTest(source=str(source.relative_to(docs.ROOT))):
                text = source.read_text()
                count = len(re.findall(r'^```mermaid\s*\n(.*?)^```', text, re.M | re.S))
                page = docs.page(source)
                images = docs.PageLinks(page).images
                diagrams = [i for i in images if i['src'].startswith('diagram-')]
                self.assertEqual(count, len(diagrams))
                self.assertNotIn('<ol class="flow"', page)
                for image in images:
                    self.assertIn(image['src'], docs.PageLinks(page).refs)
                    self.assertTrue(image['alt'].strip())
                    self.assertTrue((docs.OUT / image['src']).is_file())

    def test_unpublished_or_unlabelled_image_blocks_publication(self):
        for image in ('<img src="missing.svg" alt="流程">',
                      '<img src="https://example.com/diagram.svg" alt="流程">',
                      '<img src="reconciliation-flow.png">'):
            with self.assertRaisesRegex(ValueError, '图片未发布或缺少说明'):
                docs.validate_links({'a.html': image})

    def test_search_index_has_only_published_references_not_private_config(self):
        import json
        data = json.loads(docs.search_index().split('export const searchIndex = ', 1)[1].rstrip(';\n'))
        self.assertEqual(set(docs.SOURCES.values()), {item['href'] for item in data})
        self.assertTrue(all(set(item) == {'title', 'summary', 'group', 'href', 'terms'} for item in data))
        self.assertNotIn('db-password:', docs.search_index())


if __name__ == '__main__':
    unittest.main()
