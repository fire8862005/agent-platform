"""复算两份固定快照的接入成本。加 --lines 可逐行复核人工归类。"""

import re
import subprocess
import sys
from collections import Counter


ROOT = "samples/repair-assistant/src/main/java/com/example/repair/"
DOMAIN = dict(A="9-22 25 32 34-37 43-84", B="40")
# 每段按格式化后的物理行号标注。未单列的有效行均为 C（装配）。
SNAPSHOTS = {
    "9d735ab": {
        "Repair": DOMAIN,
        "RepairAssistant": dict(
            A="25-33 41 51 54 56-58 64 78 80-83 87-98 102-103 117-130 132 136 161-162 166",
            B="45 47 53 60 65-66 137 143",
            D="71-75 108-109 133-134 138-140 144-156",
            E="62 106-107 110-114",
        ),
        "RepairKnowledge": dict(
            A="17-20 26 41 47 54 62 66-70 74-76", B="28-30 48-49",
            D="22 38-39 42-44 60-61", E="71-72",
        ),
        "SubmitRepair": dict(A="16-17 30-31", B="35", D="14-15 18-29 36-39"),
    },
    "75ea936": {
        "Repair": DOMAIN,
        "RepairAssistant": dict(
            A="24-32 40 50 53 55-57 60 63 75 77-80 84-95 97 106-119 121 123 129-130 134",
            B="44 46 52 59 61 64-65 124-125", E="96 99-102",
        ),
        "RepairKnowledge": dict(A="17-20 22 36 43 50 53-59 61-63", B="24-27 37-38"),
    },
}


def git(*args):
    return subprocess.check_output(["git", *args]).decode("utf-8").splitlines()


def labels(ranges):
    result = {}
    for label, spans in ranges.items():
        for span in spans.split():
            ends = span.split("-")
            for number in range(int(ends[0]), int(ends[-1]) + 1):
                assert number not in result, (number, span)
                result[number] = label
    return result


def measure(revision, files):
    paths = git("ls-tree", "-r", "--name-only", revision, "samples/repair-assistant/src/main/java")
    assert set(paths) == {ROOT + name + ".java" for name in files}
    total = Counter()
    imports = set()
    for name, spans in files.items():
        lines = git("show", f"{revision}:{ROOT}{name}.java")
        classes = labels(spans)
        counts = Counter()
        for n, text in enumerate(lines, 1):
            line = text.strip()
            if line.startswith("import org.springframework.ai."):
                imports.add(line)
            if line.startswith(("package ", "import ", "//", "/*", "*")) or re.fullmatch(r"[{}();,\s]*", line):
                continue
            category = classes.get(n, "C")
            counts[category] += 1
            if "--lines" in sys.argv:
                print(revision, name, n, category, line)
        print(revision, name, *(counts[k] for k in "ABCDE"), sum(counts.values()))
        total.update(counts)
    cost = sum(total[k] for k in "CDE")
    print(revision, "TOTAL", *(total[k] for k in "ABCDE"), sum(total.values()), "CDE", cost, "imports", len(imports))
    return cost


if __name__ == "__main__":
    print("revision file A B C D E total")
    before, after = (measure(rev, files) for rev, files in SNAPSHOTS.items())
    print(f"C+D+E reduction: {1 - after / before:.1%}")
