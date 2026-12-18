import { test } from "node:test";
import assert from "node:assert/strict";
import { searchDocuments } from "../src/main/resources/console-assets/docs/docs.js";

// 文档中心是独立入口；无需 DOM、网络或管理员令牌即可检索。
test("文档支持中英文多词搜索和大小写折叠", () => {
  const entries = [
    { title: "Spring Boot 接入", summary: "普通 Spring", group: "接入", terms: "SDK" },
    { title: "结果排查", summary: "缺边与等待", group: "排查", terms: "MISSING WAIT" },
  ];
  assert.equal(searchDocuments("spring SDK", entries)[0].title, "Spring Boot 接入");
  assert.equal(searchDocuments("缺边 wait", entries)[0].title, "结果排查");
  assert.deepEqual(searchDocuments("不存在", entries), []);
  assert.deepEqual(searchDocuments("  ", entries), []);
});
test("常用问题能在真实文档索引中找到对应指南", () => {
  assert.ok(searchDocuments("快速开始").some(item => item.href === "quickstart.html"));
  assert.ok(searchDocuments("Prometheus").some(item => item.href === "monitoring.html"));
  assert.ok(searchDocuments("缺边").some(item => item.href === "faq.html"));
  assert.ok(searchDocuments("Spring").some(item => item.href === "module-spring.html"));
});
test("查询只是文本，结果有上限且不修改索引", () => {
  const entries = Array.from({length: 30}, (_, n) => ({title: `指南${n}`, summary: "SQL", group: "接入", terms: ""}));
  const before = JSON.stringify(entries);
  assert.equal(searchDocuments("SQL", entries).length, 20);
  assert.deepEqual(searchDocuments('<script>alert(1)</script>', entries), []);
  assert.equal(JSON.stringify(entries), before);
});
