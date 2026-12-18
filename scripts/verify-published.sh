#!/usr/bin/env bash
# Use an installed Gradle binary if supplied (e.g. the 7.6.4 compatibility lane).
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
gradle="${GRADLE_BIN:-$root/gradlew}"
version="${1:-1.2.0}"
work="$(mktemp -d)"
trap 'rm -rf "$work" 2>/dev/null || { sleep 2; rm -rf "$work"; }' EXIT
export GRADLE_USER_HOME="$work/user-home"
mkdir "$work/app"
cd "$work/app"
cp -R "$root/example-project/src" .
cp "$root/example-project/build.gradle.kts" .
sed "s/version \"1.2.0\"/version \"$version\"/" "$root/example-project-remote/settings.gradle.kts" > settings.gradle.kts
cat >> settings.gradle.kts <<EOF_SETTINGS
dependencyResolutionManagement {
    versionCatalogs {
        create("elideLibs") { from("dev.elide.gradle:elide-gradle-catalog:$version") }
    }
}
EOF_SETTINGS
for mode in online offline offline; do
    flags=(--configuration-cache --configuration-cache-problems=fail --warning-mode=fail --max-workers=2)
    if [[ "$mode" = offline ]]; then flags+=(--offline); fi
    "$gradle" "${flags[@]}" clean build run | tee "$work/result"
    grep -Fq "Hello, World!" "$work/result"
done
grep -Fiq 'configuration cache entry reused' "$work/result"
"$gradle" --stop
