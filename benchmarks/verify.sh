#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
cd "$root"
mkdir -p benchmarks/build
java_command=${JAVA_HOME:+$JAVA_HOME/bin/}java

# Add process logging only during verification. Run offline twice: every round must really compile.
for variant in javac elide; do
  for round in 1 2; do
    log="benchmarks/build/$variant-$round.log"
    bash benchmarks/run.sh "$variant" --info > "$log" 2>&1 || { cat "$log"; exit 1; }
    for task in compileJava compileTestJava cliTest jar distTar distZip; do
      if ! grep -qx "> Task :$task" "$log"; then
        echo "$variant round $round did not execute $task" >&2
        cat "$log"
        exit 1
      fi
    done
    if [[ "$variant" == elide ]]; then
      # Elide 1.7 is quiet on success. Check Gradle's actual compiler launch for each task.
      for task in compileJava compileTestJava; do
        if ! grep -E '^Starting process .* dev[.]elide[.]gradle[.]ElideJavaCompilerLauncher .* javac -- @' "$log" |
            grep -F "/$task/java-compiler-args.txt" >/dev/null; then
          echo "Gradle did not launch Elide for $task in round $round" >&2
          cat "$log"
          exit 1
        fi
      done
    fi
    actual=$("$java_command" -cp "benchmarks/$variant/build/libs/hello-cli.jar" \
      dev.elide.benchmark.Main Ada Lovelace)
    if [[ "$actual" != 'Hello, Ada Lovelace!' ]]; then
      echo "Unexpected CLI output for $variant: $actual" >&2
      exit 1
    fi
  done
done
echo 'Both compiler variants rebuilt, tested, packaged, and ran successfully in two offline rounds.'
