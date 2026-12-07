const test = require("node:test");
const assert = require("node:assert/strict");
const app = require("../../main/resources/static/app.js");

function createStubDocument() {
    const factList = createElement("div");
    function createElement(tag) {
        return {
            tag,
            className: "",
            textContent: "",
            innerHTML: "",
            open: false,
            children: [],
            append(child) {
                this.children.push(child);
            }
        };
    }
    return {
        factList,
        createElement,
        querySelector(selector) {
            if (selector === "#fact-list") return factList;
            return null;
        }
    };
}

function collectText(node, result = []) {
    if (!node) return result;
    if (node.textContent) result.push(node.textContent);
    if (node.innerHTML) result.push(node.innerHTML);
    for (const child of node.children || []) {
        collectText(child, result);
    }
    return result;
}

test("escapeHtml escapes all HTML metacharacters and handles nullish values", () => {
    assert.equal(app.escapeHtml(`<a href="x">'&'</a>`), "&lt;a href=&quot;x&quot;&gt;&#39;&amp;&#39;&lt;/a&gt;");
    assert.equal(app.escapeHtml(null), "");
    assert.equal(app.escapeHtml(undefined), "");
});

test("formatCellValue preserves numeric zero and boolean false while falling back on nullish or empty", () => {
    assert.equal(app.formatCellValue(0, "—"), "0");
    assert.equal(app.formatCellValue(false, "—"), "false");
    assert.equal(app.formatCellValue("", "—"), "—");
    assert.equal(app.formatCellValue(null, "—"), "—");
    assert.equal(app.formatCellValue(undefined, "—"), "—");
    assert.equal(app.formatCellValue(["A", 0, false], "—"), "A; 0; false");
    assert.equal(app.formatCellValue([], "—"), "—");
});

test("resultSummary and resultCardClass reflect unified detail and table modes", () => {
    assert.equal(app.resultSummary({ capability: "flow.detail", displayMode: "detail" }, [{ ident: "P1.0" }], 1),
        "流程详情 · P1.0");
    assert.equal(app.resultSummary({ capability: "flow.detail", displayMode: "detail" }, [], 0),
        "流程详情 · 未找到");
    assert.equal(app.resultSummary({ capability: "flow.step.overview", displayMode: "detail" }, [{ ident: "P1.0" }], 1),
        "流程步骤总览 · P1.0");
    assert.equal(app.resultSummary({ capability: "route.history", displayMode: "detail" }, [{ ident: "ROUTE.2" }], 1),
        "路径操作历史 · ROUTE.2");
    assert.equal(app.resultSummary({ capability: "cn.impact.overview", displayMode: "detail" }, [{ ident: "CN_1" }], 1),
        "变更单绑定对象影响面 · CN_1");
    assert.equal(app.resultSummary({ capability: "fab.detail", displayMode: "detail" }, [{ ident: "FAB_A" }], 1),
        "工厂主数据详情 · FAB_A");
    assert.equal(app.resultSummary({ capability: "cn.overview", displayMode: "detail" }, [{ ident: "CN_1" }], 1),
        "变更单总览 · CN_1");
    assert.equal(app.resultSummary({ capability: "object.related", displayMode: "detail" }, [{ ident: "STEP.0" }], 1),
        "对象关联影响面 · STEP.0");
    assert.equal(app.resultSummary({ capability: "assistant.capabilities", displayMode: "table" }, [{}], 12),
        "支持的查询能力 · 12 项");
    assert.equal(app.resultSummary({ capability: "knowledge.qa", displayMode: "table" }, [{ citationIndex: 1 }], 2),
        "知识库引用来源 · 引用 2 处");
    assert.equal(app.resultSummary({ capability: "flow.latest", displayMode: "table" }, [{}], 3),
        "最新版流程 · 匹配 3 条 · 显示 1 条");
    assert.equal(app.resultCardClass({ capability: "flow.step.overview", displayMode: "detail" }),
        "result-card detail-result-card");
    assert.equal(app.resultCardClass({ capability: "flow.latest", displayMode: "table" }),
        "result-card");
});

test("factItems uses explicit DetailOverview statusLabel without inferring existence for related reports", () => {
    const emptyRelatedFacts = app.factItems(
        { capability: "object.related", displayMode: "detail", criterion: "ident=DOES_NOT_EXIST.0, objectType=step", source: "/api/PC01/SvcRelatedObject" },
        [{
            ident: "DOES_NOT_EXIST.0",
            statusLabel: "存在性未核验",
            fields: [{ label: "对象类型", value: "Step" }],
            sections: [
                { title: "被谁引用（InUsed 影响面）", totalCount: 0, rows: [] },
                { title: "依赖对象（Using 上游依赖）", totalCount: 0, rows: [] }
            ],
            notices: ["MDS 未返回该对象的关联引用记录（注：RelatedReportService 默认不校验对象是否存在，也可能表示标识不存在或无引用关系）。"]
        }],
        1,
        "10:00"
    );
    assert.deepEqual(emptyRelatedFacts.slice(0, 3), [
        ["查询条件", "ident=DOES_NOT_EXIST.0, objectType=step", ""],
        ["对象状态", "存在性未核验 · DOES_NOT_EXIST.0", "context-result-value"],
        ["子项总数", "0 条（展示 0 条）", ""]
    ]);
    assert.ok(!emptyRelatedFacts.some(([, value]) => String(value).includes("已找到")));

    const nonEmptyRelatedFacts = app.factItems(
        { capability: "object.related", displayMode: "detail", criterion: "ident=STEP.0, objectType=step", source: "/api/PC01/SvcRelatedObject" },
        [{
            ident: "STEP.0",
            statusLabel: "报告已返回",
            fields: [{ label: "对象类型", value: "Step" }],
            sections: [
                { title: "被谁引用", totalCount: 35, rows: [{}, {}] },
                { title: "依赖对象", totalCount: 5, rows: [{}] }
            ]
        }],
        1,
        "10:00"
    );
    assert.deepEqual(nonEmptyRelatedFacts.slice(0, 3), [
        ["查询条件", "ident=STEP.0, objectType=step", ""],
        ["对象状态", "报告已返回 · STEP.0", "context-result-value"],
        ["子项总数", "40 条（展示 3 条）", ""]
    ]);

    const foundDetailFacts = app.factItems(
        { capability: "equipment.master", displayMode: "detail", criterion: "EQP01", source: "/api/EQ01/SvcGetObjectInfo" },
        [{ ident: "EQP01", statusLabel: "已找到", fields: [], sections: [] }],
        1,
        "10:00"
    );
    assert.deepEqual(foundDetailFacts.slice(0, 2), [
        ["查询条件", "EQP01", ""],
        ["对象状态", "已找到 · EQP01", "context-result-value"]
    ]);

    const missingDetailFacts = app.factItems(
        { capability: "equipment.master", displayMode: "detail", criterion: "NO_EQP", source: "/api/EQ01/SvcGetObjectInfo" },
        [],
        0,
        "10:00"
    );
    assert.deepEqual(missingDetailFacts.slice(0, 2), [
        ["查询条件", "NO_EQP", ""],
        ["对象状态", "未找到", "context-result-value"]
    ]);

    const noLabelFallbackFacts = app.factItems(
        { capability: "object.related", displayMode: "detail", criterion: "X.0", source: "/api/PC01/SvcRelatedObject" },
        [{ ident: "X.0", fields: [], sections: [] }],
        1,
        "10:00"
    );
    assert.deepEqual(noLabelFallbackFacts.slice(0, 2), [
        ["查询条件", "X.0", ""],
        ["对象状态", "已返回 · X.0", "context-result-value"]
    ]);

    const tableFacts = app.factItems(
        { capability: "flow.latest", displayMode: "table", criterion: "P1", source: "/utility/flow/searchFlowList" },
        [{ ident: "P1.0" }],
        3,
        "10:00"
    );
    assert.deepEqual(tableFacts.slice(0, 3), [
        ["查询条件", "P1", ""],
        ["匹配数量", "3 条", "context-result-value"],
        ["已展示记录", "1 条", ""]
    ]);
});

test("parseSseBlock and drainSseBuffer parse multi-line SSE payloads and retain partial tail", () => {
    assert.equal(app.parseSseBlock("event: ping\n"), null);
    const events = [];
    const tail = app.drainSseBuffer(
        'event: start\ndata: {"notice":"ok"}\n\nevent: complete\ndata: {"result":{"answer":"done"}}\n\nevent: partial',
        (kind, data) => events.push([kind, data])
    );
    assert.deepEqual(events, [
        ["start", { notice: "ok" }],
        ["complete", { result: { answer: "done" } }]
    ]);
    assert.equal(tail, "event: partial");
});

test("showResult renders multi-section DetailOverview with empty section, truncation note, notices, and zero/false values", () => {
    const doc = createStubDocument();
    const bubble = doc.createElement("div");
    const exchange = { querySelector: () => bubble };

    app.showResult(exchange, {
        capability: "edc.spec.detail",
        displayMode: "detail",
        total: 1,
        criterion: "SPEC_01",
        source: "/api/EQ13/SvcGetObjectInfo",
        rows: [{
            ident: "SPEC_01",
            fields: [
                { label: "规格标识", value: "SPEC_01" },
                { label: "临时模式", value: false },
                { label: "默认优先级", value: 0 }
            ],
            notices: ["存在部分截断提示。"],
            sections: [
                {
                    title: "规格上下限项",
                    totalCount: 52,
                    columns: [
                        { label: "序号", key: "seqNo" },
                        { label: "目标值", key: "targetValue" },
                        { label: "激活", key: "active" }
                    ],
                    rows: [{ seqNo: 0, targetValue: 0, active: false }],
                    emptyText: "无规格项。",
                    truncationNote: "页面展示前 1 条，完整数量为 52 条。"
                },
                {
                    title: "空分区示例",
                    totalCount: 0,
                    columns: [{ label: "标识", key: "ident" }],
                    rows: [],
                    emptyText: "当前分区暂无记录。",
                    truncationNote: ""
                }
            ]
        }]
    }, doc);

    assert.equal(bubble.children.length, 1);
    const panel = bubble.children[0];
    assert.equal(panel.children[0].textContent, "EDC 规格详情 · SPEC_01");
    const texts = collectText(panel);
    assert.ok(texts.some(t => t.includes("<strong>0</strong>")));
    assert.ok(texts.some(t => t.includes("<strong>false</strong>")));
    assert.ok(texts.includes("0"));
    assert.ok(texts.includes("false"));
    assert.ok(texts.includes("存在部分截断提示。"));
    assert.ok(texts.includes("规格上下限项 · 52 条"));
    assert.ok(texts.includes("页面展示前 1 条，完整数量为 52 条。"));
    assert.ok(texts.includes("空分区示例 · 0 条"));
    assert.ok(texts.includes("当前分区暂无记录。"));
    assert.ok(doc.factList.innerHTML.includes("SPEC_01"));
});

test("showResult for empty object.related report shows unverified notice and never claims object was found", () => {
    const doc = createStubDocument();
    const bubble = doc.createElement("div");
    const exchange = { querySelector: () => bubble };

    app.showResult(exchange, {
        capability: "object.related",
        displayMode: "detail",
        total: 1,
        criterion: "ident=DOES_NOT_EXIST.0, objectType=step",
        source: "/api/PC01/SvcRelatedObject",
        rows: [{
            ident: "DOES_NOT_EXIST.0",
            statusLabel: "存在性未核验",
            fields: [
                { label: "对象类型", value: "Step" },
                { label: "当前视图-被引用数", value: "0" }
            ],
            notices: ["MDS 未返回该对象的关联引用记录（注：RelatedReportService 默认不校验对象是否存在，也可能表示标识不存在或无引用关系）。"],
            sections: [
                { title: "被谁引用（InUsed 影响面）", totalCount: 0, columns: [], rows: [], emptyText: "未发现被其他对象引用的记录。", truncationNote: "" },
                { title: "依赖对象（Using 上游依赖）", totalCount: 0, columns: [], rows: [], emptyText: "未发现上游依赖对象记录。", truncationNote: "" }
            ]
        }]
    }, doc);

    const texts = collectText(bubble).join("\n");
    assert.ok(texts.includes("不校验对象是否存在"));
    assert.ok(!texts.includes("已找到"));
    assert.ok(doc.factList.innerHTML.includes("存在性未核验 · DOES_NOT_EXIST.0"));
    assert.ok(!doc.factList.innerHTML.includes("已找到"));
});
