const form = document.querySelector("#composer");
const input = document.querySelector("#message-input");
const send = form.querySelector(".send-button");
const status = document.querySelector("#service-status-text");
const connectionText = document.querySelector("#connection-text");
const list = document.querySelector("#message-list");
const typing = document.querySelector("#typing-row");
const logoutForm = document.querySelector("#logout-form");
const logoutButton = logoutForm.querySelector("button");
const charCount = document.querySelector("#char-count");
let busy = false;
let conversationId = localStorage.getItem("mdsConversationId");

function escapeHtml(value) {
    return String(value === null || value === undefined ? "" : value).replace(/[&<>"']/g, character => ({
        "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;"
    }[character]));
}

function timeLabel() {
    return new Intl.DateTimeFormat("zh-CN", { hour: "2-digit", minute: "2-digit" }).format(new Date());
}

function appendMessage(role, text) {
    const user = role === "user";
    const article = document.createElement("article");
    article.className = `message ${user ? "user-message" : "assistant-message"}`;
    article.innerHTML = `<div class="avatar ${user ? "user-avatar" : "assistant-avatar"}" aria-hidden="true">${user ? "你" : "✦"}</div>
        <div class="message-body"><div class="message-meta"><strong>${user ? "你" : "助手"}</strong><time>${timeLabel()}</time></div>
        <div class="bubble"><p>${escapeHtml(text)}</p></div></div>`;
    list.append(article);
    article.scrollIntoView({ behavior: "smooth", block: "nearest" });
    return article.querySelector(".bubble p");
}

function setBusy(value) {
    busy = value;
    send.disabled = value || !input.value.trim();
    document.querySelector("#new-conversation").disabled = value;
    document.querySelector("#delete-all-conversations").disabled = value;
    document.querySelector("[data-action=clear]").disabled = value;
    document.querySelectorAll(".conversation-item").forEach(button => { button.disabled = value; });
    typing.hidden = !value;
    status.textContent = value ? "正在查询 MDS…" : "已连接";
    connectionText.textContent = value ? "正在查询真实数据" : "接口与会话已连接";
}

function setDraft(value) {
    input.value = value;
    charCount.textContent = `${value.length} / 500`;
    input.style.height = "auto";
    input.style.height = `${Math.min(input.scrollHeight, 132)}px`;
    if (!busy) send.disabled = !value.trim();
}

function updateQueryContext(message, state, description) {
    document.querySelector("#query-title").textContent = message;
    document.querySelector("#query-state").textContent = state;
    document.querySelector("#query-description").textContent = description;
}

function showResult(exchange, result) {
    const rows = Array.isArray(result.rows) ? result.rows : [];
    const total = result.total === null || result.total === undefined ? 0 : result.total;
    const isDetail = result.displayMode === "detail";
    const isEquipment = result.capability === "equipment.master";
    const isEquipmentList = result.capability === "equipment.list";
    const isFlowStepOverview = result.capability === "flow.step.overview";
    const isCpoDetail = result.capability === "cpo.flow.detail";
    const isCpoOverview = result.capability === "cpo.operation.overview";
    const isCapabilityList = result.capability === "assistant.capabilities";
    const panel = document.createElement("details");
    panel.className = `result-card ${isDetail ? "detail-result-card" : ""} ${isFlowStepOverview || isCpoOverview ? "matrix-result-card" : ""}`;
    panel.open = true;
    const summary = document.createElement("summary");
    const titles = { "flow.versions": "历史版本", "flow.deployment": "部署状态", "flow.latest": "最新版流程",
        "flow.detail": "流程详情", "equipment.master": "设备主数据",
        "equipment.list": "设备列表", "step.master": "步骤主数据", "flow.step.overview": "流程步骤总览",
        "cpo.flow.detail": "CPO 流程详情", "cpo.operation.overview": "CPO 操作与步骤总览" };
    const title = isCapabilityList ? "支持的查询能力" : titles[result.capability] || "查询结果";
    summary.textContent = isDetail
        ? `${title} · ${rows[0]?.ident || "未找到"}`
        : isFlowStepOverview || isCpoOverview
            ? `${title} · 操作 ${total} 条 · 展示 ${rows.length} 条`
            : isCapabilityList
                ? `${title} · ${total} 项`
            : `${title} · 匹配 ${total} 条 · 显示 ${rows.length} 条`;
    panel.append(summary);
    if (isDetail) {
        appendDetailResult(panel, rows[0]);
    } else if (isCpoOverview) {
        appendCpoOperationOverview(panel, rows);
    } else if (isFlowStepOverview) {
        appendFlowStepOverview(panel, rows);
    } else if (isCapabilityList) {
        appendCapabilityList(panel, rows);
    } else if (rows.length) {
        const scroll = document.createElement("div");
        scroll.className = "result-scroll";
        const table = document.createElement("table");
        const columns = isEquipmentList
            ? [["设备标识", "ident"], ["设备类别", "category"], ["工作状态", "workState"], ["部署状态", "state"]]
            : [["流程标识", "ident"], ["流程类型", "type"], ["部署状态", "state"]];
        table.innerHTML = `<thead><tr>${columns.map(column => `<th>${column[0]}</th>`).join("")}</tr></thead><tbody></tbody>`;
        const body = table.querySelector("tbody");
        for (const row of rows) {
            const line = document.createElement("tr");
            for (const [, key] of columns) {
                const value = row[key];
                const cell = document.createElement("td");
                cell.textContent = value || "—";
                line.append(cell);
            }
            body.append(line);
        }
        scroll.append(table);
        panel.append(scroll);
    } else {
        const empty = document.createElement("p");
        empty.className = "result-empty";
        empty.textContent = "MDS 未返回匹配记录。";
        panel.append(empty);
    }
    const source = document.createElement("div");
    source.className = "result-source";
    source.textContent = `数据来源：MDS ${result.source || "流程查询接口"}`;
    panel.append(source);
    exchange.querySelector(".bubble").append(panel);

    const showsOperations = (isDetail || isCpoDetail) && Array.isArray(rows[0]?.operations);
    const displayed = showsOperations ? (rows[0]?.operations?.length ?? 0) : rows.length;
    if (isFlowStepOverview || isCpoOverview) {
        const matched = rows.filter(row => row.stepName || row.capability || row.stepType || row.state).length;
        document.querySelector("#fact-list").innerHTML = [
            fact("查询条件", result.criterion || "未指定流程"),
            fact(isCpoOverview ? "CPO 对应操作数量" : "流程操作数量", `${total} 条`, "context-result-value"),
            fact("已关联步骤", `${matched} 条`),
            fact("未关联步骤", `${Math.max(rows.length - matched, 0)} 条`),
            fact("数据来源", "MDS"),
            fact("返回时间", timeLabel())
        ].join("");
    } else {
        document.querySelector("#fact-list").innerHTML = [
            fact("查询条件", result.criterion || "全部流程"),
            fact("匹配数量", `${total} 条`, "context-result-value"),
            fact(showsOperations ? "已展示操作" : "已展示记录", `${displayed} 条`),
            fact("数据来源", "MDS"),
            fact("返回时间", timeLabel())
        ].join("");
    }
}

function fact(label, value, valueClass = "") {
    return `<div class="fact-row"><span>${escapeHtml(label)}</span><strong class="${valueClass}">${escapeHtml(value)}</strong></div>`;
}

function appendDetailResult(panel, detail) {
    if (!detail) {
        const empty = document.createElement("p");
        empty.className = "result-empty";
        empty.textContent = "MDS 未返回匹配记录。";
        panel.append(empty);
        return;
    }
    const overview = document.createElement("div");
    overview.className = "detail-overview";
    const fields = detail.fields?.map(field => [field.label, field.value]) ?? (
        detail.stepName !== undefined
            ? [
                ["步骤标识", detail.ident],
                ["步骤名称", detail.stepName],
                ["描述", detail.description],
                ["能力", detail.capability],
                ["步骤类型", detail.type],
                ["部署状态", detail.state]
            ]
            : [
                ["流程标识", detail.ident],
                ["流程 ID", detail.processId],
                ["版本", detail.version],
                ["流程类型", detail.procType],
                ["描述", detail.description]
            ]);
    for (const [label, value] of fields) {
        const item = document.createElement("div");
        item.className = "detail-field";
        item.innerHTML = `<span>${escapeHtml(label)}</span><strong>${escapeHtml(value || "—")}</strong>`;
        overview.append(item);
    }
    panel.append(overview);
    if (!Array.isArray(detail.operations)) return;
    const operations = detail.operations;
    const heading = document.createElement("div");
    heading.className = "detail-section-title";
    heading.textContent = `操作列表 · ${detail.operationCount ?? operations.length} 个`;
    panel.append(heading);
    if (operations.length) {
        const scroll = document.createElement("div");
        scroll.className = "result-scroll";
        const table = document.createElement("table");
        const isCpo = detail.operations.some(operation => operation.routeIdent !== undefined);
        const columns = isCpo
            ? [["操作号", "operationNo"], ["Route", "routeIdent"], ["Step", "stepIdent"], ["类型", "stepType"],
                ["能力", "capability"], ["操作说明", "description"], ["Logical Recipe", "logicalRecipe"],
                ["EDC Plan", "edcPlan"], ["EDC Spec", "edcSpec"], ["Corresponding", "correspondingOperations"]]
            : [["操作号", "operationNo"], ["步骤 ID", "stepId"]];
        table.innerHTML = `<thead><tr>${columns.map(column => `<th>${column[0]}</th>`).join("")}</tr></thead><tbody></tbody>`;
        const body = table.querySelector("tbody");
        for (const operation of operations) {
            const line = document.createElement("tr");
            for (const [, key] of columns) {
                const cell = document.createElement("td");
                cell.textContent = Array.isArray(operation[key]) ? operation[key].join("; ") || "—" : operation[key] || "—";
                line.append(cell);
            }
            body.append(line);
        }
        scroll.append(table);
        panel.append(scroll);
    }
    if ((detail.operationCount ?? operations.length) > operations.length) {
        const note = document.createElement("p");
        note.className = "result-note";
        note.textContent = `页面展示前 ${operations.length} 个操作，完整数量为 ${detail.operationCount} 个。`;
        panel.append(note);
    }
}

function appendFlowStepOverview(panel, rows) {
    if (!rows.length) {
        const empty = document.createElement("p");
        empty.className = "result-empty";
        empty.textContent = "MDS 未返回流程操作。";
        panel.append(empty);
        return;
    }
    const scroll = document.createElement("div");
    scroll.className = "result-scroll";
    const table = document.createElement("table");
    const columns = [["操作号", "operationNo"], ["步骤标识", "stepIdent"], ["步骤名称", "stepName"],
        ["能力", "capability"], ["步骤类型", "stepType"], ["部署状态", "state"]];
    table.innerHTML = `<thead><tr>${columns.map(column => `<th>${column[0]}</th>`).join("")}</tr></thead><tbody></tbody>`;
    const body = table.querySelector("tbody");
    for (const row of rows) {
        const line = document.createElement("tr");
        for (const [, key] of columns) {
            const cell = document.createElement("td");
            cell.textContent = row[key] || "未返回";
            line.append(cell);
        }
        body.append(line);
    }
    scroll.append(table);
    panel.append(scroll);
}

function appendCpoOperationOverview(panel, rows) {
    if (!rows.length) {
        const empty = document.createElement("p");
        empty.className = "result-empty";
        empty.textContent = "MDS 未返回 CPO 对应操作。";
        panel.append(empty);
        return;
    }
    const scroll = document.createElement("div");
    scroll.className = "result-scroll";
    const table = document.createElement("table");
    const columns = [["操作号", "operationNo"], ["Route", "routeIdent"], ["步骤标识", "stepIdent"],
        ["步骤名称", "stepName"], ["能力", "capability"], ["类型", "stepType"], ["部署状态", "state"],
        ["Logical Recipe", "logicalRecipe"], ["EDC Plan", "edcPlan"], ["EDC Spec", "edcSpec"]];
    table.innerHTML = `<thead><tr>${columns.map(column => `<th>${column[0]}</th>`).join("")}</tr></thead><tbody></tbody>`;
    const body = table.querySelector("tbody");
    for (const row of rows) {
        const line = document.createElement("tr");
        for (const [, key] of columns) {
            const cell = document.createElement("td");
            cell.textContent = row[key] || "未返回";
            line.append(cell);
        }
        body.append(line);
    }
    scroll.append(table);
    panel.append(scroll);
}

function appendCapabilityList(panel, rows) {
    const columns = [["能力", "capability"], ["类型", "kind"], ["可查询内容", "description"],
        ["查询条件", "parameters"], ["常见问法", "examples"]];
    const table = document.createElement("table");
    table.className = "capability-table";
    table.innerHTML = `<thead><tr>${columns.map(column => `<th>${column[0]}</th>`).join("")}</tr></thead><tbody></tbody>`;
    const body = table.querySelector("tbody");
    for (const row of rows) {
        const line = document.createElement("tr");
        for (const [, key] of columns) {
            const cell = document.createElement("td");
            cell.textContent = row[key] || "未提供";
            line.append(cell);
        }
        body.append(line);
    }
    const scroll = document.createElement("div");
    scroll.className = "result-scroll";
    scroll.append(table);
    panel.append(scroll);
}

async function readEvents(response, onEvent) {
    const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
    let buffer = "";
    try {
        while (true) {
            const { done, value } = await reader.read();
            if (done) return;
            buffer += value;
            let boundary;
            while ((boundary = /\r?\n\r?\n/.exec(buffer))) {
                const block = buffer.slice(0, boundary.index);
                buffer = buffer.slice(boundary.index + boundary[0].length);
                const lines = block.split(/\r?\n/);
                const kind = lines.find(line => line.startsWith("event:"))?.slice(6).trim();
                const data = lines.filter(line => line.startsWith("data:")).map(line => line.slice(5).trimStart());
                if (kind && data.length) onEvent(kind, JSON.parse(data.join("\n")));
            }
        }
    } finally {
        reader.releaseLock();
    }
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
    list.replaceChildren();
    for (const turn of history.turns || []) {
        appendMessage("user", turn.question);
        appendMessage("assistant", turn.answer);
    }
}

async function refreshConversationList() {
    const response = await fetch("/api/conversations", { cache: "no-store", credentials: "same-origin" });
    if (!response.ok) throw new Error("无法读取会话列表。");
    const conversations = await response.json();
    const nav = document.querySelector("#conversation-list");
    nav.replaceChildren();
    for (const item of conversations) {
        const button = document.createElement("button");
        button.type = "button";
        button.className = `conversation-item ${item.id === conversationId ? "active" : ""}`;
        button.disabled = busy;
        button.textContent = item.title || "新会话";
        button.title = item.title || "新会话";
        button.addEventListener("click", async () => {
            conversationId = item.id;
            localStorage.setItem("mdsConversationId", conversationId);
            await loadConversation(conversationId);
            await refreshConversationList();
        });
        nav.append(button);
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
    conversationId = created.id;
    localStorage.setItem("mdsConversationId", conversationId);
    return conversationId;
}

async function connect() {
    try {
        const session = await getSession();
        document.querySelector("#identity").textContent = session.username;
        document.querySelector("#identity").title = `当前用户：${session.username}`;
        status.textContent = "已连接";
        connectionText.textContent = "接口与会话已连接";
        send.disabled = !input.value.trim();
        if (!conversationId) await createConversation();
        await loadConversation(conversationId);
        await refreshConversationList();
    } catch (error) {
        status.textContent = "等待登录";
        connectionText.textContent = error.message;
    }
}

logoutForm.addEventListener("submit", async event => {
    event.preventDefault();
    if (logoutButton.disabled) return;
    logoutButton.disabled = true;
    try {
        const session = await getSession();
        const token = document.querySelector("#logout-csrf");
        token.name = session.csrfParameter;
        token.value = session.csrf;
        logoutForm.submit();
    } catch (error) {
        status.textContent = error.message;
        logoutButton.disabled = false;
    }
});

form.addEventListener("submit", async event => {
    event.preventDefault();
    const message = input.value.trim();
    if (!message || busy) return;
    const requestConversationId = conversationId;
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
            if (kind === "start") {
                status.textContent = data.notice || "正在查询 MDS…";
                if (data.executionId) document.querySelector("#execution-id").textContent = data.executionId;
            }
            if (kind === "mds-result") {
                showResult(exchange, data);
                updateQueryContext(message, data.total ? "已完成" : "无匹配", "按当前账号权限返回。");
            }
            if (kind === "complete") {
                answer.textContent = data.result?.answer || answer.textContent;
                if (data.executionId) document.querySelector("#execution-id").textContent = data.executionId;
                finished = true;
            }
            if (kind === "mds-notice") {
                answer.textContent = data.notice;
                updateQueryContext(message, data.code === "QUERY_CLARIFY" ? "待补充" : "未接入", answer.textContent);
                finished = true;
            }
            if (kind === "error") {
                answer.textContent = data.notice || "查询失败，请重试。";
                updateQueryContext(message, "查询失败", answer.textContent);
                finished = true;
            }
        });
        if (!finished) throw new Error("连接中断，未收到完整结果。");
        await refreshConversationList();
    } catch (error) {
        answer.textContent = error.message;
        updateQueryContext(message, "查询失败", error.message);
    } finally {
        setBusy(false);
        answer.closest(".message").scrollIntoView({ block: "nearest" });
        input.focus({ preventScroll: true });
    }
});

input.addEventListener("input", () => setDraft(input.value));
input.addEventListener("keydown", event => {
    if (event.key === "Enter" && !event.shiftKey && !event.isComposing) {
        event.preventDefault();
        form.requestSubmit();
    }
});

document.querySelectorAll("[data-prompt]").forEach(button => button.addEventListener("click", () => {
    setDraft(button.dataset.prompt);
    form.requestSubmit();
}));
document.querySelectorAll("[data-draft]").forEach(button => button.addEventListener("click", () => {
    setDraft(button.dataset.draft);
    input.focus();
}));
document.querySelector("[data-action=clear]").addEventListener("click", async () => {
    if (!confirm("删除当前会话的全部历史？此操作无法撤销。")) return;
    try {
        const response = await deleteWithCsrf(`/api/conversations/${encodeURIComponent(conversationId)}`);
        if (!response.ok) throw new Error("删除会话失败。");
        await createConversation();
        list.replaceChildren();
        await refreshConversationList();
    } catch (error) {
        status.textContent = error.message;
    }
});

document.querySelector("#new-conversation").addEventListener("click", async () => {
    try {
        await createConversation();
        list.replaceChildren();
        await refreshConversationList();
    } catch (error) {
        status.textContent = error.message;
    }
});

document.querySelector("#delete-all-conversations").addEventListener("click", async () => {
    if (!confirm("清空你名下的全部会话历史？此操作无法撤销。")) return;
    try {
        const response = await deleteWithCsrf("/api/conversations");
        if (!response.ok) throw new Error("清空会话失败。");
        await createConversation();
        list.replaceChildren();
        await refreshConversationList();
    } catch (error) {
        status.textContent = error.message;
    }
});

const sidebar = document.querySelector("#sidebar-navigation");
const shell = document.querySelector(".app-shell");
const menuButton = document.querySelector("[data-action=toggle-sidebar]");
function setSidebarOpen(open, returnFocus = false) {
    sidebar.classList.toggle("open", open);
    shell.classList.toggle("nav-open", open);
    menuButton.setAttribute("aria-expanded", String(open));
    if (open) sidebar.querySelector(".nav-item")?.focus();
    else if (returnFocus) menuButton.focus();
}
menuButton.addEventListener("click", () => setSidebarOpen(!sidebar.classList.contains("open")));
document.querySelector("[data-action=close-sidebar]").addEventListener("click", () => setSidebarOpen(false, true));
document.querySelectorAll(".nav-item").forEach(link => link.addEventListener("click", () => setSidebarOpen(false)));
document.addEventListener("keydown", event => {
    if (event.key === "Escape" && sidebar.classList.contains("open")) setSidebarOpen(false, true);
});
window.addEventListener("resize", () => { if (window.innerWidth > 980) setSidebarOpen(false); });

connect();
