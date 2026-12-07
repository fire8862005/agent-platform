const CAPABILITY_TITLES = {
    "flow.versions": "历史版本",
    "flow.deployment": "部署状态",
    "flow.latest": "最新版流程",
    "flow.detail": "流程详情",
    "fab.detail": "工厂主数据详情",
    "equipment.master": "设备主数据",
    "step.master": "步骤主数据",
    "flow.step.overview": "流程步骤总览",
    "route.step.overview": "路径操作与步骤总览",
    "cn.impact.overview": "变更单绑定对象影响面",
    "route.history": "路径操作历史",
    "cpo.flow.detail": "CPO 流程详情",
    "cpo.lrcp.edc.overview": "CPO 逻辑配方与 EDC 配置详情",
    "cpo.operation.overview": "CPO 操作与步骤总览",
    "cn.overview": "变更单总览",
    "object.related": "对象关联影响面",
    "product.master": "产品主数据",
    "product.process.overview": "产品与默认流程总览",
    "lrcp.detail": "逻辑配方详情",
    "lrcp.edc.overview": "逻辑配方 EDC 计划与规格关联",
    "lrcp.equipment.overview": "逻辑配方机台映射与部署状态",
    "equipment.recipe.overview": "设备配方映射与部署状态",
    "edc.plan.detail": "EDC 计划详情",
    "edc.spec.detail": "EDC 规格详情",
    "edc.formula.detail": "计算公式详情",
    "edc.plan.formula.overview": "EDC 计划与计算公式关联",
    "assistant.capabilities": "支持的查询能力",
    "knowledge.qa": "知识库引用来源"
};

const TABLE_SPECS = {
    "assistant.capabilities": {
        emptyText: "MDS 未返回匹配记录。",
        fallback: "未提供",
        tableClass: "capability-table",
        allowEmptyTable: true,
        columns: [["能力", "capability"], ["类型", "kind"], ["可查询内容", "description"],
            ["查询条件", "parameters"], ["常见问法", "examples"]]
    },
    "knowledge.qa": {
        emptyText: "未引用知识库来源。",
        fallback: "—",
        columns: [["编号", "citationIndex"], ["文档", "sourceId"], ["章节路径", "headingPath"], ["摘录", "snippet"]]
    },
    default: {
        emptyText: "MDS 未返回匹配记录。",
        fallback: "—",
        columns: [["流程标识", "ident"], ["流程类型", "type"], ["部署状态", "state"]]
    }
};

const state = {
    busy: false,
    conversationId: null,
    ui: {}
};

function escapeHtml(value) {
    return String(value === null || value === undefined ? "" : value).replace(/[&<>"']/g, character => ({
        "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;"
    }[character]));
}

function timeLabel() {
    return new Intl.DateTimeFormat("zh-CN", { hour: "2-digit", minute: "2-digit" }).format(new Date());
}

function resultTitle(capability) {
    return CAPABILITY_TITLES[capability] || "查询结果";
}

function resultCardClass(result) {
    const classes = ["result-card"];
    if (result.displayMode === "detail") classes.push("detail-result-card");
    return classes.join(" ");
}

function resultSummary(result, rows, total) {
    const title = resultTitle(result.capability);
    if (result.displayMode === "detail") {
        return `${title} · ${rows[0]?.ident || "未找到"}`;
    }
    if (result.capability === "assistant.capabilities") {
        return `${title} · ${total} 项`;
    }
    if (result.capability === "knowledge.qa") {
        return `${title} · 引用 ${total} 处`;
    }
    return `${title} · 匹配 ${total} 条 · 显示 ${rows.length} 条`;
}

function fact(label, value, valueClass = "") {
    return `<div class="fact-row"><span>${escapeHtml(label)}</span><strong class="${valueClass}">${escapeHtml(value)}</strong></div>`;
}

function factItems(result, rows, total, timestamp = timeLabel()) {
    if (result.displayMode === "detail") {
        const detail = rows[0];
        const sections = Array.isArray(detail?.sections) ? detail.sections : [];
        const sectionTotal = sections.reduce((sum, section) => sum + (section.totalCount ?? section.rows?.length ?? 0), 0);
        const sectionDisplayed = sections.reduce((sum, section) => sum + (section.rows?.length ?? 0), 0);
        const statusText = detail
            ? `${detail.statusLabel || "已返回"} · ${detail.ident}`
            : "未找到";
        const items = [
            ["查询条件", result.criterion || detail?.ident || "—", ""],
            ["对象状态", statusText, "context-result-value"]
        ];
        if (sections.length > 0) {
            items.push(["子项总数", `${sectionTotal} 条（展示 ${sectionDisplayed} 条）`, ""]);
        }
        items.push(["数据来源", result.source || "MDS", ""], ["返回时间", timestamp, ""]);
        return items;
    }
    return [
        ["查询条件", result.criterion || "全部记录", ""],
        ["匹配数量", `${total} 条`, "context-result-value"],
        ["已展示记录", `${rows.length} 条`, ""],
        ["数据来源", result.source || "MDS", ""],
        ["返回时间", timestamp, ""]
    ];
}

function formatCellValue(value, fallback) {
    if (value === null || value === undefined || value === "") {
        return fallback;
    }
    if (Array.isArray(value)) {
        const joined = value.filter(item => item !== null && item !== undefined && item !== "").join("; ");
        return joined === "" ? fallback : joined;
    }
    return String(value);
}

function appendEmptyNotice(panel, text, doc = document) {
    const empty = doc.createElement("p");
    empty.className = "result-empty";
    empty.textContent = text;
    panel.append(empty);
}

function appendTable(panel, rows, spec, doc = document) {
    if (!rows.length && !spec.allowEmptyTable) {
        appendEmptyNotice(panel, spec.emptyText, doc);
        return;
    }
    const scroll = doc.createElement("div");
    scroll.className = "result-scroll";
    const table = doc.createElement("table");
    if (spec.tableClass) table.className = spec.tableClass;
    const thead = doc.createElement("thead");
    const headRow = doc.createElement("tr");
    for (const [label] of spec.columns) {
        const th = doc.createElement("th");
        th.textContent = label;
        headRow.append(th);
    }
    thead.append(headRow);
    const body = doc.createElement("tbody");
    for (const row of rows) {
        const line = doc.createElement("tr");
        for (const [, key] of spec.columns) {
            const cell = doc.createElement("td");
            cell.textContent = formatCellValue(row[key], spec.fallback);
            line.append(cell);
        }
        body.append(line);
    }
    table.append(thead);
    table.append(body);
    scroll.append(table);
    panel.append(scroll);
}

function detailOverviewFields(detail) {
    if (!detail || !Array.isArray(detail.fields)) {
        return [];
    }
    return detail.fields.map(field => [field.label, field.value]);
}

function appendDetailNotices(panel, notices, doc = document) {
    if (!Array.isArray(notices)) return;
    for (const text of notices) {
        if (!text) continue;
        const note = doc.createElement("p");
        note.className = "result-note";
        note.textContent = text;
        panel.append(note);
    }
}

function appendDetailSections(panel, sections, doc = document) {
    if (!Array.isArray(sections)) return;
    for (const section of sections) {
        const rows = Array.isArray(section.rows) ? section.rows : [];
        const totalCount = section.totalCount ?? rows.length;
        const heading = doc.createElement("div");
        heading.className = "detail-section-title";
        heading.textContent = `${section.title} · ${totalCount} 条`;
        panel.append(heading);
        const columns = Array.isArray(section.columns) ? section.columns.map(col => [col.label, col.key]) : [];
        if (rows.length > 0 && columns.length > 0) {
            appendTable(panel, rows, { columns, fallback: "—", allowEmptyTable: false, emptyText: section.emptyText || "无匹配记录。" }, doc);
        } else {
            appendEmptyNotice(panel, section.emptyText || "无匹配记录。", doc);
        }
        if (section.truncationNote) {
            const note = doc.createElement("p");
            note.className = "result-note";
            note.textContent = section.truncationNote;
            panel.append(note);
        }
    }
}

function appendDetailResult(panel, detail, doc = document) {
    if (!detail) {
        appendEmptyNotice(panel, "MDS 未返回匹配记录。", doc);
        return;
    }
    const overview = doc.createElement("div");
    overview.className = "detail-overview";
    for (const [label, value] of detailOverviewFields(detail)) {
        const item = doc.createElement("div");
        item.className = "detail-field";
        const display = formatCellValue(value, "—");
        item.innerHTML = `<span>${escapeHtml(label)}</span><strong>${escapeHtml(display)}</strong>`;
        overview.append(item);
    }
    panel.append(overview);
    appendDetailNotices(panel, detail.notices, doc);
    appendDetailSections(panel, detail.sections, doc);
}

function appendResultBody(panel, result, rows, doc = document) {
    if (result.displayMode === "detail") {
        appendDetailResult(panel, rows[0], doc);
        return;
    }
    const spec = TABLE_SPECS[result.capability] || TABLE_SPECS.default;
    appendTable(panel, rows, spec, doc);
}

function showResult(exchange, result, doc = document) {
    const rows = Array.isArray(result.rows) ? result.rows : [];
    const total = result.total ?? 0;
    const panel = doc.createElement("details");
    panel.className = resultCardClass(result);
    panel.open = true;
    const summary = doc.createElement("summary");
    summary.textContent = resultSummary(result, rows, total);
    panel.append(summary);
    appendResultBody(panel, result, rows, doc);
    const source = doc.createElement("div");
    source.className = "result-source";
    source.textContent = `数据来源：MDS ${result.source || "流程查询接口"}`;
    panel.append(source);
    exchange.querySelector(".bubble").append(panel);
    doc.querySelector("#fact-list").innerHTML = factItems(result, rows, total)
        .map(([label, value, valueClass]) => fact(label, value, valueClass))
        .join("");
}

function parseSseBlock(block) {
    const lines = block.split(/\r?\n/);
    const kind = lines.find(line => line.startsWith("event:"))?.slice(6).trim();
    const data = lines.filter(line => line.startsWith("data:")).map(line => line.slice(5).trimStart());
    if (!kind || !data.length) return null;
    return { kind, data: JSON.parse(data.join("\n")) };
}

function drainSseBuffer(buffer, onEvent) {
    let remaining = buffer;
    let boundary;
    while ((boundary = /\r?\n\r?\n/.exec(remaining))) {
        const parsed = parseSseBlock(remaining.slice(0, boundary.index));
        remaining = remaining.slice(boundary.index + boundary[0].length);
        if (parsed) onEvent(parsed.kind, parsed.data);
    }
    return remaining;
}

async function readEvents(response, onEvent) {
    const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
    let buffer = "";
    try {
        while (true) {
            const { done, value } = await reader.read();
            if (done) return;
            buffer += value;
            buffer = drainSseBuffer(buffer, onEvent);
        }
    } finally {
        reader.releaseLock();
    }
}

function appendMessage(role, text) {
    const user = role === "user";
    const article = document.createElement("article");
    article.className = `message ${user ? "user-message" : "assistant-message"}`;
    article.innerHTML = `<div class="avatar ${user ? "user-avatar" : "assistant-avatar"}" aria-hidden="true">${user ? "你" : "✦"}</div>
        <div class="message-body"><div class="message-meta"><strong>${user ? "你" : "助手"}</strong><time>${timeLabel()}</time></div>
        <div class="bubble"><p>${escapeHtml(text)}</p></div></div>`;
    state.ui.list.append(article);
    article.scrollIntoView({ behavior: "smooth", block: "nearest" });
    return article.querySelector(".bubble p");
}

function setBusy(value) {
    state.busy = value;
    state.ui.send.disabled = value || !state.ui.input.value.trim();
    document.querySelector("#new-conversation").disabled = value;
    document.querySelector("#delete-all-conversations").disabled = value;
    document.querySelector("[data-action=clear]").disabled = value;
    document.querySelectorAll(".conversation-item").forEach(button => { button.disabled = value; });
    state.ui.typing.hidden = !value;
    state.ui.status.textContent = value ? "正在查询 MDS…" : "已连接";
    state.ui.connectionText.textContent = value ? "正在查询真实数据" : "接口与会话已连接";
}

function setDraft(value) {
    state.ui.input.value = value;
    state.ui.charCount.textContent = `${value.length} / 500`;
    state.ui.input.style.height = "auto";
    state.ui.input.style.height = `${Math.min(state.ui.input.scrollHeight, 132)}px`;
    if (!state.busy) state.ui.send.disabled = !value.trim();
}

function updateQueryContext(message, queryState, description) {
    document.querySelector("#query-title").textContent = message;
    document.querySelector("#query-state").textContent = queryState;
    document.querySelector("#query-description").textContent = description;
}

async function getSession() {
    const response = await fetch("/api/session", { cache: "no-store", redirect: "manual", credentials: "same-origin" });
    if (!response.ok) throw new Error("会话已失效，请从 MaxKey 门户重新进入。");
    return response.json();
}

async function loadConversation(id) {
    const response = await fetch(`/api/conversations/${encodeURIComponent(id)}`, { cache: "no-store", credentials: "same-origin" });
    if (!response.ok) throw new Error("无法读取会话历史。");
    const history = await response.json();
    state.ui.list.replaceChildren();
    for (const turn of history.turns || []) {
        appendMessage("user", turn.question);
        appendMessage("assistant", turn.answer);
    }
}

function buildConversationButton(item) {
    const button = document.createElement("button");
    button.type = "button";
    button.className = `conversation-item ${item.id === state.conversationId ? "active" : ""}`;
    button.disabled = state.busy;
    button.textContent = item.title || "新会话";
    button.title = item.title || "新会话";
    button.addEventListener("click", async () => {
        state.conversationId = item.id;
        localStorage.setItem("mdsConversationId", state.conversationId);
        await loadConversation(state.conversationId);
        await refreshConversationList();
    });
    return button;
}

async function refreshConversationList() {
    const response = await fetch("/api/conversations", { cache: "no-store", credentials: "same-origin" });
    if (!response.ok) throw new Error("无法读取会话列表。");
    const conversations = await response.json();
    const nav = document.querySelector("#conversation-list");
    nav.replaceChildren();
    for (const item of conversations) {
        nav.append(buildConversationButton(item));
    }
}

async function deleteWithCsrf(path) {
    const session = await getSession();
    return fetch(path, {
        method: "DELETE",
        headers: { [session.csrfHeader]: session.csrf },
        credentials: "same-origin"
    });
}

async function createConversation() {
    const session = await getSession();
    const response = await fetch("/api/conversations", {
        method: "POST",
        headers: { [session.csrfHeader]: session.csrf },
        credentials: "same-origin"
    });
    if (!response.ok) throw new Error("无法新建会话。");
    const created = await response.json();
    state.conversationId = created.id;
    localStorage.setItem("mdsConversationId", state.conversationId);
    return state.conversationId;
}

async function connect() {
    try {
        const session = await getSession();
        document.querySelector("#identity").textContent = session.username;
        document.querySelector("#identity").title = `当前用户：${session.username}`;
        state.ui.status.textContent = "已连接";
        state.ui.connectionText.textContent = "接口与会话已连接";
        state.ui.send.disabled = !state.ui.input.value.trim();
        if (!state.conversationId) await createConversation();
        await loadConversation(state.conversationId);
        await refreshConversationList();
    } catch (error) {
        state.ui.status.textContent = "等待登录";
        state.ui.connectionText.textContent = error.message;
    }
}

const CHAT_EVENT_HANDLERS = {
    start(data) {
        state.ui.status.textContent = data.notice || "正在查询 MDS…";
        if (data.executionId) document.querySelector("#execution-id").textContent = data.executionId;
        return false;
    },
    "mds-result"(data, context) {
        showResult(context.exchange, data);
        updateQueryContext(context.message, data.total ? "已完成" : "无匹配", "按当前账号权限返回。");
        return false;
    },
    complete(data, context) {
        context.answer.textContent = data.result?.answer || context.answer.textContent;
        if (data.executionId) document.querySelector("#execution-id").textContent = data.executionId;
        return true;
    },
    "mds-notice"(data, context) {
        context.answer.textContent = data.notice;
        const label = data.code === "QUERY_CLARIFY" ? "待补充"
            : data.code === "KNOWLEDGE_NO_EVIDENCE" ? "无依据" : "未接入";
        updateQueryContext(context.message, label, context.answer.textContent);
        return true;
    },
    error(data, context) {
        context.answer.textContent = data.notice || "查询失败，请重试。";
        updateQueryContext(context.message, "查询失败", context.answer.textContent);
        return true;
    }
};

function applyChatEvent(kind, data, context) {
    const handler = CHAT_EVENT_HANDLERS[kind];
    return handler ? handler(data, context) : false;
}

async function handleChatSubmit(event) {
    event.preventDefault();
    const message = state.ui.input.value.trim();
    if (!message || state.busy) return;
    const requestConversationId = state.conversationId;
    setDraft("");
    appendMessage("user", message);
    const answer = appendMessage("assistant", "");
    const exchange = answer.closest(".message");
    let finished = false;
    document.querySelector("#fact-list").textContent = "";
    document.querySelector("#execution-id").textContent = "等待请求";
    updateQueryContext(message, "查询中", "助手正在按当前账号权限读取 MDS 数据。");
    setBusy(true);
    try {
        const session = await getSession();
        const response = await fetch("/api/chat", {
            method: "POST",
            headers: { "Content-Type": "application/json", "Accept": "text/event-stream", [session.csrfHeader]: session.csrf },
            credentials: "same-origin",
            body: JSON.stringify({ message, conversationId: requestConversationId })
        });
        if (!response.ok) throw new Error(response.status === 403 ? "会话已失效或没有查询权限。" : "MDS 查询暂时不可用，请稍后重试。");
        await readEvents(response, (kind, data) => {
            finished = applyChatEvent(kind, data, { message, answer, exchange }) || finished;
        });
        if (!finished) throw new Error("连接中断，未收到完整结果。");
        await refreshConversationList();
    } catch (error) {
        answer.textContent = error.message;
        updateQueryContext(message, "查询失败", error.message);
    } finally {
        setBusy(false);
        exchange.scrollIntoView({ block: "nearest" });
        state.ui.input.focus({ preventScroll: true });
    }
}

async function handleLogoutSubmit(event) {
    event.preventDefault();
    if (state.ui.logoutButton.disabled) return;
    state.ui.logoutButton.disabled = true;
    try {
        const session = await getSession();
        const token = document.querySelector("#logout-csrf");
        token.name = session.csrfParameter;
        token.value = session.csrf;
        state.ui.logoutForm.submit();
    } catch (error) {
        state.ui.status.textContent = error.message;
        state.ui.logoutButton.disabled = false;
    }
}

async function resetConversationAfterDelete(confirmText, path, errorMessage) {
    if (confirmText && !confirm(confirmText)) return;
    try {
        if (path) {
            const response = await deleteWithCsrf(path);
            if (!response.ok) throw new Error(errorMessage);
        }
        await createConversation();
        state.ui.list.replaceChildren();
        await refreshConversationList();
    } catch (error) {
        state.ui.status.textContent = error.message;
    }
}

function setSidebarOpen(open, returnFocus = false) {
    state.ui.sidebar.classList.toggle("open", open);
    state.ui.shell.classList.toggle("nav-open", open);
    state.ui.menuButton.setAttribute("aria-expanded", String(open));
    if (open) state.ui.sidebar.querySelector(".nav-item")?.focus();
    else if (returnFocus) state.ui.menuButton.focus();
}

function bindQuickActions() {
    document.querySelectorAll("[data-prompt]").forEach(button => button.addEventListener("click", () => {
        setDraft(button.dataset.prompt);
        state.ui.form.requestSubmit();
    }));
    document.querySelectorAll("[data-draft]").forEach(button => button.addEventListener("click", () => {
        setDraft(button.dataset.draft);
        state.ui.input.focus();
    }));
    document.querySelector("[data-action=clear]").addEventListener("click", () =>
        resetConversationAfterDelete("删除当前会话的全部历史？此操作无法撤销。",
            `/api/conversations/${encodeURIComponent(state.conversationId)}`, "删除会话失败。"));
    document.querySelector("#new-conversation").addEventListener("click", () =>
        resetConversationAfterDelete(null, null, null));
    document.querySelector("#delete-all-conversations").addEventListener("click", () =>
        resetConversationAfterDelete("清空你名下的全部会话历史？此操作无法撤销。", "/api/conversations", "清空会话失败。"));
}

function bindSidebar() {
    state.ui.menuButton.addEventListener("click", () => setSidebarOpen(!state.ui.sidebar.classList.contains("open")));
    document.querySelector("[data-action=close-sidebar]").addEventListener("click", () => setSidebarOpen(false, true));
    document.querySelectorAll(".nav-item").forEach(link => link.addEventListener("click", () => setSidebarOpen(false)));
    document.addEventListener("keydown", event => {
        if (event.key === "Escape" && state.ui.sidebar.classList.contains("open")) setSidebarOpen(false, true);
    });
    window.addEventListener("resize", () => { if (window.innerWidth > 980) setSidebarOpen(false); });
}

function initApp() {
    const form = document.querySelector("#composer");
    const logoutForm = document.querySelector("#logout-form");
    state.conversationId = localStorage.getItem("mdsConversationId");
    state.ui = {
        form,
        input: document.querySelector("#message-input"),
        send: form.querySelector(".send-button"),
        status: document.querySelector("#service-status-text"),
        connectionText: document.querySelector("#connection-text"),
        list: document.querySelector("#message-list"),
        typing: document.querySelector("#typing-row"),
        logoutForm,
        logoutButton: logoutForm.querySelector("button"),
        charCount: document.querySelector("#char-count"),
        sidebar: document.querySelector("#sidebar-navigation"),
        shell: document.querySelector(".app-shell"),
        menuButton: document.querySelector("[data-action=toggle-sidebar]")
    };
    logoutForm.addEventListener("submit", handleLogoutSubmit);
    form.addEventListener("submit", handleChatSubmit);
    state.ui.input.addEventListener("input", () => setDraft(state.ui.input.value));
    state.ui.input.addEventListener("keydown", event => {
        if (event.key === "Enter" && !event.shiftKey && !event.isComposing) {
            event.preventDefault();
            form.requestSubmit();
        }
    });
    bindQuickActions();
    bindSidebar();
    connect();
}

if (typeof module !== "undefined" && module.exports) {
    module.exports = {
        escapeHtml,
        resultTitle,
        resultSummary,
        resultCardClass,
        factItems,
        detailOverviewFields,
        formatCellValue,
        parseSseBlock,
        drainSseBuffer,
        appendTable,
        appendDetailResult,
        showResult
    };
} else {
    initApp();
}
