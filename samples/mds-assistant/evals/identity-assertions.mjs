function historyMatches(row, expected) {
  return expected === "success"
    ? row.historyAfter === row.historyBefore + 1
    : row.historyAfter === row.historyBefore &&
        row.historyBeforeSha256 === row.historyAfterSha256;
}

export function queryPassed(row, expected, expectedBusiness) {
  const outcome =
    expected === "success"
      ? row.projection !== null && row.errorCode === null
      : row.errorCode === expected && row.projection === null;
  return (
    outcome &&
    row.businessCalls === expectedBusiness &&
    historyMatches(row, expected) &&
    (expectedBusiness > 0 || row.credentialCalls === 0)
  );
}

export function clearIsolated(status, ownerAfter, before, after) {
  return (
    status === 204 &&
    ownerAfter.length === 0 &&
    JSON.stringify(before) === JSON.stringify(after)
  );
}
