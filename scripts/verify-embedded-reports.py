"""Exercise embedded Elide reports, or just the portable machine streams with --baseline."""

import argparse
import json
import os
import re
import shutil
import subprocess
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path
from urllib.parse import unquote, urlsplit

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--baseline", action="store_true", help="omit the runtime report flags")
baseline = parser.parse_args().baseline
root = Path(__file__).resolve().parents[1]
if not os.environ.get("ELIDE_INTEGRATION_EXECUTABLE"):
    parser.error("Set ELIDE_INTEGRATION_EXECUTABLE to the Elide binary under test.")
binary = Path(os.environ["ELIDE_INTEGRATION_EXECUTABLE"]).resolve(strict=True)
gradle = root / ("gradlew.bat" if os.name == "nt" else "gradlew")
formats = {"elideTest": "html,markdown,junit,lcov", "elideAnalyze": "html,markdown,sarif", "elideBuild": "all"}


def fixture(project):
    for name in ("elide.pkl", "tasks.js"):
        shutil.copy(root / "example-interop/tools" / name, project)
    (project / "settings.gradle").write_text(
        "pluginManagement { includeBuild(System.getenv('ELIDE_PLUGIN_CHECKOUT'))\n"
        "    repositories { mavenCentral() } }\n"
        "rootProject.name = 'report-smoke'\n"
    )
    (project / "build.gradle").write_text("""
plugins { id 'dev.elide' }
def producers = ['elideTest', 'elideAnalyze', 'elideBuild'].collect { tasks.named(it) }
elide {
    runtime { executable = layout.projectDirectory.file(System.getenv('ELIDE_INTEGRATION_EXECUTABLE')) }
    test {
        paths.add('add.test.mjs')
        coverage.set(true)
    }
    checks { checks.set(['fmt', 'lint']) }
    build { targets.add('greet') }
    reportIndex { producers.each { from(it) } }
}
""")
    (project / "src").mkdir()
    (project / "src/add.mjs").write_text("export function add(a, b) {\n  return a + b;\n}\n")
    (project / "add.test.mjs").write_text(r"""
import { test } from "node:test";
import { appendFileSync } from "node:fs";
import assert from "node:assert";
import { add } from "./src/add.mjs";
test("adds once", () => {
  appendFileSync("runs.txt", "run\n");
  assert.equal(add(20, 22), 42);
});
""")


def run(project, count, suppress=False):
    args = [str(gradle), "--offline", "--configuration-cache", "--configuration-cache-problems=fail",
            "--warning-mode=fail", "--max-workers=2"]
    for task, selection in formats.items():
        args.append(task)
        if not baseline:
            args.append("--reports=none" if suppress else "--reports=" + selection)
    if not baseline and not suppress:
        args.append("elideReportIndex")
    env = dict(os.environ, ELIDE_INTEGRATION_EXECUTABLE=str(binary), ELIDE_PLUGIN_CHECKOUT=str(root))
    result = subprocess.run(args, cwd=project, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    print(result.stdout)
    if result.returncode:
        if baseline:
            raise SystemExit("Elide baseline failed. See the Gradle output above.")
        raise SystemExit("Embedded report smoke test failed. The runtime must support --reports and "
                         "--reports-dir. Use --baseline to check the portable streams on RC1 or RC2.")
    if count == 2:
        assert "Configuration cache entry reused" in result.stdout
    assert (project / "runs.txt").read_text() == "run\n" * count, "Expected exactly one test execution per build"
    assert (project / "build/message.txt").read_text() == "Hello from Elide!\n"
    reports = project / "build/reports/elide"
    suite = reports / "elideTest"
    tap = (suite / "results.tap").read_text().splitlines()
    assert "ok 1 - adds once" in tap and "1..1" in tap
    assert len(ET.parse(suite / "TEST-elideTest.xml").findall(".//testcase")) == 1
    coverage = json.loads((suite / "coverage/coverage.json").read_text())
    assert coverage["version"] == 1 and coverage["complete"]
    assert any(row["engine"] == "js" and row["path"] == "src/add.mjs" and
               any(line["covered"] for line in row["lines"]) for row in coverage["files"])
    assert "DA:" in (suite / "coverage/lcov.info").read_text()
    checks = json.loads((reports / "elideAnalyze/findings.json").read_text())
    assert checks["version"] == 1 and not checks["findings"]
    assert checks["tools"] and all(tool["status"] == "ok" for tool in checks["tools"])
    events = [json.loads(line) for line in (reports / "elideBuild/events.jsonl").read_text().splitlines()]
    assert any(e["type"] == "task-finished" and e["task"] == "greet" and e["outcome"] == "success" for e in events)
    assert events[-1]["type"] == "build-finished" and events[-1]["outcome"] == "success"
    if baseline or suppress:
        assert not any(f.is_file() for f in (reports / "embedded").rglob("*")), "Unexpected embedded reports"


def verify_formats(directory, files, selection):
    manifest = directory / "reports.json"
    if manifest.exists():
        entries = json.loads(manifest.read_text(encoding="utf-8"))["reports"]
        reports = [(r["format"], directory / r["path"]) for r in entries]
    else:
        aliases = {"md": "markdown", "xml": "junit", "info": "lcov"}
        reports = [(aliases.get(ext, ext), file) for file in files if (ext := file.suffix.lower()[1:])]
    expected = {"html"} if selection == "all" else set(selection.split(","))
    produced = {kind for kind, file in reports if file.stat().st_size}
    assert expected <= produced, (directory.name, expected, produced)
    for kind, file in reports:
        if directory.name == "elideTest" and kind == "junit":
            cases = ET.parse(file).findall(".//{*}testcase")
            assert len(cases) == 1 and "adds once" in cases[0].get("name", ""), file
        elif directory.name == "elideTest" and kind == "lcov":
            data = file.read_text(encoding="utf-8")
            assert "add.mjs" in data and re.search(r"^DA:\d+,[1-9]", data, re.MULTILINE), file
        elif directory.name == "elideAnalyze" and kind == "sarif":
            sarif = json.loads(file.read_text(encoding="utf-8"))
            assert sarif["version"] == "2.1.0" and not any(r.get("results") for r in sarif["runs"]), file


def verify_bundle(reports, copy):
    shutil.copytree(reports / "index", copy)
    linked = set()
    for href in re.findall(r'href="([^"]+)"', (copy / "index.html").read_text(encoding="utf-8")):
        url = urlsplit(href)
        path = Path(unquote(url.path))
        assert not (url.scheme or url.netloc or path.is_absolute()) and ".." not in path.parts, href
        assert (copy / path).is_file(), href
        linked.add(path)
    for task, selection in formats.items():
        directory = reports / "embedded" / task
        files = [f for f in directory.rglob("*") if f.is_file()]
        assert files, task
        for file in files:
            relative = file.relative_to(directory.parent)
            assert relative in linked and (copy / relative).read_bytes() == file.read_bytes(), relative
        verify_formats(directory, files, selection)


with tempfile.TemporaryDirectory() as directory:
    project = Path(directory).resolve()
    fixture(project)
    run(project, 1)
    run(project, 2)
    if not baseline:
        verify_bundle(project / "build/reports/elide", project / "offline copy")
        run(project, 3, suppress=True)
    print("Portable report baseline passed" if baseline else "Embedded report smoke test passed")
