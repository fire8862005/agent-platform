"""Recompute candidate scores and verify frozen A/B evidence without model requests."""
import hashlib
import importlib.util
import json
from pathlib import Path
import re

RUN = Path(__file__).resolve().parent
ROOT = next(parent for parent in RUN.parents if (parent / "samples/mds-assistant/evals/evaluate.py").is_file())

def load(name):
    return json.loads((RUN / name).read_text(encoding="utf-8"))

def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

spec = importlib.util.spec_from_file_location("verified_evaluator", ROOT / "samples/mds-assistant/evals/evaluate.py")
evaluator = importlib.util.module_from_spec(spec)
spec.loader.exec_module(evaluator)
manifest = load("actions.json")
baseline = load("baseline-model-final-report.json")
first = load("candidate-report.json")
final = load("candidate-final-report.json")
comparison = load("comparison.json")
cases = evaluator.load_cases(RUN / "cases.jsonl")
assert len(cases) == 44
assert sha(RUN / "cases.jsonl") == manifest["datasetSha256"] == baseline["dataset_sha256"] == first["dataset_sha256"] == final["dataset_sha256"]
assert sha(RUN / "baseline-planner-fixture.json") == manifest["baselineFixtureSha256"] == baseline["fixture_sha256"]
assert sha(RUN / "candidate-fixture.json") == manifest["candidateFixtureSha256"] == first["fixture_sha256"] == final["fixture_sha256"]
assert baseline["model"] == first["model"] == final["model"] == manifest["model"]
assert baseline["model_digest"] == final["model_digest"] == manifest["modelDigest"]
assert baseline["options"] == first["options"] == final["options"] == manifest["options"] == evaluator.MODEL_OPTIONS
for report in (baseline, first, final):
    assert report["cases"] == len(report["results"]) == 44
    assert [r["id"] for r in report["results"]] == [c["id"] for c in cases]
for source in final["source_reports"]:
    assert sha(RUN / source["file"]) == source["sha256"]
allowed_retry = {r["id"] for r in first["results"] if r.get("raw") is None and any(s in r.get("error", "") for s in ("timed out", "HTTP Error 500", "HTTP Error 502", "HTTP Error 503", "HTTP Error 504"))}
assert set(final["retried_ids"]) == allowed_retry
valid = passed = 0
for case, original, row in zip(cases, first["results"], final["results"]):
    if row["id"] in allowed_retry:
        assert len(row["attempts"]) == 2 and row["attempts"][0] == original
        assert {k:v for k,v in row.items() if k != "attempts"} == row["attempts"][1]
    else:
        assert row == original
    if "error" not in row:
        decoded = evaluator.decode(row["raw"])
        assert decoded == row["proposal"]
        evaluator.validate_protocol(decoded)
        valid += 1
        errors = evaluator.differences(decoded, case["expected"])
        assert errors == row["errors"]
        assert row["passed"] == (not errors)
    else:
        assert row["passed"] is False
    passed += row["passed"]
assert passed == final["passed"] and valid == final["protocol_valid"]
regressions = [b["id"] for b,a in zip(baseline["results"],final["results"]) if b["passed"] and not a["passed"]]
improvements = [b["id"] for b,a in zip(baseline["results"],final["results"]) if not b["passed"] and a["passed"]]
added = sum(r["passed"] for r in final["results"][32:])
request_errors = sum("error" in r for r in final["results"])
assert final["remaining_request_errors"] == request_errors
assert comparison["regressions"] == regressions and comparison["improvements"] == improvements
assert comparison["candidate"]["added_passed"] == added
assert comparison["candidate"]["passed"] == passed
expected_gate = valid == 44 and request_errors == 0 and not regressions and added >= manifest["gates"]["addedMinimumPassed"]
assert comparison["gate_passed"] == expected_gate
assert set(manifest["gates"]["retainPreviouslyPassingIds"]) == {r["id"] for r in baseline["results"] if r["passed"]}
fixtures = [load("baseline-planner-fixture.json"), load("candidate-fixture.json")]
capability_ids = [re.findall(r"^([a-z][a-z0-9.]+): ", f["messages"][1]["content"], re.M) for f in fixtures]
assert capability_ids[0] == capability_ids[1] and len(capability_ids[0]) == 23
changed = []
for item in load("workspace-before.json"):
    current = ROOT / item["path"]
    if not current.is_file() or sha(current) != item["sha256"]:
        changed.append(item["path"])
allowed = {item["path"] for item in load("before.json")}
assert set(changed) <= allowed, changed
summary = {"verified": True, "model_requests": 0, "cases": len(cases), "baseline_passed": baseline["passed"], "candidate_passed": passed, "protocol_valid": valid, "added_passed": added, "request_errors": request_errors, "retried_ids": sorted(allowed_retry), "improvements": improvements, "regressions": regressions, "gate_passed": expected_gate, "capability_ids_and_order_unchanged": True, "business_capabilities": 22, "discovery_capabilities": 1, "preexisting_files_changed": changed, "limitation": "Single earlier baseline versus one candidate; prompt and catalog wording changed together; no isolated factor attribution or generalization claim"}
(RUN / "evidence-verification.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
print(json.dumps(summary, ensure_ascii=False, indent=2))
