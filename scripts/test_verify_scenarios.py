"""通过调用验收入口验证执行与报告边界，不启动真实 Maven。"""
import importlib.util
import json
import io
import sys
from contextlib import redirect_stdout, redirect_stderr
import os
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch


SCRIPT = Path(__file__).with_name("verify-scenarios.py")
spec = importlib.util.spec_from_file_location("verify_scenarios", SCRIPT)
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)


def junit(tests=1, body='<testcase name="works"/>', **attrs):
    fields = {"tests": tests, "failures": 0, "errors": 0, "skipped": 0, **attrs}
    attributes = " ".join(f'{key}="{value}"' for key, value in fields.items())
    return f"<testsuite {attributes}>{body}</testsuite>"


class ScenarioVerificationTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.output = self.root / "target" / "run"
        self.sources = ["alpha/src/test/java/demo/OneTest.java",
                        "beta/src/test/java/demo/TwoTest.java"]
        for source in self.sources:
            file = self.root / source
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text("package demo; class " + file.stem + " {}", encoding="utf-8")
            (self.root / source.split("/")[0] / "pom.xml").write_text("<project/>", encoding="utf-8")
        (self.root / "browser.test.cjs").write_text("", encoding="utf-8")
        self.manifest = self.root / "scenarios.json"
        self.data = [{"id": "01", "name": "first", "java": [self.sources[0]], "node": []},
                     {"id": "02", "name": "second", "java": self.sources, "node": ["browser.test.cjs"]}]
        self.save_manifest()
        self.started = time.time_ns()

    def save_manifest(self):
        self.manifest.write_text(json.dumps(self.data), encoding="utf-8")

    def selection(self):
        return runner.load_scenarios(self.root, self.manifest)

    def report(self, source):
        module, name = source.split("/src/test/java/")
        return self.root / module / "target/surefire-reports" / ("TEST-" + name[:-5].replace("/", ".") + ".xml")

    def write_report(self, source, content=None, stale=False):
        report = self.report(source)
        report.parent.mkdir(parents=True, exist_ok=True)
        report.write_text(junit() if content is None else content, encoding="utf-8")
        stamp = self.started - 10_000_000_000 if stale else time.time_ns()
        os.utime(report, ns=(stamp,) * 2)
        return report

    def fake_process(self, command, *, cwd, stdout, stderr, check):
        self.assertEqual(self.root, cwd)
        if Path(command[0]).stem == "mvn":
            for source in self.sources:
                self.write_report(source)
        else:
            stdout.write(junit())
            stdout.flush()
            os.utime(stdout.name, ns=(time.time_ns(),) * 2)
        return type("Exit", (), {"returncode": 0})()

    def run_selection(self, fake=None):
        with patch.object(runner.subprocess, "run", side_effect=fake or self.fake_process):
            return runner.run_selection(self.root, self.selection(), self.output, "mvn", "node", offline=True)

    def test_combines_scenarios_in_one_maven_reactor_and_counts_shared_suites_once(self):
        with patch.object(runner.subprocess, "run", side_effect=self.fake_process) as process:
            result = runner.run_selection(self.root, self.selection(), self.output, "mvn", "node", offline=True)
        self.assertEqual("passed", result["status"])
        self.assertEqual(3, result["unique_tests"])
        self.assertEqual([1, 3], [s["tests"] for s in result["scenarios"]])
        commands = [call.args[0] for call in process.call_args_list]
        self.assertEqual(1, sum(c[0] == "mvn" for c in commands))
        self.assertIn("-Dtest=demo.OneTest,demo.TwoTest", commands[0])
        self.assertIn("alpha,beta", commands[0])
        for flag in ["-o", "-Dsurefire.failIfNoSpecifiedTests=false", "-DskipTests=false", "-Dmaven.test.skip=false"]:
            self.assertIn(flag, commands[0])
        self.assertEqual(result, json.loads((self.output / "result.json").read_text(encoding="utf-8")))

    def test_rejects_missing_selected_suite_even_when_maven_exits_zero(self):
        def fake(command, **kwargs):
            result = self.fake_process(command, **kwargs)
            if command[0] == "mvn":
                self.report(self.sources[1]).unlink()
            return result
        self.assertEqual("failed", self.run_selection(fake)["status"])

    def test_rejects_previous_run_reports_even_when_maven_exits_zero(self):
        def fake(command, **kwargs):
            result = self.fake_process(command, **kwargs)
            if command[0] == "mvn":
                self.write_report(self.sources[1], stale=True)
            return result
        self.assertEqual("failed", self.run_selection(fake)["status"])

    def test_maven_failure_cannot_be_hidden_by_successful_reports(self):
        def fake(command, **kwargs):
            result = self.fake_process(command, **kwargs)
            result.returncode = 1 if command[0] == "mvn" else 0
            return result
        result = self.run_selection(fake)
        self.assertEqual("failed", result["status"])
        self.assertTrue(all(s["status"] == "failed" for s in result["scenarios"]))

    def test_node_failure_marks_only_the_scenarios_that_use_it(self):
        def fake(command, **kwargs):
            result = self.fake_process(command, **kwargs)
            result.returncode = 1 if command[0] == "node" else 0
            return result
        self.assertEqual(["passed", "failed"], [s["status"] for s in self.run_selection(fake)["scenarios"]])

    def test_missing_executable_is_recorded_as_failure(self):
        def missing(*args, **kwargs):
            raise FileNotFoundError("missing Maven")
        result = self.run_selection(missing)
        self.assertEqual("failed", result["status"])
        self.assertTrue((self.output / "result.json").exists())
        self.assertEqual(0, result["unique_tests"])

    def test_report_accepts_real_success_cases(self):
        report = self.write_report(self.sources[0])
        self.assertEqual(1, runner.verify_report(report, self.started)["tests"])
        self.assertTrue(runner.verify_report(report, self.started)["ok"])

    def test_report_rejects_zero_tests_skips_failures_errors_and_invalid_xml(self):
        rejected = [junit(0, ""), junit(body='<testcase><skipped/></testcase>', skipped=1),
                    junit(body='<testcase><failure/></testcase>', failures=1),
                    junit(body='<testcase><error/></testcase>', errors=1),
                    junit(failures=1), junit(skipped=1), junit(tests=2),
                    junit(body='<testcase><failure/></testcase>'),
                    junit(tests=-1), "<not-junit/>", "broken"]
        for content in rejected:
            with self.subTest(content=content):
                report = self.write_report(self.sources[0], content)
                self.assertFalse(runner.verify_report(report, self.started)["ok"])

    def test_report_accepts_nested_node_junit_suites(self):
        report = self.write_report(self.sources[0], "<testsuites>" + junit() + "</testsuites>")
        self.assertTrue(runner.verify_report(report, self.started)["ok"])

    def test_missing_and_stale_reports_fail(self):
        self.assertFalse(runner.verify_report(self.report(self.sources[0]), self.started)["ok"])
        report = self.write_report(self.sources[0], stale=True)
        self.assertFalse(runner.verify_report(report, self.started)["ok"])

    def test_selection_is_exact_and_keeps_manifest_order(self):
        selected = runner.select_scenarios(self.selection(), ["02", "01", "02"])
        self.assertEqual(["01", "02"], [s["id"] for s in selected])
        with self.assertRaises(ValueError):
            runner.select_scenarios(self.selection(), ["unknown"])

    def test_invalid_manifest_fails_before_starting_processes(self):
        invalid = [[], [self.data[0], self.data[0]],
                   [{**self.data[0], "java": [], "node": []}],
                   [{**self.data[0], "java": ["../outside/src/test/java/BadTest.java"]}],
                   [{**self.data[0], "java": ["alpha/src/test/java/demo/MissingTest.java"]}],
                   [{**self.data[0], "node": ["../outside.cjs"]}]]
        for data in invalid:
            with self.subTest(data=data):
                self.data = data
                self.save_manifest()
                with self.assertRaises(ValueError):
                    self.selection()

    def test_run_directory_cannot_be_reused(self):
        self.run_selection()
        with self.assertRaises(FileExistsError):
            self.run_selection()

    def test_single_writer_lock_fails_closed_and_releases_after_an_error(self):
        lock = self.root / "target/scenario-validation/.lock"
        with self.assertRaises(RuntimeError):
            with runner.validation_lock(lock):
                self.assertTrue(lock.is_dir())
                with self.assertRaises(RuntimeError):
                    with runner.validation_lock(lock):
                        self.fail("concurrent writer acquired lock")
                self.assertTrue(lock.is_dir())
                raise RuntimeError("test crash")
        self.assertFalse(lock.exists())

    def test_reports_are_preserved_when_later_maven_runs_overwrite_targets(self):
        result = self.run_selection()
        report = Path(result["checks"][self.sources[0]]["report"])
        self.assertTrue(report.is_relative_to(self.output))
        self.write_report(self.sources[0], "later run")
        self.assertTrue(runner.verify_report(report, self.started)["ok"])

    def test_bad_source_types_and_node_only_scenarios_are_rejected(self):
        for row in [{**self.data[0], "java": [{}]},
                    {**self.data[0], "java": [], "node": ["browser.test.cjs"]},
                    {**self.data[0], "id": ""}, {**self.data[0], "name": ""}, "invalid"]:
            with self.subTest(row=row):
                self.data = [row]
                self.save_manifest()
                with self.assertRaises(ValueError):
                    self.selection()

    def test_cli_lists_and_selects_without_starting_builds(self):
        with patch.object(runner, "ROOT", self.root), patch.object(runner, "MANIFEST", self.manifest), \
                patch.object(sys, "argv", ["verify-scenarios.py", "02", "--list"]), \
                patch.object(runner.subprocess, "run") as process, redirect_stdout(io.StringIO()) as stdout:
            self.assertEqual(0, runner.main())
        self.assertIn("02 second", stdout.getvalue())
        self.assertNotIn("01 first", stdout.getvalue())
        process.assert_not_called()

    def test_cli_runs_selected_scenarios_and_propagates_success(self):
        with patch.object(runner, "ROOT", self.root), patch.object(runner, "MANIFEST", self.manifest), \
                patch.object(sys, "argv", ["verify-scenarios.py"]), \
                patch.object(runner.shutil, "which", side_effect=lambda name: name), \
                patch.object(runner.subprocess, "run", side_effect=self.fake_process), \
                redirect_stdout(io.StringIO()) as stdout:
            self.assertEqual(0, runner.main())
        self.assertIn("unique_tests=3", stdout.getvalue())
        self.assertFalse((self.root / "target/scenario-validation/.lock").exists())

    def test_cli_returns_nonzero_on_test_failure_and_invalid_selection(self):
        for args, fake, expected in [([], FileNotFoundError("missing"), 1),
                                     (["unknown"], AssertionError("must not start"), 2)]:
            with self.subTest(args=args), patch.object(runner, "ROOT", self.root), \
                    patch.object(runner, "MANIFEST", self.manifest), \
                    patch.object(sys, "argv", ["verify-scenarios.py", *args]), \
                    patch.object(runner.subprocess, "run", side_effect=fake), \
                    redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
                if expected == 2:
                    with self.assertRaises(SystemExit) as caught:
                        runner.main()
                    self.assertEqual(2, caught.exception.code)
                else:
                    self.assertEqual(expected, runner.main())

    def test_duplicate_and_non_test_sources_are_rejected(self):
        self.data[0]["java"] = [self.sources[0], self.sources[0]]
        self.save_manifest()
        with self.assertRaises(ValueError):
            self.selection()
        with self.assertRaises(ValueError):
            runner.java_identity("alpha/src/test/java/demo/NotSuite.java")
        with self.assertRaises(ValueError):
            runner.checked_file(self.root, None)

    def test_multiple_suites_per_module_and_multiple_frontends_keep_distinct_reports(self):
        extra = "alpha/src/test/java/demo/ExtraTest.java"
        (self.root / extra).write_text("class ExtraTest {}", encoding="utf-8")
        self.sources.append(extra)
        self.data[1]["node"] = ["web/tests/browser.test.cjs", "web/tests/other.test.cjs"]
        for source in self.data[1]["node"]:
            file = self.root / source
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text("", encoding="utf-8")
        self.save_manifest()
        result = self.run_selection()
        self.assertEqual("passed", result["status"])
        self.assertEqual(5, result["unique_tests"])
        reports = [check["report"] for check in result["checks"].values()]
        self.assertEqual(len(reports), len(set(reports)))
        self.assertTrue(all(Path(report).is_file() for report in reports))

    def test_real_failed_process_is_logged_and_returned_without_interrupting_collection(self):
        log = self.root / "process.log"
        command = [sys.executable, "-c", "import sys; print('out'); print('err', file=sys.stderr); sys.exit(3)"]
        self.assertEqual(3, runner.execute_command(command, self.root, log))
        self.assertIn("out", log.read_text(encoding="utf-8"))
        self.assertIn("err", log.read_text(encoding="utf-8"))

    def test_reports_created_in_the_same_clock_tick_are_valid(self):
        report = self.write_report(self.sources[0])
        self.assertTrue(runner.verify_report(report, report.stat().st_mtime_ns)["ok"])

    def test_result_remains_readable_in_chinese(self):
        self.data[0]["name"] = "中文场景"
        self.save_manifest()
        self.run_selection()
        self.assertIn("中文场景", (self.output / "result.json").read_text(encoding="utf-8"))

    def test_cli_uses_resolved_executables_and_explicit_online_choice(self):
        for online, resolve in [(False, lambda name: "/resolved/" + name), (True, lambda name: None)]:
            argv = ["verify-scenarios.py", *(["--online"] if online else [])]
            with self.subTest(online=online), patch.object(runner, "ROOT", self.root), \
                    patch.object(runner, "MANIFEST", self.manifest), patch.object(sys, "argv", argv), \
                    patch.object(runner.shutil, "which", side_effect=resolve), \
                    patch.object(runner.subprocess, "run", side_effect=self.fake_process) as process, \
                    redirect_stdout(io.StringIO()):
                self.assertEqual(0, runner.main())
                command = process.call_args_list[0].args[0]
                self.assertEqual(not online, "-o" in command)
                self.assertEqual(resolve("mvn") or "mvn", command[0])
                self.assertEqual(resolve("node") or "node", process.call_args_list[1].args[0][0])

    def test_online_is_an_explicit_choice(self):
        command = runner.maven_command(self.selection(), "mvn", offline=False)
        self.assertNotIn("-o", command)


if __name__ == "__main__":
    unittest.main()
