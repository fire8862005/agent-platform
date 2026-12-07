"""生产与评测共享的协议反例，不涉及自然语言理解。"""
import contextlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import evaluate


class ProposalProtocolTest(unittest.TestCase):
    def test_rejects_shared_raw_json_counterexamples(self):
        cases = json.loads((evaluate.SAMPLE / "src/test/resources/mds-proposal-invalid.json").read_text(encoding="utf-8"))
        for raw in cases:
            with self.subTest(raw=raw), self.assertRaises(ValueError):
                evaluate.validate_protocol(evaluate.decode(raw))

    def test_model_request_uses_the_development_thread_budget(self):
        case = {"question": "input", "history": []}
        fixture = {"messages": [{"role": "user", "content": "__EVAL_QUESTION__"}]}
        with patch("evaluate.urllib.request.urlopen") as request:
            request.return_value.__enter__.return_value.read.return_value = b'{"model":"test","message":{"content":"{}"}}'
            evaluate.ask_model("http://127.0.0.1:11434", "test", fixture, case)
        payload = json.loads(request.call_args.args[0].data)
        self.assertEqual(payload["options"]["num_thread"], 4)
        self.assertEqual(payload["options"]["num_ctx"], 8192)
        self.assertEqual(request.call_args.kwargs["timeout"], 120)

    def test_report_records_the_request_options(self):
        case = evaluate.load_cases(evaluate.SAMPLE / "evals/route-recipe-proposals.jsonl")[0]
        proposal = dict(case["expected"], reason=None)
        evaluate.TARGET.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=evaluate.TARGET) as directory:
            fixture = Path(directory) / "fixture.json"
            fixture.write_text(json.dumps({"messages": []}), encoding="utf-8")
            report = Path(directory) / "report.json"
            arguments = ["evaluate.py", "--model", "test", "--fixture", str(fixture), "--output", str(report)]
            with (
                patch("sys.argv", arguments),
                patch("evaluate.load_cases", return_value=[case]),
                patch("evaluate.ask_model", return_value=(json.dumps(proposal), "test")),
                contextlib.redirect_stdout(io.StringIO()),
            ):
                self.assertEqual(evaluate.main(), 0)
            saved = json.loads(report.read_text(encoding="utf-8"))
        self.assertEqual(saved["options"], evaluate.MODEL_OPTIONS)
        self.assertEqual(saved["options"]["num_thread"], 4)
        self.assertEqual(saved["cases"], 1)
        self.assertEqual(saved["passed"], 1)

    def test_valid_structures_and_semantic_scoring(self):
        cases = evaluate.load_cases(evaluate.SAMPLE / "evals/proposals.jsonl")
        for case in cases:
            proposal = dict(case["expected"], reason="请提供对象" if case["expected"]["intent"] == "CLARIFY" else None)
            with self.subTest(id=case["id"]):
                self.assertEqual(evaluate.differences(proposal, case["expected"]), [])
                proposal["scope"] = "GLOBAL" if proposal["scope"] != "GLOBAL" else "TARGETED"
                self.assertIn("scope", evaluate.differences(proposal, case["expected"]))


if __name__ == "__main__":
    unittest.main()
