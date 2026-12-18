"""Exercise isolated Python environments and requirement hashes, using only local wheels."""

import os
import re
import subprocess
import tempfile
from pathlib import Path
from zipfile import ZipFile

root = Path(__file__).resolve().parents[1]
binary = Path(os.environ["ELIDE_INTEGRATION_EXECUTABLE"]).resolve(strict=True)
gradle = root / ("gradlew.bat" if os.name == "nt" else "gradlew")


def module(directory, version, value):
    directory.mkdir()
    (directory / "build.gradle").write_text("""
plugins { id 'dev.elide' }
elide {
    runtime { executable = layout.projectDirectory.file(System.getenv('ELIDE_INTEGRATION_EXECUTABLE')) }
    def lock = uvCompile('local') {}
    uvSync {
        entryFile.set(lock.flatMap { it.outputFile })
        arguments.add("--require-hashes")
    }
    uvSync('pinned') { arguments.add("--require-hashes") }
    uvCheck { dependsOn("elideUvSync") }
    python {
        dependsOn("elideUvCheck")
        entryFile.set(file("src/example.py"))
    }
}
elideUvFreeze.dependsOn(elideUvSync)
""")
    name = f"sample-{version}-py3-none-any.whl"
    with ZipFile(directory / name, "w") as wheel:
        wheel.writestr("sample/__init__.py", f"VALUE = {value}\n")
        info = f"sample-{version}.dist-info/"
        wheel.writestr(info + "METADATA", f"Metadata-Version: 2.1\nName: sample\nVersion: {version}\n")
        wheel.writestr(info + "WHEEL", "Wheel-Version: 1.0\nRoot-Is-Purelib: true\nTag: py3-none-any\n")
        wheel.writestr(info + "RECORD", "".join(f"{s},,\n" for s in wheel.namelist() + [info + "RECORD"]))
    (directory / "requirements.in").write_text("./" + name + "\n")
    (directory / "requirements.txt").write_text("./" + name + " --hash=sha256:" + "0" * 64 + "\n")
    (directory / "pyproject.toml").write_text("[tool.ruff.format]\nquote-style = \"single\"\n")
    (directory / "src").mkdir()
    (directory / "src/example.py").write_text('import sample\nprint( "sample", sample.VALUE )\n')


def run(project, *tasks, fail=False):
    args = [str(gradle), "--offline", "--configuration-cache", "--configuration-cache-problems=fail",
            "--warning-mode=fail", "--max-workers=2", "--parallel", *tasks]
    env = dict(os.environ, ELIDE_INTEGRATION_EXECUTABLE=str(binary), ELIDE_PLUGIN_CHECKOUT=str(root),
               UV_OFFLINE="1", UV_CACHE_DIR=str(project / "wheel-cache"))
    result = subprocess.run(args, cwd=project, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    print(result.stdout)
    if fail:
        assert result.returncode != 0, f"Unexpected success for {tasks}"
    else:
        result.check_returncode()
    return result.stdout


with tempfile.TemporaryDirectory() as directory:
    project = Path(directory)
    (project / "settings.gradle").write_text(
        "pluginManagement { includeBuild(System.getenv('ELIDE_PLUGIN_CHECKOUT')) }\n"
        "rootProject.name = 'python-smoke'\ninclude 'first', 'second'\n"
    )
    module(project / "first", "1.0", 42)
    module(project / "second", "2.0", 64)
    failed = run(project, ":first:elideUvSyncPinned", fail=True)
    assert "hash" in failed.lower() and ":first:elideUvSyncPinned FAILED" in failed, failed
    for attempt in range(2):
        output = run(project, "elidePython", "elideUvFreeze", "elidePythonFormat")
        for value in (42, 64):
            assert f"sample {value}" in output.splitlines()
        if attempt:
            assert "Configuration cache entry reused" in output
    for name, version in [("first", "1.0"), ("second", "2.0")]:
        work = project / name
        lock = (work / "build/elide/python/local/requirements.txt").read_text()
        assert re.search(r"--hash=sha256:[0-9a-f]{64}", lock)
        assert version in (work / "build/reports/elide/python/freeze.txt").read_text()
        assert "print('sample', sample.VALUE)" in (work / "build/elide/formatted/python/src/example.py").read_text()
        assert 'print( "sample", sample.VALUE )' in (work / "src/example.py").read_text()
        (work / "requirements.txt").write_text(lock)
    run(project, "elideUvSyncPinned")
    preview = run(project, ":first:elideCheckFormat", "--diff", fail=True)
    assert "+print('sample', sample.VALUE)" in preview
    run(project, "elideFormat")
    run(project, "elideCheckFormat")
