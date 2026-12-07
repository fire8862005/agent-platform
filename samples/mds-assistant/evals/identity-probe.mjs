import fs from "node:fs/promises";
import path from "node:path";
import crypto from "node:crypto";
import { queryPassed, clearIsolated } from "./identity-assertions.mjs";
const target = path.resolve("samples/mds-assistant/target");
if (!process.env.MDS_IDENTITY_RUN) throw Error("MDS_IDENTITY_RUN is required");
const dir = await fs.realpath(process.env.MDS_IDENTITY_RUN);
if (
  !dir
    .toLowerCase()
    .startsWith((await fs.realpath(target)).toLowerCase() + path.sep)
)
  throw Error("Run must be inside mds-assistant target");
const fixtureDir = path.join(target, "stage0-fixtures-20261204");
const read = async (p) =>
  JSON.parse((await fs.readFile(p, "utf8")).replace(/^\uFEFF/, ""));
const fixture = await read(path.join(fixtureDir, "fixture-private.json"));
const file = path.join(dir, "identity-results.json");
let report;
try {
  report = await read(file);
} catch {
  report = {
    scope:
      "Real MaxKey/OIDC, live Ollama six-field planner, MDS 8082 and Oracle; isolated development Web instance and database; current ACL expectations; separate from model semantic evaluation",
    checks: [],
    queries: [],
  };
}
const save = () => fs.writeFile(file, JSON.stringify(report, null, 2) + "\n");
const check = async (ok, id, detail = {}) => {
  report.checks.push({ id, passed: !!ok, ...detail });
  await save();
  console.log(JSON.stringify({ id, passed: !!ok }));
};
let state;
try {
  state = await read(path.join(dir, "identity-private.json"));
} catch {
  state = { users: {}, conversations: {} };
}
const saveState = () =>
  fs.writeFile(path.join(dir, "identity-private.json"), JSON.stringify(state));
const web = "http://127.0.0.1:8095",
  sso = "http://127.0.0.1:8096";
function client(key) {
  const entry = (state.users[key] ??= { jar: {} });
  return async (url, options = {}) => {
    const origin = new URL(url).origin;
    const jar = entry.jar;
    const response = await fetch(url, {
      ...options,
      redirect: "manual",
      headers: {
        ...(jar[origin]
          ? {
              Cookie: Object.entries(jar[origin])
                .map(([k, v]) => k + "=" + v)
                .join("; "),
            }
          : {}),
        ...options.headers,
      },
      signal: AbortSignal.timeout(115000),
    });
    for (const item of response.headers.getSetCookie()) {
      const pair = item.split(";")[0],
        i = pair.indexOf("=");
      jar[origin] ??= {};
      jar[origin][pair.slice(0, i)] = pair.slice(i + 1);
    }
    return response;
  };
}
async function login(u) {
  state.users[u.key] = { jar: {} };
  const request = client(u.key);
  const launch = await request(web + "/oauth2/authorization/assistant");
  const auth = launch.headers.get("location");
  await launch.text();
  if (!auth) throw Error("No authorization redirect");
  const init = await (await request(sso + "/sign/login/get")).json();
  const logged = await (
    await request(sso + "/sign/login/signin", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        username: u.username,
        password: u.password,
        authType: "normal",
        state: init.data.state,
      }),
    })
  ).json();
  if (!logged.data?.token) throw Error("SSO login failed for " + u.key);
  state.users[u.key].jar[sso].congress = logged.data.token;
  const authorized = await request(auth);
  await authorized.text();
  const approval = await (
    await request(sso + "/sign/authz/oauth/v20/authorize/approval", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({
        user_oauth_approval: "true",
        "scope.openid": "true",
        "scope.profile": "true",
      }).toString(),
    })
  ).json();
  if (typeof approval.data !== "string")
    throw Error("OIDC approval failed for " + u.key);
  const callback = await request(approval.data);
  await callback.text();
  const session = await (await request(web + "/api/session")).json();
  state.users[u.key].session = session;
  await saveState();
  await check(
    session.username === u.username && callback.status === 302,
    "oidc-" + process.argv[2] + "-" + u.key,
    { callback: callback.status },
  );
  return request;
}
function headers(key) {
  const s = state.users[key].session;
  return { "Content-Type": "application/json", [s.csrfHeader]: s.csrf };
}
async function api(key, url, options = {}) {
  return client(key)(web + url, {
    ...options,
    headers: { ...headers(key), ...options.headers },
  });
}
async function history(key, id) {
  const r = await api(key, "/api/conversations/" + id);
  return { http: r.status, body: await r.json() };
}
async function list(key) {
  const r = await api(key, "/api/conversations");
  return r.json();
}
async function create(key, name) {
  const r = await api(key, "/api/conversations", { method: "POST" });
  const v = await r.json();
  if (!v.id) throw Error("Create failed " + key);
  state.conversations[name] = v.id;
  await saveState();
  return v.id;
}
const counts = async () =>
  (await (await fetch("http://127.0.0.1:18084/_counts")).json()).requests;
const reset = () =>
  fetch("http://127.0.0.1:18084/_control", {
    method: "POST",
    body: JSON.stringify({ reset: true }),
  });
function parseEvents(sse) {
  return sse
    .split(/\r?\n\r?\n/)
    .filter(Boolean)
    .map((block) => ({
      event: block
        .split(/\r?\n/)
        .find((l) => l.startsWith("event:"))
        ?.slice(6)
        .trim(),
      data: JSON.parse(
        block
          .split(/\r?\n/)
          .filter((l) => l.startsWith("data:"))
          .map((l) => l.slice(5))
          .join("\n"),
      ),
    }));
}
function eventResult(events) {
  const data = events.find((e) => e.event === "mds-result")?.data;
  const error =
    events.find((e) => e.event === "error" || e.event === "mds-notice")?.data
      ?.code ?? null;
  return { data, error };
}
async function query(key, name, message, id, expected, expectedBusiness) {
  await reset();
  const before = await history(key, id);
  const started = Date.now();
  const r = await api(key, "/api/chat", {
    method: "POST",
    body: JSON.stringify({ message, conversationId: id }),
  });
  const sse = await r.text();
  const events = parseEvents(sse);
  const { data, error } = eventResult(events);
  const calls = await counts();
  const after = await history(key, id);
  const beforeTurns = before.body.turns?.length ?? 0,
    afterTurns = after.body.turns?.length ?? 0;
  const business = calls.filter((c) => c.path !== "/internal/maxkey/session");
  const credential = calls.filter((c) => c.path === "/internal/maxkey/session");
  const row = {
    id: name,
    user: key,
    http: r.status,
    durationMs: Date.now() - started,
    eventTypes: events.map((e) => e.event),
    errorCode: error,
    projection: data
      ? {
          capability: data.capability,
          total: data.total,
          rowCount: data.rows?.length,
          rowsSha256: crypto
            .createHash("sha256")
            .update(JSON.stringify(data.rows))
            .digest("hex"),
        }
      : null,
    calls,
    credentialCalls: credential.length,
    businessCalls: business.length,
    historyBefore: beforeTurns,
    historyBeforeSha256: crypto
      .createHash("sha256")
      .update(JSON.stringify(before.body.turns))
      .digest("hex"),
    historyAfterSha256: crypto
      .createHash("sha256")
      .update(JSON.stringify(after.body.turns))
      .digest("hex"),
    historyAfter: afterTurns,
  };
  report.queries.push(row);
  await check(queryPassed(row, expected, expectedBusiness), name, {
    expected,
    expectedBusiness,
  });
  await save();
  return row;
}
async function otherOwners() {
  const result = {};
  for (const key of ["b", "c"]) {
    const items = await list(key);
    result[key] = [];
    for (const item of items.sort((a, b) => a.id.localeCompare(b.id))) {
      const h = await history(key, item.id);
      if (h.http !== 200) throw Error("Snapshot history unavailable");
      result[key].push({
        id: item.id,
        historySha256: crypto
          .createHash("sha256")
          .update(JSON.stringify(h.body.turns))
          .digest("hex"),
      });
    }
  }
  return result;
}
const phase = process.argv[2];
if (
  ![
    "setup",
    "preflight",
    "namespace",
    "phase1",
    "phase2",
    "phase3",
    "relogin",
  ].includes(phase)
)
  throw Error("Unknown probe phase");
if (phase === "relogin") {
  for (const u of fixture.users) await login(u);
}
if (phase === "setup") {
  for (const u of fixture.users) await login(u);
  for (const [u, n] of [
    ["a", "a-main"],
    ["a", "a-spare"],
    ["b", "b-main"],
    ["c", "c-main"],
  ])
    await create(u, n);
  const a = await list("a"),
    b = await list("b"),
    c = await list("c");
  await check(
    a.length === 2 &&
      b.length === 1 &&
      c.length === 1 &&
      new Set([...a, ...b, ...c].map((v) => v.id)).size === 4,
    "isolated-lists",
  );
  const foreign = await history("b", state.conversations["a-main"]);
  await check(
    foreign.http === 404 || foreign.body.turns?.length === 0,
    "foreign-history-hidden",
    { http: foreign.http },
  );
  const del = await api(
    "b",
    "/api/conversations/" + state.conversations["a-main"],
    { method: "DELETE" },
  );
  await del.text();
  await check((await list("a")).length === 2, "foreign-delete-no-effect", {
    http: del.status,
  });
}
if (phase === "preflight") {
  await reset();
  const id = state.conversations["a-main"];
  const foreign = await api("b", "/api/chat", {
    method: "POST",
    body: JSON.stringify({
      message: "查询设备 " + fixture.equipment + " 的主数据",
      conversationId: id,
    }),
  });
  const text = await foreign.text();
  await check(
    !text.includes("mds-result") && (await counts()).length === 0,
    "foreign-chat-no-business-calls",
    { http: foreign.status },
  );
  const csrf = await client("a")(web + "/api/chat", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      message: "查询设备 " + fixture.equipment + " 的主数据",
      conversationId: id,
    }),
  });
  await csrf.text();
  await check(
    csrf.status === 403 && (await counts()).length === 0,
    "csrf-before-planner",
    { http: csrf.status },
  );
  const anon = await fetch(web + "/api/conversations", { redirect: "manual" });
  await anon.text();
  await check(
    [302, 401, 403].includes(anon.status),
    "anonymous-session-denied",
    { http: anon.status },
  );
}
if (phase === "namespace") {
  const foreign = state.conversations["a-main"];
  const r = await api("b", "/api/conversations/" + foreign, {
    method: "DELETE",
  });
  await r.text();
  await check(
    (await list("a")).length === 2 && (await list("b")).length === 1,
    "owner-scoped-id-cleanup-isolated",
  );
}
if (phase === "phase1") {
  const a = state.conversations["a-main"];
  await query(
    "a",
    "a-equipment",
    "查询设备 " + fixture.equipment + " 的主数据",
    a,
    "success",
    1,
  );
  await query("a", "a-followup", "那它的主数据呢", a, "success", 1);
  await query(
    "a",
    "a-flow",
    "查询流程 " + fixture.flow + " 每个步骤的名称和能力",
    a,
    "success",
    2,
  );
  await query(
    "b",
    "b-web-ungranted",
    "查询设备 " + fixture.equipment + " 的主数据",
    state.conversations["b-main"],
    "BUSINESS_PERMISSION_DENIED",
    0,
  );
  await query(
    "c",
    "c-equipment-acl",
    "查询设备 " + fixture.equipment + " 的主数据",
    state.conversations["c-main"],
    "BUSINESS_PERMISSION_DENIED",
    1,
  );
  await query(
    "c",
    "c-flow-acl",
    "查询流程 " + fixture.flow + " 每个步骤的名称和能力",
    state.conversations["c-main"],
    "BUSINESS_PERMISSION_DENIED",
    1,
  );
  report.beforeRestart = {
    aTurns: (await history("a", a)).body.turns?.length,
    aIds: (await list("a")).map((v) => v.id),
    cIds: (await list("c")).map((v) => v.id),
  };
  await save();
}
if (phase === "phase3") {
  for (const u of fixture.users) await login(u);
  for (const key of ["a", "b", "c"])
    await check((await list(key)).length === 0, "post-restart-cleared-" + key);
  for (const key of ["a", "b", "c"]) {
    const r = await api(key, "/logout", { method: "POST" });
    await r.text();
    await check(r.status === 302, "final-logout-" + key, { http: r.status });
  }
}
if (phase === "phase2") {
  for (const u of fixture.users) await login(u);
  await check(
    (await history("a", state.conversations["a-main"])).body.turns?.length ===
      report.beforeRestart.aTurns && report.beforeRestart.aTurns === 3,
    "restart-history-restored",
    { turns: report.beforeRestart.aTurns },
  );
  await check(
    JSON.stringify((await list("a")).map((v) => v.id).sort()) ===
      JSON.stringify(report.beforeRestart.aIds.sort()),
    "restart-list-restored",
  );
  await query(
    "b",
    "b-granted-equipment-acl",
    "查询设备 " + fixture.equipment + " 的主数据",
    state.conversations["b-main"],
    "BUSINESS_PERMISSION_DENIED",
    1,
  );
  await query(
    "b",
    "b-granted-flow-acl",
    "查询流程 " + fixture.flow + " 每个步骤的名称和能力",
    state.conversations["b-main"],
    "BUSINESS_PERMISSION_DENIED",
    2,
  );
  await create("b", "b-spare");
  const beforeOthers = await otherOwners();
  const clear = await api("a", "/api/conversations", { method: "DELETE" });
  await clear.text();
  const ownerAfter = await list("a");
  const afterOthers = await otherOwners();
  report.clearAllIsolation = {
    before: beforeOthers,
    after: afterOthers,
    ownerAfterCount: ownerAfter.length,
  };
  await check(
    clearIsolated(clear.status, ownerAfter, beforeOthers, afterOthers),
    "clear-all-a-isolated",
    { http: clear.status },
  );
  const h = await history("a", state.conversations["a-main"]);
  await check(
    h.http === 404 || h.body.turns?.length === 0,
    "cleared-history-inaccessible",
  );
  for (const k of ["b", "c"]) {
    const r = await api(k, "/api/conversations", { method: "DELETE" });
    await r.text();
    await check(
      r.status === 204 && (await list(k)).length === 0,
      "clear-all-" + k,
      { http: r.status },
    );
  }
  for (const k of ["a", "b", "c"]) {
    const r = await api(k, "/logout", { method: "POST" });
    await r.text();
    await check(r.status === 302, "logout-" + k, { http: r.status });
  }
}
await saveState();
report.passed = report.checks.filter((c) => c.passed).length;
report.failed = report.checks.filter((c) => !c.passed).length;
await save();
console.log(
  JSON.stringify({
    phase,
    checks: report.checks.length,
    failed: report.checks.filter((c) => !c.passed).map((c) => c.id),
  }),
);

if (report.failed > 0) process.exitCode = 1;
