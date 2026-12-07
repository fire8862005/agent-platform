import test from "node:test";
import assert from "node:assert/strict";
import { clearIsolated, queryPassed } from "./identity-assertions.mjs";

const denied = {
  projection: null,
  errorCode: "BUSINESS_PERMISSION_DENIED",
  businessCalls: 2,
  credentialCalls: 1,
  historyBefore: 0,
  historyBeforeSha256: "empty",
  historyAfterSha256: "empty",
  historyAfter: 0,
};
test("当前 ACL 拒绝是预期结果；不得伪造成功、遗漏失败或写入历史", () => {
  assert.equal(queryPassed(denied, "BUSINESS_PERMISSION_DENIED", 2), true);
  assert.equal(queryPassed(denied, "success", 2), false);
  assert.equal(
    queryPassed({ ...denied, projection: {} }, "BUSINESS_PERMISSION_DENIED", 2),
    false,
  );
  assert.equal(
    queryPassed(
      { ...denied, historyAfter: 1 },
      "BUSINESS_PERMISSION_DENIED",
      2,
    ),
    false,
  );
  assert.equal(
    queryPassed(
      { ...denied, credentialCalls: 1, businessCalls: 0 },
      "BUSINESS_PERMISSION_DENIED",
      0,
    ),
    false,
  );
});
test("清空本人会话允许其他主体拥有任意数量的既有会话", () => {
  const snapshot = {
    b: [
      { id: "b-main", turns: [] },
      { id: "b-empty", turns: [] },
    ],
    c: [{ id: "c-main", turns: ["sentinel"] }],
  };
  assert.equal(
    clearIsolated(204, [], snapshot, structuredClone(snapshot)),
    true,
  );
});
test("相同总数下替换其他主体会话或改写历史仍必须失败", () => {
  const before = {
    b: [{ id: "b-main", turns: [] }],
    c: [{ id: "c-main", turns: ["sentinel"] }],
  };
  assert.equal(
    clearIsolated(204, [], before, {
      ...before,
      b: [{ id: "foreign", turns: [] }],
    }),
    false,
  );
  assert.equal(
    clearIsolated(204, [], before, {
      ...before,
      c: [{ id: "c-main", turns: [] }],
    }),
    false,
  );
  assert.equal(clearIsolated(204, [{ id: "a-main" }], before, before), false);
});

test("成功查询保存一轮；拒绝不得改写既有历史", () => {
  assert.equal(
    queryPassed(
      { ...denied, errorCode: null, projection: {}, historyAfter: 1 },
      "success",
      2,
    ),
    true,
  );
  assert.equal(
    queryPassed(
      { ...denied, errorCode: null, projection: {}, historyAfter: 0 },
      "success",
      2,
    ),
    false,
  );
  assert.equal(
    queryPassed(
      { ...denied, historyAfterSha256: "rewritten" },
      "BUSINESS_PERMISSION_DENIED",
      2,
    ),
    false,
  );
  assert.equal(
    queryPassed(
      { ...denied, businessCalls: 0, credentialCalls: 0 },
      "BUSINESS_PERMISSION_DENIED",
      0,
    ),
    true,
  );
});

test("单次有权查询可取凭据，成功结果必须无错误且存在投影", () => {
  const success = {
    ...denied,
    errorCode: null,
    projection: {},
    historyAfter: 1,
    businessCalls: 1,
  };
  assert.equal(queryPassed(success, "success", 1), true);
  assert.equal(
    queryPassed({ ...success, projection: null }, "success", 1),
    false,
  );
  assert.equal(
    queryPassed(
      { ...success, errorCode: "BUSINESS_PERMISSION_DENIED" },
      "success",
      1,
    ),
    false,
  );
});
