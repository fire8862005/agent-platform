"""在临时 Git 仓库验证格式门禁，不改动当前工作区或暂存区。"""
from pathlib import Path
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
MAVEN = shutil.which("mvn")
if MAVEN is None:
    raise SystemExit("Maven 未在 PATH 中找到")


def run(args, cwd, expected=0):
    result = subprocess.run(args, cwd=cwd, capture_output=True, text=True,
                            encoding="utf-8", errors="replace")
    if result.returncode != expected:
        raise AssertionError(f"{args}: exit={result.returncode}\n{result.stdout}\n{result.stderr}")
    return result.stdout


with tempfile.TemporaryDirectory(prefix="agent-format-guards-") as directory:
    repo = Path(directory) / "repo"
    shutil.copytree(ROOT, repo,
                    ignore=shutil.ignore_patterns(".git", "target", "__pycache__", ".codegraph", ".metrics",
                                                  "agent-platform-boot3", ".local", "docs"))
    run(["git", "init"], repo)
    run(["git", "config", "core.autocrlf", "false"], repo)
    run(["git", "config", "core.hooksPath", ".githooks"], repo)
    probes = [
        "agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/FormatProbe.java",
        "agent-platform-core/src/test/java/quick/start/boot/agentplatform/core/FormatProbeTest.java",
    ]
    for relative in probes:
        name = Path(relative).stem
        (repo / relative).parent.mkdir(parents=True, exist_ok=True)
        (repo / relative).write_text(
            f"package quick.start.boot.agentplatform.core;\npublic class {name} {{ public void run() {{ }} }}\n",
            encoding="utf-8", newline="\n")

    standalone = "scripts/StandaloneProbe.java"
    standalone_source = "class StandaloneProbe { public static void main(String[] args) {} }\n"
    (repo / standalone).write_text(standalone_source, encoding="utf-8", newline="\n")

    # 同一个 verify 命令必须因格式而失败，且不能偷偷修正源码。
    before = (repo / probes[0]).read_bytes()
    result = subprocess.run([MAVEN, "-q", "-pl", "agent-platform-core", "-DskipTests", "verify"],
                            cwd=repo, capture_output=True)
    output = (result.stdout + result.stderr).decode("utf-8", errors="replace")
    assert result.returncode != 0 and "format-check" in output, output
    assert (repo / probes[0]).read_bytes() == before
    print("PASS: mvn verify 拦截格式错误且不改写源码", flush=True)

    run(["git", "add", "pom.xml", "agent-platform-core/pom.xml", ".githooks", ".springjavaformatconfig", ".gitattributes", *probes, standalone], repo)
    for relative in probes:
        with (repo / relative).open("a", encoding="utf-8", newline="\n") as file:
            file.write("// unstaged-change-must-stay-local\n")

    # 真实调用 Git hook，同时覆盖 main/test 与部分暂存。
    run(["git", "hook", "run", "pre-commit"], repo)
    for relative in probes:
        staged = run(["git", "show", f":{relative}"], repo)
        working = (repo / relative).read_text(encoding="utf-8")
        assert "public void run() {\n" in staged, staged
        assert "unstaged-change-must-stay-local" not in staged
        assert "unstaged-change-must-stay-local" in working
    assert run(["git", "show", f":{standalone}"], repo) == standalone_source
    assert (repo / standalone).read_text(encoding="utf-8") == standalone_source
    print("PASS: 提交钩子格式化 main/test 暂存版本，未暂存修改没有混入提交；独立 Java 脚本原样保留", flush=True)

    # 已验证未暂存内容保留；构建检查使用准备提交的夹具版本。
    run(["git", "checkout-index", "--force", "--", *probes], repo)
    run([MAVEN, "-q", "-pl", "agent-platform-core", "-DskipTests", "verify"], repo)
    print("PASS: 修正格式后的暂存版本通过 mvn verify", flush=True)
