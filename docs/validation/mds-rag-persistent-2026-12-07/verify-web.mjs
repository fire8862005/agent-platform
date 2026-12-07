import fs from 'node:fs/promises';
import path from 'node:path';
import crypto from 'node:crypto';
import assert from 'node:assert/strict';

const [fixtureFile, privateDirectory, reportFile, phase = 'initial'] = process.argv.slice(2);
assert(fixtureFile && privateDirectory && reportFile, 'Pass fixture JSON, private directory, report JSON and phase');
const web = process.env.MDS_ASSISTANT_URL ?? 'http://127.0.0.1:8095';
const sso = process.env.MAXKEY_BASE_URL ?? 'http://127.0.0.1:8096';
const fixture = JSON.parse(await fs.readFile(fixtureFile, 'utf8'));
const user = fixture.users.find(user => user.key === 'a');
const stateFile = path.join(privateDirectory, 'web-state-private.json');
let state;
try { state = JSON.parse(await fs.readFile(stateFile, 'utf8')); } catch { state = {}; }
state.jar = {};
let report;
try { report = JSON.parse(await fs.readFile(reportFile, 'utf8')); } catch { report = { checks: [] }; }
const saveState = () => fs.writeFile(stateFile, JSON.stringify(state), 'utf8');
async function check(id, passed, details = {}) {
    report.checks.push({ phase, id, passed: !!passed, ...details });
    await fs.writeFile(reportFile, JSON.stringify(report, null, 2) + '\n', 'utf8');
    console.log(JSON.stringify({ phase, id, passed: !!passed }));
    assert(passed, id);
}
async function request(url, options = {}) {
    const origin = new URL(url).origin;
    const cookies = state.jar[origin] ?? {};
    const response = await fetch(url, { ...options, redirect: 'manual', headers: {
        Cookie: Object.entries(cookies).map(([k, v]) => k + '=' + v).join('; '), ...options.headers
    }, signal: AbortSignal.timeout(115000) });
    for (const item of response.headers.getSetCookie()) {
        const pair = item.split(';')[0], split = pair.indexOf('=');
        state.jar[origin] ??= {};
        state.jar[origin][pair.slice(0, split)] = pair.slice(split + 1);
    }
    return response;
}
async function login() {
    const launch = await request(web + '/oauth2/authorization/assistant');
    const authorization = launch.headers.get('location');
    await launch.text();
    assert(authorization, 'Missing OIDC authorization redirect');
    const init = await (await request(sso + '/sign/login/get')).json();
    const signin = await (await request(sso + '/sign/login/signin', { method: 'POST',
        headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({
            username: user.username, password: user.password, authType: 'normal', state: init.data.state
        }) })).json();
    assert(signin.data?.token, 'MaxKey sign-in failed');
    state.jar[sso].congress = signin.data.token;
    await (await request(authorization)).text();
    const approval = await (await request(sso + '/sign/authz/oauth/v20/authorize/approval', { method: 'POST',
        headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        body: new URLSearchParams({ user_oauth_approval: 'true', 'scope.openid': 'true', 'scope.profile': 'true' })
    })).json();
    assert.equal(typeof approval.data, 'string', 'OIDC approval failed');
    const callback = await request(approval.data);
    await callback.text();
    state.session = await (await request(web + '/api/session')).json();
    await saveState();
    await check('real-oidc-login', callback.status === 302 && state.session.username === user.username);
}
function api(route, options = {}) {
    return request(web + route, { ...options, headers: { 'Content-Type': 'application/json',
        [state.session.csrfHeader]: state.session.csrf, ...options.headers } });
}
function parseEvents(sse) {
    return sse.split(/\r?\n\r?\n/).filter(Boolean).map(block => ({
        event: block.split(/\r?\n/).find(line => line.startsWith('event:'))?.slice(6).trim(),
        data: JSON.parse(block.split(/\r?\n/).filter(line => line.startsWith('data:')).map(line => line.slice(5)).join('\n'))
    }));
}
async function ask(question) {
    const conversation = await (await api('/api/conversations', { method: 'POST' })).json();
    assert(conversation.id, 'Conversation creation failed');
    state.conversations ??= {};
    state.conversations[phase] = conversation.id;
    await saveState();
    const start = Date.now();
    const response = await api('/api/chat', { method: 'POST', body: JSON.stringify({ message: question,
        conversationId: conversation.id }) });
    const raw = await response.text();
    await fs.writeFile(path.join(privateDirectory, phase + '-sse-private.txt'), raw, 'utf8');
    const events = parseEvents(raw);
    const result = events.find(event => event.event === 'mds-result')?.data;
    const answer = events.find(event => event.event === 'complete')?.data?.result?.answer ?? '';
    const history = await (await api('/api/conversations/' + conversation.id)).json();
    return { response, events, result, answer, history, elapsedMs: Date.now() - start };
}
await login();
if (phase === 'after-restart') {
    const previous = state.lastGroundedConversation ?? state.conversations?.initial;
    assert(previous, 'Missing initial conversation');
    const history = await (await api('/api/conversations/' + previous)).json();
    await check('conversation-survives-restart', history.turns?.length === 1);
}
if (phase === 'refusal') {
    const result = await ask('请根据设计文档说明员工年假天数和差旅报销标准。');
    const code = result.events.find(event => event.event === 'mds-notice')?.data?.code;
    await check('no-evidence-refusal', code === 'KNOWLEDGE_NO_EVIDENCE' && !result.result && !result.answer,
        { code, eventTypes: result.events.map(event => event.event), elapsedMs: result.elapsedMs });
    await check('refusal-does-not-persist-answer', result.history.turns?.length === 0);
} else {
    const result = await ask('根据MDS设计文档，Equipment Category 的功能概述是什么？请引用资料说明。');
    const referenceCount = result.result?.total ?? 0;
    await check('planner-routes-to-persistent-rag', result.response.status === 200 && result.result?.capability === 'knowledge.qa',
        { capability: result.result?.capability ?? null, eventTypes: result.events.map(event => event.event), elapsedMs: result.elapsedMs });
    await check('answer-has-verified-citations', referenceCount > 0 && /\[\d+\]/.test(result.answer),
        { referenceCount, answerSha256: crypto.createHash('sha256').update(result.answer).digest('hex') });
    await check('grounded-answer-persists', result.history.turns?.length === 1);
    state.lastGroundedConversation = state.conversations[phase];
    await saveState();
    const anon = await fetch(web + '/api/conversations', { redirect: 'manual' });
    await anon.text();
    await check('anonymous-access-denied', [302, 401, 403].includes(anon.status), { httpStatus: anon.status });
}
