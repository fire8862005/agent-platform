const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const test = require('node:test');
const { runInNewContext } = require('node:vm');

const source = readFileSync(new URL('../../main/resources/static/assistant/app.js',
    require('node:url').pathToFileURL(__filename)), 'utf8');

function element() {
    const listeners = new Map();
    return {
        children: [], style: {}, value: '', scrollHeight: 32,
        classList: { add() {}, remove() {} }, addEventListener(name, fn) { listeners.set(name, fn); },
        dispatch(name) { return listeners.get(name)({ preventDefault() {} }); },
        focus() {}, scrollIntoView() {},
        querySelector(selector) { return selector === '.bubble p' ? { parentElement: element() } : null; },
        appendChild(child) { this.children.push(child); }, append(...children) { this.children.push(...children); },
        prepend(child) { this.children.unshift(child); },
        get lastElementChild() { return { remove: () => this.children.pop() }; }
    };
}

function browser(fetch) {
    const selectors = new Map();
    let stored = '1';
    const signal = new AbortController().signal;
    const document = {
        querySelector(selector) {
            if (!selectors.has(selector)) selectors.set(selector, element());
            return selectors.get(selector);
        },
        querySelectorAll: () => [], createElement: element, addEventListener() {}
    };
    runInNewContext(source, {
        document, TextDecoder, Uint8Array, AbortController, AbortSignal: { timeout: () => signal },
        window: { addEventListener() {}, setInterval() {}, setTimeout() {}, sessionStorage: {
            getItem: () => stored, setItem: (_, cursor) => { stored = cursor; }
        } },
        fetch: (url, options) => fetch(url, options, signal)
    });
    return { selectors, savedCursor: () => stored };
}

async function replay(pages, highWater = 102) {
    const cursors = [];
    const { selectors, savedCursor } = browser(async (url, options, signal) => {
        assert.equal(options.signal, signal);
        if (url === '/api/booking/task') {
            return Response.json({ eventCursor: highWater, pendingPrompt: 'Confirm the current plan' });
        }
        assert.equal(url, '/api/booking/events');
        cursors.push(options.headers['Last-Event-ID']);
        const page = pages[cursors.length - 1] || [];
        return new Response(page.map(cursor => `id: ${cursor}\nevent: task\ndata: ${JSON.stringify({
            cursor, summary: `event ${cursor}`
        })}\n\n`).join(''));
    });
    // The test runs real response streams; no timer-based polling is needed to drain them.
    await new Promise(resolve => setImmediate(resolve));
    return {
        cursors, stored: savedCursor(), prompt: selectors.get('#task-description').textContent,
        summaries: selectors.get('#event-list').children.map(row => row.children[0].textContent),
        status: selectors.get('#service-status-text').textContent
    };
}

test('replays multiple pages immediately and renders each cursor only once', async () => {
    const page = Array.from({ length: 100 }, (_, n) => n + 2);
    const result = await replay([page, [101, 102]]);
    assert.deepEqual(result.cursors, ['1', '101']);
    assert.equal(result.stored, '102');
    assert.equal(result.prompt, 'Confirm the current plan');
    assert.deepEqual(result.summaries, [102, 101, 100, 99, 98, 97].map(n => `event ${n}`));
});

test('submits the displayed interaction once and restores the draft after a stale response', async () => {
    const posted = [];
    const { selectors } = browser(async (url, options) => {
        if (url === '/api/booking/task') {
            return Response.json({ eventCursor: 1, runStatus: 'WAITING_FOR_INPUT',
                pendingInteractionId: posted.length ? 'input-next' : 'input-displayed' });
        }
        if (url !== '/api/booking/stream') throw new Error(`Unexpected request: ${url}`);
        posted.push(JSON.parse(options.body));
        return new Response('event:error\ndata:{"code":"INTERACTION_STALE","notice":"stale"}\n\n');
    });
    await new Promise(resolve => setImmediate(resolve));
    const input = selectors.get('#message-input');
    input.value = 'keep this draft';
    await selectors.get('#composer').dispatch('submit');
    assert.deepEqual(posted, [{ interactionId: 'input-displayed', message: 'keep this draft' }]);
    assert.equal(input.value, 'keep this draft');
    assert.equal(selectors.get('.send-button').disabled, false);
});

test('stops on a page with no progress instead of looping or advancing past the gap', async () => {
    const result = await replay([[2], [2]]);
    assert.deepEqual(result.cursors, ['1', '2']);
    assert.equal(result.stored, '2');
    assert.deepEqual(result.summaries, ['event 2']);
    assert.notEqual(result.status, '\u5df2\u8fde\u63a5');
});
