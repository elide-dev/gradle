"""Measure offline Java builds with a warm daemon and verify every class and cache outcome."""

import argparse
import collections
import json
import math
import os
import platform
import re
import shutil
import statistics
import subprocess
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / "benchmarks/build"
CLASSPATH = ROOT / "elide-gradle-plugin/build/benchmark-classpath"
MODES = ("javac", "one-shot", "worker")


def command(args, cwd, env):
    result = subprocess.run(args, cwd=cwd, env=env, stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, text=True, timeout=600)
    if result.returncode:
        raise SystemExit(result.stdout)
    return result.stdout


def fixture(work, mode, modules):
    work.mkdir()
    names = [f"m{i}" for i in range(modules)]
    (work / "settings.gradle").write_text(
        f"rootProject.name='incremental'\ninclude {', '.join(map(repr, names))}\n"
        "buildCache { local { directory = file('cache') } }\n")
    for index, name in enumerate(names):
        src = work / name / "src/main/java"
        src.mkdir(parents=True)
        script = "apply plugin: 'java'\n"
        if mode != "javac":
            script = """buildscript {
    dependencies { classpath fileTree(dir: System.getenv('BENCH_CLASSPATH'), include: '*.jar') }
}
""" + script + """
apply plugin: 'dev.elide'
elide {
    dependencyMode.set(dev.elide.gradle.ElideDependencyMode.GRADLE)
    runtime {
        mode = dev.elide.gradle.ElideRuntimeMode.PATH
        executable = layout.projectDirectory.file(System.getenv('BENCH_ELIDE'))
    }
    persistentCompiler.set(%s)
}
""" % str(mode == "worker").lower()
        if index:
            script += "dependencies { implementation project(':m0') }\n"
            (src / f"Client{index}.java").write_text(
                f"public class Client{index} {{ public static int value() {{ return Api.value() + Api.ABI; }} }}")
        (work / name / "build.gradle").write_text(script)

    # A second compile in m0 lets the worker reuse its process in a single build.
    test = work / "m0/src/test/java"
    test.mkdir(parents=True)
    (test / "Probe.java").write_text("""
public class Probe {
    public static void main(String[] args) throws Exception {
        int expected = Integer.parseInt(args[0]);
        if (Api.value() + Api.ABI != expected) throw new AssertionError("stale API");
        for (int i = 1; i < Integer.parseInt(args[1]); ++i) {
            int actual = (int) Class.forName("Client" + i).getMethod("value").invoke(null);
            if (actual != expected) throw new AssertionError("stale module " + i);
        }
    }
}
""")
    return names


def benchmark(work, mode, modules, args, env, result):
    names = fixture(work, mode, modules)
    source = work / "m0/src/main/java/Api.java"
    classpath = os.pathsep.join(["m0/build/classes/java/test", *[n + "/build/classes/java/main" for n in names]])
    gradle = [args.gradle, "--offline", "--daemon", "--console=plain", f"--max-workers={args.workers}", "--parallel",
              "--warning-mode=fail", "--configuration-cache-problems=fail", "--configuration-cache",
              "--build-cache", "testClasses"]

    def sample(scenario, body, abi, record):
        if scenario in ("initial", "body", "abi"):
            source.write_text(f"public class Api {{ public static final int ABI = {abi}; "
                              f"public static int value() {{ return {body}; }} }}\n")
        if scenario == "restore":
            for name in names:
                shutil.rmtree(work / name / "build")
        start = time.perf_counter()
        output = command(gradle, work, env)
        elapsed = time.perf_counter() - start
        if scenario != "initial" and "configuration cache entry reused" not in output.lower():
            raise SystemExit(f"Expected configuration cache reuse in {scenario}\n{output}")
        outcomes = dict(re.findall(r"^> Task :(m\d+:compile(?:Test)?Java)(?: ([A-Z-]+))?\s*$", output, re.M))
        expected = {"noop": "UP-TO-DATE", "restore": "FROM-CACHE"}.get(scenario, "")
        for task in [n + ":compileJava" for n in names] + ["m0:compileTestJava"]:
            status = "UP-TO-DATE" if scenario == "body" and task != "m0:compileJava" else expected
            if scenario in ("prepare-delete", "delete") and task != "m0:compileTestJava":
                status = "UP-TO-DATE"
            # Gradle may remove stale outputs without invoking javac and mark the task up-to-date.
            # The file checks below are authoritative in both cases.
            if scenario == "delete" and task == "m0:compileTestJava" and outcomes.get(task) == "UP-TO-DATE":
                continue
            if outcomes.get(task) != status:
                raise SystemExit(f"Unexpected {scenario} outcome for {task}, expected {status or 'execution'}\n{output}")
        command([args.java, "-cp", classpath, "Probe", str(body + abi), str(modules)], work, env)
        if record:
            result[scenario].append(round(elapsed, 6))

    sample("initial", 1, 1000, False)
    configure = [args.gradle, "--offline", "--daemon", "--console=plain", f"--max-workers={args.workers}", "--parallel",
                 "--warning-mode=fail", "--no-configuration-cache", "--no-build-cache", "help"]
    for i in range(args.warmups + args.rounds):
        record = i >= args.warmups
        started = time.perf_counter()
        command(configure, work, env)
        if record:
            result["configure"].append(round(time.perf_counter() - started, 6))
        sample("noop", i + 1, i + 1000, record)
        sample("body", i + 2, i + 1000, record)
        sample("abi", i + 2, i + 1001, record)
        sample("restore", i + 2, i + 1001, record)

        # Introduce both files outside the timed region. A fresh stamp keeps the post-delete tree out of
        # the build cache, so this tests stale class removal rather than restoring the initial classes.
        tests = work / "m0/src/test/java"
        (tests / "Stamp.java").write_text(f"class Stamp {{ int round = {i}; }}\n")
        temporary = tests / "TemporaryClass.java"
        temporary.write_text("class TemporaryClass { static class Nested {} }\n")
        generated = [work / "m0/build/classes/java/test" / f"TemporaryClass{suffix}.class"
                     for suffix in ("", "$Nested")]
        sample("prepare-delete", i + 2, i + 1001, False)
        if not all(path.is_file() for path in generated):
            raise SystemExit("Deletion fixture did not compile both classes")
        temporary.unlink()
        sample("delete", i + 2, i + 1001, record)
        if any(path.exists() for path in generated):
            raise SystemExit("Deleted test source left stale class files")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--modules", type=int, choices=(1, 10, 50), nargs="+", default=[1])
    parser.add_argument("--modes", choices=MODES, nargs="+", default=MODES)
    parser.add_argument("--workers", type=int, default=2, help="maximum parallel Gradle workers")
    parser.add_argument("--rounds", type=int, default=3)
    parser.add_argument("--warmups", type=int, default=1)
    args = parser.parse_args()
    if args.workers < 1 or args.rounds < 1 or args.warmups < 0:
        parser.error("Choose positive workers, at least one round and nonnegative warmups.")
    args.gradle = shutil.which(os.getenv("GRADLE_BIN", "gradle"))
    if args.gradle:
        args.gradle = str(Path(args.gradle).absolute())
    elide = shutil.which(os.getenv("ELIDE_BIN", "elide"))
    if elide:
        elide = str(Path(elide).absolute())
    if not args.gradle or not elide or not os.getenv("JAVA_HOME"):
        parser.error("Supply installed GRADLE_BIN, ELIDE_BIN and a Java 17 JAVA_HOME.")
    if not list(CLASSPATH.glob("elide-gradle-plugin-*.jar")):
        parser.error("Run ./gradlew :elide-gradle-plugin:benchmarkClasspath first.")
    args.java = str(Path(os.environ["JAVA_HOME"]) / "bin/java")
    BUILD.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=BUILD) as temporary:
        root = Path(temporary)
        env = dict(os.environ, GRADLE_USER_HOME=str(root / "gradle-home"),
                   BENCH_CLASSPATH=str(CLASSPATH), BENCH_ELIDE=str(Path(elide).absolute()))
        java = command([args.java, "-version"], root, env)
        if 'version "17.' not in java:
            parser.error("Set JAVA_HOME to Java 17 for comparable results.")
        report = {"java": java.strip(), "platform": platform.platform(), "workers": args.workers, "parallel": True,
                  "gradle": command([args.gradle, "--version"], root, env).strip(),
                  "elide": command([elide, "--version"], root, env).strip(),
                  "warmups": args.warmups, "rounds": args.rounds, "series": []}
        try:
            for modules in args.modules:
                for mode in args.modes:
                    results = collections.defaultdict(list)
                    benchmark(root / f"{mode}-{modules}", mode, modules, args, env, results)
                    for scenario, values in results.items():
                        median = statistics.median(values)
                        p95 = sorted(values)[math.ceil(.95 * len(values)) - 1]
                        print(f"{modules:2d} {mode:8} {scenario:8} median={median:.3f}s p95={p95:.3f}s", flush=True)
                        report["series"].append(dict(modules=modules, mode=mode, scenario=scenario,
                                                     seconds=values, median=median, p95=p95))
        finally:
            command([args.gradle, "--stop"], root, env)
    target = BUILD / f"incremental-{time.time_ns()}.json"
    target.write_text(json.dumps(report, indent=2) + "\n")
    print(target)


if __name__ == "__main__":
    main()
