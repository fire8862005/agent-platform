"""使用生产规划器输入评测语义；不调用 MDS，不兑换业务凭据。"""
import argparse
import datetime as dt
import hashlib
import json
from pathlib import Path
import urllib.request

SAMPLE = Path(__file__).resolve().parents[1]
TARGET = (SAMPLE / "target").resolve()
SCHEMA = json.loads((SAMPLE / "src/main/resources/mds-proposal-schema.json").read_text(encoding="utf-8"))
FIELDS = set(SCHEMA["required"])
MODEL_OPTIONS = {"temperature": 0, "num_ctx": 8192, "num_predict": 384, "num_thread": 4}


def no_duplicates(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"duplicate JSON key: {key}")
        result[key] = value
    return result


def decode(text):
    return json.loads(text, object_pairs_hook=no_duplicates)


def validate_protocol(value, schema=SCHEMA):
    types = schema["type"]
    if isinstance(types, str):
        types = [types]
    actual = {dict: "object", str: "string", int: "integer", type(None): "null"}.get(type(value))
    if actual not in types:
        raise ValueError("invalid proposal JSON type")
    if "enum" in schema and value not in schema["enum"]:
        raise ValueError("invalid proposal enum")
    if actual == "integer" and not schema["minimum"] <= value <= schema["maximum"]:
        raise ValueError("proposal integer out of range")
    if actual == "object":
        if not set(schema.get("required", [])).issubset(value):
            raise ValueError("missing proposal field")
        for key, item in value.items():
            rule = schema.get("properties", {}).get(key, schema.get("additionalProperties"))
            if not isinstance(rule, dict):
                raise ValueError("unknown proposal field: " + key)
            validate_protocol(item, rule)


def load_cases(filename):
    cases = [decode(line) for line in filename.read_text(encoding="utf-8").splitlines() if line.strip()]
    ids = [case["id"] for case in cases]
    if len(ids) != len(set(ids)):
        raise ValueError("duplicate case id")
    for case in cases:
        if not case["question"] or set(case["expected"]) != FIELDS - {"reason"}:
            raise ValueError(f"invalid case: {case['id']}")
    return cases


def differences(proposal, expected):
    try:
        validate_protocol(proposal)
    except ValueError as error:
        return [str(error)]
    errors = [key for key, value in expected.items() if proposal[key] != value]
    if proposal["intent"] == "CLARIFY" and not (isinstance(proposal["reason"], str) and proposal["reason"].strip()):
        errors.append("reason")
    return errors


def ask_model(base_url, model, fixture, case):
    history = "\n".join("用户：" + turn["question"] + "\n助手：" + turn["answer"] for turn in case["history"])
    messages = [{"role": message["role"], "content": message["content"].replace("__EVAL_QUESTION__", case["question"]).replace("__EVAL_HISTORY__", history)}
                for message in fixture["messages"]]
    payload = {"model": model, "stream": False, "format": "json", "think": False,
               "options": MODEL_OPTIONS,
               "messages": messages}
    request = urllib.request.Request(base_url.rstrip("/") + "/api/chat", data=json.dumps(payload).encode("utf-8"),
                                     headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=120) as response:
        body = decode(response.read().decode("utf-8"))
    return body["message"]["content"], body.get("model", model)


def output_path(value):
    resolved = Path(value).resolve()
    if not resolved.is_relative_to(TARGET):
        raise ValueError("output must remain within samples/mds-assistant/target")
    return resolved


def evaluate(cases, args, fixture):
    saved = {}
    if args.predictions:
        for line in args.predictions.read_text(encoding="utf-8").splitlines():
            row = decode(line)
            if row["id"] in saved:
                raise ValueError("duplicate prediction id")
            saved[row["id"]] = row["proposal"]
    results = []
    for case in cases:
        raw = None
        try:
            if args.predictions:
                proposal = saved[case["id"]]
            else:
                raw, _ = ask_model(args.base_url, args.model, fixture, case)
                proposal = decode(raw)
            errors = differences(proposal, case["expected"])
            results.append({"id": case["id"], "passed": not errors, "errors": errors, "proposal": proposal, "raw": raw})
        except Exception as error:
            results.append({"id": case["id"], "passed": False, "error": str(error), "raw": raw})
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cases", type=Path, default=Path(__file__).with_name("proposals.jsonl"))
    parser.add_argument("--fixture", type=Path, default=TARGET / "mds-proposal-eval/planner-fixture.json")
    modes = parser.add_mutually_exclusive_group(required=True)
    modes.add_argument("--validate-only", action="store_true")
    modes.add_argument("--model")
    modes.add_argument("--predictions", type=Path)
    parser.add_argument("--base-url", default="http://127.0.0.1:11434")
    parser.add_argument("--output", default=str(TARGET / "mds-proposal-eval/report.json"))
    args = parser.parse_args()
    cases = load_cases(args.cases)
    if args.validate_only:
        print(json.dumps({"cases": len(cases), "status": "dataset_validated", "model_evaluated": False}))
        return 0
    destination = output_path(args.output)
    fixture = decode(args.fixture.read_text(encoding="utf-8"))
    started_at = dt.datetime.now(dt.timezone.utc).isoformat()
    results = evaluate(cases, args, fixture)
    report = {"mode": "offline" if args.predictions else "model", "model": args.model,
              "started_at": started_at,
              "fixture_sha256": hashlib.sha256(args.fixture.read_bytes()).hexdigest(),
              "dataset_sha256": hashlib.sha256(args.cases.read_bytes()).hexdigest(),
              "options": MODEL_OPTIONS,
              "cases": len(results), "passed": sum(row["passed"] for row in results), "results": results}
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({key: report[key] for key in ("mode", "model", "cases", "passed")}))
    return 0 if report["passed"] == report["cases"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
