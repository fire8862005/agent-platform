const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const dir = fs.realpathSync(__dirname);
const target = fs.realpathSync(path.resolve(dir, '..', '..', '..', '..'));
if (!dir.toLowerCase().startsWith(path.join(target, 'samples', 'mds-assistant', 'target').toLowerCase() + path.sep)) throw new Error('Proxy requires an isolated mds-assistant target workspace');
const forbidden = ['D:/code/ai/lianghua/runtime_data/warehouse', 'D:/code/ai/lianghua/runtime_data/warehouse_reconstructed'].map(p => path.resolve(p).toLowerCase());
if (forbidden.some(p => dir.toLowerCase() === p || dir.toLowerCase().startsWith(p + path.sep))) throw new Error('Read-only warehouse cannot be a run workspace');
const evidencePath = path.join(dir, 'proxy-evidence.json');
const ticketsPath = path.join(dir, 'web-sessions-private.json');
const usernameMapPath = path.join(dir, 'username-map-private.json');
let state = { requests: [], mode: null };
const sha = value => crypto.createHash('sha256').update(value || '').digest('hex');
function readJson(file, fallback) { try { return JSON.parse(fs.readFileSync(file, 'utf8').replace(/^\uFEFF/, '')); } catch { return fallback; } }
function saveJson(file, value) { const temp = file + '.tmp'; fs.writeFileSync(temp, JSON.stringify(value, null, 2)); fs.renameSync(temp, file); }
function keyForToken(authorization) {
  const token = (authorization || '').replace(/^Bearer\s+/i, '');
  const oldSessions = readJson(path.join(dir, 'sessions-private.json'), {});
  for (const [key, value] of Object.entries(oldSessions)) if (value?.token === token) return key;
  const sessions = readJson(ticketsPath, {});
  for (const [key, values] of Object.entries(sessions)) if (Array.isArray(values) && values.some(value => value?.token === token)) return key;
  return 'unmapped';
}
function captureTicket(body, responseBody) {
  let claim, ticket;
  try { claim = JSON.parse(body.toString('utf8')).claim; ticket = JSON.parse(responseBody.toString('utf8')); } catch { return; }
  const parts = typeof claim === 'string' ? claim.split('\n') : [];
  if (parts.length < 3 || parts[0] !== 'mds-session-v2' || parts[2] !== 'issue' || !ticket?.access_token) return;
  const key = readJson(usernameMapPath, {})[parts[1]];
  if (!key) return;
  const sessions = readJson(ticketsPath, {});
  sessions[key] ||= [];
  sessions[key].push({ token: ticket.access_token, expiration: ticket.expiration, issuedAt: new Date().toISOString(), tokenSha256: sha('Bearer ' + ticket.access_token) });
  saveJson(ticketsPath, sessions);
}
http.createServer(async (req, res) => {
  try {
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const input = Buffer.concat(chunks);
    if (req.url === '/_control' && req.method === 'POST') {
      const body = JSON.parse(input);
      if (body.reset) state.requests = [];
      state.mode = body.mode || null;
      saveJson(evidencePath, state);
      res.writeHead(200, { 'Content-Type': 'application/json' }); res.end(JSON.stringify({ ok: true })); return;
    }
    if (req.url === '/_counts') { res.writeHead(200, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(state)); return; }
    const allowed = ['/api/EQ01/SvcGetObjectInfo', '/utility/flow/searchFlowDetail', '/utility/flow/step/searchStepList', '/internal/maxkey/session'];
    if (!allowed.includes(req.url)) { res.writeHead(404); res.end(); return; }
    const isBusiness = req.url !== '/internal/maxkey/session';
    if (isBusiness) {
      state.requests.push({ path: req.url, user: keyForToken(req.headers.authorization), permission: req.headers.mperm_op_id || null, authorizationSha256: sha(req.headers.authorization || ''), at: new Date().toISOString() });
      saveJson(evidencePath, state);
    }
    if (state.mode && (!state.mode.path || req.url === state.mode.path)) {
      const mode = state.mode;
      if (mode.delayMs) await new Promise(resolve => setTimeout(resolve, mode.delayMs));
      if (mode.status) { res.writeHead(mode.status, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(mode.body)); return; }
    }
    const headers = Object.fromEntries(Object.entries(req.headers).filter(([key]) => ['content-type', 'authorization', 'mperm_op_id', 'x-mds-assertion', 'accept-language'].includes(key)));
    const upstream = await fetch('http://127.0.0.1:8082' + req.url, { method: req.method, headers, body: input.length ? input : undefined, signal: AbortSignal.timeout(30000), redirect: 'manual' });
    const responseBody = Buffer.from(await upstream.arrayBuffer());
    if (req.url === '/internal/maxkey/session' && upstream.ok) captureTicket(input, responseBody);
    res.writeHead(upstream.status, { 'Content-Type': upstream.headers.get('content-type') || 'application/json' }); res.end(responseBody);
  } catch (error) {
    console.error(error.name, error.cause?.code || error.code || 'no-code');
    if (!res.headersSent) res.writeHead(502);
    res.end();
  }
}).listen(18083, '127.0.0.1', () => console.log('Stage0 consistency proxy listening on loopback:18083'));
