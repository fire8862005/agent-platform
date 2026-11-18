(() => {
    "use strict";

    const state = { controller: null, executionId: null, busy: false, eventCursor: 0, syncing: null, initialized: false,
        pendingInteractionId: null };
    const list = document.querySelector("#message-list");
    const form = document.querySelector("#composer");
    const input = document.querySelector("#message-input");
    const count = document.querySelector("#char-count");
    const typing = document.querySelector("#typing-row");
    const send = document.querySelector(".send-button");
    const executionId = document.querySelector("#execution-id");
    const phase = document.querySelector("#phase-badge");
    const taskTitle = document.querySelector("#task-title");
    const taskDescription = document.querySelector("#task-description");
    const factList = document.querySelector("#fact-list");
    const eventList = document.querySelector("#event-list");
    const toast = document.querySelector("#toast");
    const serviceStatus = document.querySelector("#service-status-text");
    const shell = document.querySelector(".app-shell");
    const sidebar = document.querySelector(".sidebar");
    const menuButton = document.querySelector("[data-action=toggle-sidebar]");
    const cursorKey = "agent-studio-task-event-cursor";
    const placeNames = { SHA: "上海", PEK: "北京", HGH: "杭州", CAN: "广州" };

    function escapeHtml(value) {
        return String(value).replace(/[&<>"']/g, character => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[character]));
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
            <div class="bubble"><p>${escapeHtml(text || "")}</p></div></div>`;
        list.appendChild(article);
        article.scrollIntoView({ behavior: "smooth", block: "nearest" });
        return article.querySelector(".bubble p");
    }

    function renderContent(target, text, format = "PLAIN_TEXT") {
        const value = String(text || "");
        target.dataset.raw = value;
        target.dataset.format = format;
        if (format !== "MARKDOWN") {
            target.textContent = value;
            return;
        }
        // Markdown is opt-in and deliberately limited to safe text and http(s) links.
        let html = escapeHtml(value);
        html = html.replace(/\[([^\]]+)\]\((https?:\/\/[^\s)]+)\)/g,
            '<a href="$2" target="_blank" rel="noopener noreferrer">$1</a>');
        html = html.replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>");
        html = html.replace(/`([^`]+)`/g, "<code>$1</code>").replace(/\r?\n/g, "<br>");
        target.innerHTML = html;
    }

    function setBusy(value) {
        state.busy = value;
        typing.hidden = !value;
        send.disabled = value || !state.pendingInteractionId;
        input.disabled = value;
        if (!value) input.focus();
    }

    function showToast(message) {
        toast.textContent = message;
        toast.classList.add("show");
        window.setTimeout(() => toast.classList.remove("show"), 3600);
    }

    function factRow(label, value) {
        return `<div class="fact-row"><span>${escapeHtml(label)}</span><strong>${escapeHtml(value)}</strong></div>`;
    }

    function updateTask(task) {
        state.pendingInteractionId = task.runStatus === "WAITING_FOR_INPUT" ? task.pendingInteractionId : null;
        send.disabled = state.busy || !state.pendingInteractionId;
        if (state.eventCursor > task.eventCursor) {
            state.eventCursor = 0;
            try { window.sessionStorage.removeItem(cursorKey); } catch (_) { /* cursor remains in memory */ }
        }
        const phaseLabels = {
            DRAFT: "待完善", QUOTED: "已有方案", CONFIRMED: "已确认", SUBMITTING: "处理中",
            UNCERTAIN: "待核实", BOOKED: "已完成", REJECTED: "未通过"
        };
        const runLabels = {
            CREATED: "准备开始", RUNNING: "处理中", WAITING_FOR_INPUT: "等待你继续对话",
            WAITING_FOR_APPROVAL: "等待审批", COMPLETED: "任务完成", FAILED: "执行失败", CANCELLED: "已停止"
        };
        const origin = placeNames[task.origin] || task.origin;
        const destination = placeNames[task.destination] || task.destination;
        phase.textContent = phaseLabels[task.phase] || task.phase;
        taskTitle.textContent = `${origin} → ${destination}`;
        taskDescription.textContent = task.pendingPrompt || runLabels[task.runStatus] || "任务已载入";
        const facts = [
            factRow("出行日期", task.date),
            factRow("路线", `${origin} → ${destination}`),
            factRow("总预算", `¥${task.maxTotalCny}`),
            factRow("任务状态", `${phaseLabels[task.phase] || task.phase} · ${runLabels[task.runStatus] || task.runStatus}`),
            task.orderId ? factRow("订单号", task.orderId) : ""
        ].filter(Boolean);
        factList.innerHTML = facts.join("");
        if (state.executionId) executionId.textContent = state.executionId;
    }

    function appendTaskEvent(payload) {
        if (!payload) return;
        const cursor = Number(payload.cursor);
        if (!Number.isSafeInteger(cursor) || cursor <= state.eventCursor) return;
        const empty = eventList.querySelector(".empty-fact");
        if (empty) empty.remove();
        const row = document.createElement("div");
        row.className = "event-row";
        const summary = document.createElement("span");
        summary.textContent = payload.summary || "任务进度已记录。";
        const detail = document.createElement("time");
        detail.textContent = `版本 ${payload.taskVersion ?? "—"} · ${timeLabel()}`;
        row.append(summary, detail);
        eventList.prepend(row);
        while (eventList.children.length > 6) eventList.lastElementChild.remove();
        state.eventCursor = cursor;
        try { window.sessionStorage.setItem(cursorKey, String(cursor)); } catch (_) { /* cursor remains in memory */ }
    }

    function handleEvent(eventName, payload, assistantText) {
        if (!payload) return;
        if (eventName === "start") {
            state.executionId = payload.executionId || state.executionId;
            executionId.textContent = state.executionId || "执行已开始";
        } else if (eventName === "delta") {
            const format = payload.format || assistantText.dataset.format || "PLAIN_TEXT";
            const raw = (assistantText.dataset.raw || "") + (payload.text || "");
            renderContent(assistantText, raw, format);
        } else if (eventName === "complete") {
            const result = payload.result || {};
            state.executionId = result.executionId || state.executionId;
            executionId.textContent = state.executionId || "执行完成";
            if (!assistantText.dataset.raw && result.answer) renderContent(assistantText, result.answer, payload.format);
        } else if (eventName === "interaction") {
            const interaction = payload.interaction || {};
            const prompt = interaction.prompt || "请继续提供信息。";
            const interactionText = appendMessage("assistant", "");
            renderContent(interactionText, prompt, payload.format);
            const article = interactionText.closest(".message");
            article.classList.add("interaction-card");
            const label = document.createElement("span");
            label.className = "interaction-label";
            label.textContent = interaction.kind === "APPROVAL" ? "需要审批" : "需要你补充信息";
            article.querySelector(".message-meta").appendChild(label);
        } else if (eventName === "task") {
            appendTaskEvent(payload);
        } else if (eventName === "error") {
            assistantText.textContent = payload.notice || "这次执行没有完成，请查看当前任务状态。";
            assistantText.parentElement.classList.add("error-bubble");
            showToast("执行未完成，请检查任务状态后继续");
        }
    }

    async function consumeStream(response, assistantText, handle) {
        if (!response.ok) throw new Error(`HTTP ${response.status}`);
        const reader = response.body.getReader();
        const decoder = new TextDecoder();
        let buffer = "";
        while (true) {
            const { value, done } = await reader.read();
            buffer += decoder.decode(value || new Uint8Array(), { stream: !done });
            const blocks = buffer.split(/\r?\n\r?\n/);
            buffer = blocks.pop() || "";
            blocks.forEach(block => {
                let eventName = "message";
                let data = "";
                block.split(/\r?\n/).forEach(line => {
                    if (line.startsWith("event:")) eventName = line.slice(6).trim();
                    if (line.startsWith("data:")) data += line.slice(5).trim();
                });
                if (data) {
                    try { handle(eventName, JSON.parse(data), assistantText); } catch (_) { /* ignore malformed heartbeat data */ }
                }
            });
            if (done) break;
        }
    }

    async function refreshTask(signal) {
        const response = await fetch("/api/booking/task", {
            headers: { Accept: "application/json" }, credentials: "same-origin", signal
        });
        if (!response.ok) throw new Error(`HTTP ${response.status}`);
        const task = await response.json();
        updateTask(task);
        return task.eventCursor;
    }

    async function refreshTaskAndEvents() {
        const signal = AbortSignal.timeout(10000);
        // Catch up to a fixed snapshot cursor, not an ever-moving tail.
        const target = await refreshTask(signal);
        while (state.eventCursor < target) {
            const before = state.eventCursor;
            const response = await fetch("/api/booking/events", {
                headers: { Accept: "text/event-stream", "Last-Event-ID": String(before) },
                credentials: "same-origin", signal
            });
            await consumeStream(response, null, (name, payload) => {
                if (name === "task") appendTaskEvent(payload);
            });
            if (state.eventCursor === before) throw new Error("Task event replay made no progress");
        }
        if (state.eventCursor > target) await refreshTask(signal);
        serviceStatus.textContent = "已连接";
    }

    function synchronize() {
        if (state.syncing || state.busy || document.hidden) return;
        state.syncing = refreshTaskAndEvents().catch(() => {
            serviceStatus.textContent = state.initialized ? "同步中断" : "离线";
            if (!state.initialized) showToast("无法载入任务，请检查服务是否已启动");
        }).finally(() => {
            state.initialized = true;
            state.syncing = null;
        });
    }

    async function submit(message, fromComposer = false) {
        // Bind the message to the snapshot the user saw, even if polling refreshes it meanwhile.
        const interactionId = state.pendingInteractionId;
        if (!message || state.busy || !interactionId) return;
        if (fromComposer) setDraft("");
        appendMessage("user", message);
        const assistantText = appendMessage("assistant", "");
        setBusy(true);
        state.controller = new AbortController();
        try {
            if (state.syncing) await state.syncing;
            const response = await fetch("/api/booking/stream", {
                method: "POST",
                headers: { "Content-Type": "application/json", Accept: "text/event-stream" },
                body: JSON.stringify({ interactionId, message }),
                credentials: "same-origin",
                signal: state.controller.signal
            });
            await consumeStream(response, assistantText, (name, payload, text) => {
                if (name === "error" && payload?.code === "INTERACTION_STALE" && !input.value) setDraft(message);
                handleEvent(name, payload, text);
            });
        } catch (error) {
            if (error.name !== "AbortError") {
                assistantText.textContent = "与助手的连接中断，请查看当前任务状态。";
                showToast("连接中断，正在同步任务状态");
            }
        } finally {
            try { await refreshTaskAndEvents(); } catch (_) { serviceStatus.textContent = "同步中断"; }
            state.controller = null;
            setBusy(false);
        }
    }

    form.addEventListener("submit", event => {
        event.preventDefault();
        return submit(input.value.trim(), true);
    });

    function setDraft(message) {
        input.value = message;
        updateDraft();
    }

    function updateDraft() {
        count.textContent = `${input.value.length} / 2000`;
        input.style.height = "auto";
        input.style.height = `${Math.min(input.scrollHeight, 132)}px`;
    }

    input.addEventListener("input", updateDraft);

    input.addEventListener("keydown", event => {
        if (event.key === "Enter" && !event.shiftKey) {
            event.preventDefault();
            form.requestSubmit();
        }
    });

    document.querySelectorAll("[data-prompt]").forEach(button => button.addEventListener("click", () => submit(button.dataset.prompt)));
    document.querySelector("[data-action=clear]").addEventListener("click", () => window.location.reload());
    function setSidebarOpen(open, returnFocus = false) {
        sidebar.classList.toggle("open", open);
        shell.classList.toggle("nav-open", open);
        menuButton.setAttribute("aria-expanded", String(open));
        menuButton.setAttribute("aria-label", open ? "关闭导航" : "打开导航");
        if (open) sidebar.querySelector(".nav-item")?.focus();
        else if (returnFocus) menuButton.focus();
    }

    menuButton.addEventListener("click", () => setSidebarOpen(!sidebar.classList.contains("open")));
    document.querySelector("[data-action=close-sidebar]").addEventListener("click", () => setSidebarOpen(false, true));
    document.querySelectorAll(".nav-item").forEach(link => link.addEventListener("click", () => setSidebarOpen(false)));
    document.addEventListener("keydown", event => {
        if (event.key === "Escape" && sidebar.classList.contains("open")) setSidebarOpen(false, true);
    });
    window.addEventListener("resize", () => {
        if (window.innerWidth > 980) setSidebarOpen(false);
    });

    try {
        const savedCursor = Number(window.sessionStorage.getItem(cursorKey) || 0);
        state.eventCursor = Number.isSafeInteger(savedCursor) && savedCursor >= 0 ? savedCursor : 0;
    } catch (_) {
        state.eventCursor = 0;
    }
    send.disabled = true;
    synchronize();
    window.setInterval(synchronize, 12000);
    document.addEventListener("visibilitychange", () => {
        if (!document.hidden) synchronize();
    });
})();
