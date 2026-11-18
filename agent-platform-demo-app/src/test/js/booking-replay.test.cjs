const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const test = require('node:test');
const { runInNewContext } = require('node:vm');

const source = readFileSync(new URL('../../main/resources/static/assistant/app.js',
    require('node:url').pathToFileURL(__filename)), 'utf8');

function element() {
    return {
        children: [], style: {}, classList: { add() {} }, addEventListener() {},
        querySelector() { return null; }, append(...children) { this.children.push(...children); },
        prepend(child) { this.children.unshift(child); },
        get lastElementChild() { return { remove: () => this.children.pop() }; }
    };
}

async function replay(pages, highWater = 102) {
    const selectors = new Map();
    const cursors = [];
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
        document, TextDecoder, Uint8Array, AbortSignal: { timeout: () => signal },
        window: { addEventListener() {}, setInterval() {}, setTimeout() {}, sessionStorage: {
            getItem: () => stored, setItem: (_, cursor) => { stored = cursor; }
        } },
        fetch: async (url, options) => {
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
        }
    });
    // The test runs real response streams; no timer-based polling is needed to drain them.
    await new Promise(resolve => setImmediate(resolve));
    return {
        cursors, stored, prompt: selectors.get('#task-description').textContent,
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

test('stops on a page with no progress instead of looping or advancing past the gap', async () => {
    const result = await replay([[2], [2]]);
    assert.deepEqual(result.cursors, ['1', '2']);
    assert.equal(result.stored, '2');
    assert.deepEqual(result.summaries, ['event 2']);
    assert.notEqual(result.status, '\u5df2\u8fde\u63a5');
});
