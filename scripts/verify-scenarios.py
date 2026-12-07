"""从场景清单一次运行离线验收；漏跑、旧报告、跳过和失败均不能算通过。"""
import argparse
from contextlib import contextmanager
from datetime import datetime
import json
from pathlib import Path
import shutil
import subprocess
import time
import uuid
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
MANIFEST = Path(__file__).with_name("scenarios.json")


def checked_file(root, relative):
    if not isinstance(relative, str):
        raise ValueError("测试路径必须是非空字符串")
    file = (root / relative).resolve()
    if not file.is_relative_to(root.resolve()) or not file.is_file():
        raise ValueError(f"路径不在仓库内或文件不存在: {relative}")
    return file


def java_identity(source):
    module, java = source.split("/src/test/java/")
    if not module or not java.endswith("Test.java"):
        raise ValueError(f"不是可选择的 Java 测试套件: {source}")
    return module, java[:-5].replace("/", ".")


def validate_sources(root, row, kind):
    sources = row.get(kind, [])
    if not isinstance(sources, list) or not all(isinstance(item, str) for item in sources):
        raise ValueError(f"{kind} 必须是路径字符串列表")
    if len(set(sources)) != len(sources):
        raise ValueError(f"{kind} 必须是不重复的路径列表")
    for source in sources:
        checked_file(root, source)
        if kind == "java":
            module, _ = java_identity(source)
            checked_file(root, module + "/pom.xml")
    return sources


def validate_scenario(root, row):
    if not isinstance(row, dict):
        raise ValueError("场景必须是对象")
    if not isinstance(row.get("id"), str) or not row["id"]:
        raise ValueError("场景必须有非空字符串 ID")
    if not isinstance(row.get("name"), str) or not row["name"]:
        raise ValueError("场景必须有名称")
    java = validate_sources(root, row, "java")
    node = validate_sources(root, row, "node")
    if not java:
        raise ValueError(f"场景必须有 Java 验收套件: {row['id']}")
    return {**row, "java": java, "node": node}


def load_scenarios(root, manifest):
    data = json.loads(manifest.read_text(encoding="utf-8"))
    if not isinstance(data, list) or not data:
        raise ValueError("场景清单必须是非空列表")
    scenarios = [validate_scenario(root, row) for row in data]
    if len({row["id"] for row in scenarios}) != len(scenarios):
        raise ValueError("场景 ID 不能重复")
    return scenarios


def select_scenarios(scenarios, ids):
    unknown = set(ids) - {row["id"] for row in scenarios}
    if unknown:
        raise ValueError(f"未知场景: {', '.join(sorted(unknown))}")
    return [row for row in scenarios if not ids or row["id"] in ids]


def sources_for(scenarios, kind):
    return list(dict.fromkeys(source for row in scenarios for source in row[kind]))


def maven_command(scenarios, maven, *, offline):
    identities = [java_identity(source) for source in sources_for(scenarios, "java")]
    modules = list(dict.fromkeys(module for module, _ in identities))
    names = [name for _, name in identities]
    return [maven, *(["-o"] if offline else []), "-B", "-ntp", "-pl", ",".join(modules), "-am",
            "-Dtest=" + ",".join(names), "-Dsurefire.failIfNoSpecifiedTests=false",
            "-DskipTests=false", "-Dmaven.test.skip=false", "-Dmaven.test.failure.ignore=false",
            "-Djava.io.tmpdir=target/junit-tmp", "test"]


def validate_junit_counts(root):
    for suite in root.iter():
        if suite.tag not in {"testsuite", "testsuites"}:
            continue
        declared = suite.get("tests")
        if declared is not None and int(declared) != len(list(suite.iter("testcase"))):
            raise ValueError("报告用例数量与明细不一致")
        if any(int(suite.get(key, "0")) != 0 for key in ("failures", "errors", "skipped")):
            raise ValueError("报告包含失败、错误或跳过")


def verify_report(report, started_ns):
    count = 0
    try:
        if report.stat().st_mtime_ns < started_ns:
            raise ValueError("报告来自之前的运行")
        root = ET.parse(report).getroot()
        count = len(list(root.iter("testcase")))
        if root.tag not in {"testsuite", "testsuites"} or count == 0:
            raise ValueError("没有实际执行的 JUnit 用例")
        validate_junit_counts(root)
        if any(node.tag in {"failure", "error", "skipped"} for node in root.iter()):
            raise ValueError("用例包含失败、错误或跳过")
        return {"ok": True, "tests": count, "report": str(report)}
    except (OSError, ET.ParseError, ValueError) as error:
        return {"ok": False, "tests": count, "report": str(report), "reason": str(error)}


def execute_command(command, root, log):
    with log.open("w", encoding="utf-8", newline="\n") as output:
        try:
            return subprocess.run(command, cwd=root, stdout=output,
                                  stderr=subprocess.STDOUT, check=False).returncode
        except OSError as error:
            output.write(str(error))
            return 127


def java_checks(root, scenarios, started_ns, output):
    checks = {}
    for source in sources_for(scenarios, "java"):
        module, name = java_identity(source)
        report = root / module / "target/surefire-reports" / f"TEST-{name}.xml"
        check = verify_report(report, started_ns)
        if report.is_file():
            snapshot = output / "java" / module / report.name
            snapshot.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(report, snapshot)
            check["source_report"] = str(report)
            check["report"] = str(snapshot)
        checks[source] = check
    return checks


def node_checks(root, scenarios, output, node):
    checks, commands = {}, []
    for source in sources_for(scenarios, "node"):
        command = [node, "--test", "--test-reporter=junit", source]
        report = output / "node" / (source + ".xml")
        report.parent.mkdir(parents=True, exist_ok=True)
        started_ns = time.time_ns()
        exit_code = execute_command(command, root, report)
        check = verify_report(report, started_ns)
        checks[source] = {**check, "ok": check["ok"] and exit_code == 0, "exit_code": exit_code}
        commands.append(command)
    return checks, commands


def scenario_result(row, checks, maven_exit):
    sources = row["java"] + row["node"]
    ok = all(checks[source]["ok"] for source in sources)
    ok = ok and (not row["java"] or maven_exit == 0)
    return {"id": row["id"], "name": row["name"], "status": "passed" if ok else "failed",
            "tests": sum(checks[source]["tests"] for source in sources), "sources": sources}


def run_selection(root, scenarios, output, maven, node, *, offline):
    output.mkdir(parents=True, exist_ok=False)
    command = maven_command(scenarios, maven, offline=offline)
    started_ns = time.time_ns()
    maven_exit = execute_command(command, root, output / "maven.log")
    checks = java_checks(root, scenarios, started_ns, output)
    frontends, commands = node_checks(root, scenarios, output, node)
    checks.update(frontends)
    rows = [scenario_result(row, checks, maven_exit) for row in scenarios]
    result = {"status": "passed" if all(row["status"] == "passed" for row in rows) else "failed",
              "maven_exit_code": maven_exit, "started_ns": started_ns,
              "unique_tests": sum(check["tests"] for check in checks.values()),
              "commands": [command, *commands], "scenarios": rows, "checks": checks}
    (output / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n",
                                       encoding="utf-8", newline="\n")
    return result


@contextmanager
def validation_lock(lock):
    lock.parent.mkdir(parents=True, exist_ok=True)
    try:
        lock.mkdir()
    except FileExistsError as error:
        raise RuntimeError(f"已有场景验收运行；确认进程退出后才可移除锁目录: {lock}") from error
    try:
        yield
    finally:
        lock.rmdir()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scenarios", nargs="*", help="按场景 ID 选择；默认全部")
    parser.add_argument("--list", action="store_true", help="只列出场景和套件数")
    parser.add_argument("--online", action="store_true", help="允许 Maven 下载依赖；默认使用本地缓存")
    args = parser.parse_args()
    try:
        selected = select_scenarios(load_scenarios(ROOT, MANIFEST), args.scenarios)
        if args.list:
            for row in selected:
                print(f"{row['id']} {row['name']} Java={len(row['java'])} Node={len(row['node'])}")
            return 0
        workspace = ROOT / "target/scenario-validation"
        run_id = datetime.now().strftime("%Y%m%d-%H%M%S-") + uuid.uuid4().hex[:8]
        output = workspace / run_id
        with validation_lock(workspace / ".lock"):
            result = run_selection(ROOT, selected, output, shutil.which("mvn") or "mvn",
                                   shutil.which("node") or "node", offline=not args.online)
        for row in result["scenarios"]:
            print(f"{row['id']} {row['status']} tests={row['tests']} {row['name']}")
        print(f"unique_tests={result['unique_tests']} result={output / 'result.json'}")
        return 0 if result["status"] == "passed" else 1
    except (OSError, ValueError, RuntimeError) as error:
        parser.exit(2, f"场景验收错误: {error}\n")


if __name__ == "__main__":
    raise SystemExit(main())
