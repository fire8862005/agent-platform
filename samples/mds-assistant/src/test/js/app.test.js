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

test("escapeHtml escapes all HTML metacharacters and handles nullish values", () => {
    assert.equal(app.escapeHtml(`<a href="x">'&'</a>`), "&lt;a href=&quot;x&quot;&gt;&#39;&amp;&#39;&lt;/a&gt;");
    assert.equal(app.escapeHtml(null), "");
    assert.equal(app.escapeHtml(undefined), "");
});

test("resultSummary and resultCardClass reflect detail, matrix, capabilities, and list results", () => {
    assert.equal(app.resultSummary({ capability: "flow.detail", displayMode: "detail" }, [{ ident: "P1.0" }], 1),
        "流程详情 · P1.0");
    assert.equal(app.resultSummary({ capability: "flow.detail", displayMode: "detail" }, [], 0),
        "流程详情 · 未找到");
    assert.equal(app.resultSummary({ capability: "flow.step.overview" }, [{}, {}], 5),
        "流程步骤总览 · 操作 5 条 · 展示 2 条");
    assert.equal(app.resultSummary({ capability: "assistant.capabilities" }, [{}], 10),
        "支持的查询能力 · 10 项");
    assert.equal(app.resultSummary({ capability: "knowledge.qa" }, [{ citationIndex: 1 }], 2),
        "知识库引用来源 · 引用 2 处");
    assert.equal(app.resultSummary({ capability: "flow.latest" }, [{}], 3),
        "最新版流程 · 匹配 3 条 · 显示 1 条");
    assert.equal(app.resultCardClass({ capability: "flow.step.overview", displayMode: "matrix" }),
        "result-card matrix-result-card");
    assert.equal(app.resultCardClass({ capability: "flow.detail", displayMode: "detail" }),
        "result-card detail-result-card");
});

test("factItems counts linked steps for matrix capabilities and operations for detail results", () => {
    const matrixFacts = app.factItems(
        { capability: "cpo.operation.overview", criterion: "CPO.1" },
        [{ stepName: "S1" }, { stepName: "" }],
        2,
        "10:00"
    );
    assert.deepEqual(matrixFacts.slice(0, 4), [
        ["查询条件", "CPO.1", ""],
        ["CPO 对应操作数量", "2 条", "context-result-value"],
        ["已关联步骤", "1 条", ""],
        ["未关联步骤", "1 条", ""]
    ]);

    const detailFacts = app.factItems(
        { capability: "flow.detail", displayMode: "detail", criterion: "P1.0" },
        [{ operations: [{ operationNo: "10" }, { operationNo: "20" }] }],
        1,
        "10:00"
    );
    assert.deepEqual(detailFacts[2], ["已展示操作", "2 条", ""]);
});

test("detailOverviewFields supports explicit fields, step master, and flow detail", () => {
    assert.deepEqual(app.detailOverviewFields({ fields: [{ label: "设备", value: "EQ1" }] }), [["设备", "EQ1"]]);
    assert.equal(app.detailOverviewFields({ ident: "S1", stepName: "Etch" })[1][0], "步骤名称");
    assert.equal(app.detailOverviewFields({ ident: "F1", processId: "P1" })[1][0], "流程 ID");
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

test("showResult renders detail operations, truncation note, and fact list", () => {
    const doc = createStubDocument();
    const bubble = doc.createElement("div");
    const exchange = { querySelector: () => bubble };

    app.showResult(exchange, {
        capability: "cpo.flow.detail",
        displayMode: "detail",
        total: 1,
        criterion: "CPO.1",
        source: "cpo-detail",
        rows: [{
            ident: "CPO.1",
            processId: "CPO",
            version: "1",
            procType: "Main",
            description: "Desc",
            operationCount: 3,
            operations: [{ operationNo: "10", routeIdent: "R1", correspondingOperations: ["A", "B"] }]
        }]
    }, doc);

    assert.equal(bubble.children.length, 1);
    const panel = bubble.children[0];
    assert.equal(panel.children[0].textContent, "CPO 流程详情 · CPO.1");
    assert.ok(panel.children.some(child => child.className === "result-note" && child.textContent.includes("完整数量为 3 个")));
    assert.ok(doc.factList.innerHTML.includes("CPO.1"));
});
