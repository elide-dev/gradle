"""Exercise Gradle Cloud integrations against loopback endpoints with disposable credentials."""

import argparse
import hashlib
import json
import os
import shutil
import statistics
import subprocess
import sys
import tempfile
import threading
import time
import traceback
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--benchmark", type=int, default=0, metavar="ROUNDS",
                    help="measure clean compilation with caching off, local and over loopback")
parser.add_argument("--fixture-cli", action="store_true", help="use the CI adapter instead of elide-cloud")
args = parser.parse_args()
if not __debug__:
    parser.error("These checks require Python assertions")
rounds = args.benchmark
root = Path(__file__).resolve().parents[1]
cli = str(root / "scripts/fixtures/cloud-cli.py") if args.fixture_cli else shutil.which(
    os.environ.get("ELIDE_CLOUD_CLI", "elide-cloud"))
if not cli:
    raise SystemExit("Set ELIDE_CLOUD_CLI to an elide-cloud executable with cache gradle-get support.")
objects, requests, leases = {}, [], {}
sessions = {}
access = "synthetic-access-token-only"
maven = "synthetic-maven-token-only"
fault = None
private = "private-server-diagnostic"
secrets = {access, maven, private}
errors = []
spans = []


class Endpoint(ThreadingHTTPServer):
    def handle_error(self, request, client_address):
        # Forward assertion failures without printing credentials or request bodies.
        errors.append(traceback.extract_tb(sys.exc_info()[2])[-1].lineno)


class Server(BaseHTTPRequestHandler):
    def log_message(self, *args):
        # Keep request paths and any unexpected query parameters out of CI logs.
        pass

    def reply(self, status=200, data=b"{}", digest=None, content_range=None):
        self.send_response(status)
        self.send_header("Content-Length", str(len(data)))
        if digest:
            self.send_header("ETag", '"' + digest + '"')
        if content_range:
            self.send_header("Content-Range", content_range)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)

    def handle_request(self):
        requests.append((self.command, self.path))
        assert self.headers["Authorization"].startswith("Bearer ")
        token = self.headers["Authorization"].removeprefix("Bearer ")
        data = self.rfile.read(int(self.headers.get("Content-Length", "0")))
        if self.path == "/v1/leases":
            assert self.command == "POST" and token == access
            body = json.loads(data)
            assert body["project"] == "demo" and body["sharing"] == "user"
            if fault == "non-json":
                return self.reply(403, private.encode())
            if fault == "denied":
                return self.reply(403, json.dumps(dict(error=private)).encode())
            lease = os.urandom(32).hex()
            secrets.add(lease)
            if fault == "expired":
                return self.reply(201, json.dumps(dict(token=lease, expiresAt=1)).encode())
            leases[lease] = body["writable"]
            return self.reply(201, json.dumps(dict(token=lease, expiresAt=int(time.time()*1000)+300000)).encode())
        if self.path == "/v1/traces":
            assert self.command == "POST" and token == access and json.loads(data)["resourceSpans"]
            assert all(secret.encode() not in data for secret in secrets)
            spans.extend(json.loads(data)["resourceSpans"][0]["scopeSpans"][0]["spans"])
            if fault == "trace":
                return self.reply(503, json.dumps(dict(error=private)).encode())
            return self.reply()
        assert token in leases
        if self.command == "DELETE":
            assert self.path == "/v1/lease"
            del leases[token]
            return self.reply()
        if fault == "cache" and self.command == "GET" and self.path.startswith("/v1/cache/gradle/"):
            return self.reply(503, json.dumps(dict(error=private)).encode())
        if self.path == "/v1/uploads":
            assert leases[token]
            body = json.loads(data)
            sessions.setdefault(body["id"], (body, {}))
            chunk = 1 if fault == "chunk" else 8 << 20
            return self.reply(201, json.dumps(dict(id=body["id"], state="pending", partBytes=chunk)).encode())
        if self.path.startswith("/v1/uploads/"):
            assert leases[token]
            body, parts = sessions[self.path.split("/")[3]]
            if self.command == "GET":
                if fault == "gone":
                    return self.reply(410, json.dumps(dict(error=private)).encode())
                accepted = [dict(number=n, digest=hashlib.sha256(chunk).hexdigest(), size=len(chunk))
                            for n, chunk in parts.items()]
                if fault == "duplicate":
                    accepted *= 2
                if fault == "size":
                    accepted[0]["size"] += 1
                if fault == "digest":
                    accepted[0]["digest"] = "0" * 64
                session = dict(id=private if fault == "session" else body["id"], state="pending", parts=accepted)
                return self.reply(200, json.dumps(session).encode())
            if self.command == "PUT":
                n = int(self.path.split("/")[-1])
                if n == 2 and sum(url == self.path for _, url in requests) == 1:
                    return self.reply(503)
                assert n not in parts
                parts[n] = data
                return self.reply(204, b"")
            value = b"".join(parts.values())
            assert hashlib.sha256(value).hexdigest() == body["digest"] and self.path.endswith("/complete")
            objects["/v1/" + body["path"]] = value
            return self.reply()
        if self.command == "PUT":
            assert leases[token]
            if "/artifacts/" in self.path:
                if fault == "conflict":
                    return self.reply(409, json.dumps(dict(error=private)).encode())
                metadata = json.loads(self.headers["x-elide-artifact-metadata"])
                assert metadata["attributes"]["sha256"] == hashlib.sha256(data).hexdigest()
            objects[self.path] = data
            return self.reply(201, b"")
        if self.path not in objects:
            return self.reply(404)
        if "/artifacts/" in self.path and self.command == "GET":
            assert not leases[token]
        value = objects[self.path]
        digest = hashlib.sha256(value).hexdigest()
        if fault == "etag" and self.command == "HEAD":
            digest = private
        if fault == "changed" and self.command == "GET":
            digest = "0" * 64
        if fault == "corrupt" and self.command == "GET":
            value = bytes([value[0] ^ 1]) + value[1:]
        if "Range" in self.headers:
            start, end = map(int, self.headers["Range"].removeprefix("bytes=").split("-"))
            actual = start + 1 if fault == "range" and start else start
            return self.reply(206, value[start:end+1], digest, f"bytes {actual}-{end}/{len(value)}")
        return self.reply(200, value, digest)

    do_POST = do_GET = do_HEAD = do_PUT = do_DELETE = handle_request


settings = """
pluginManagement {
    includeBuild(System.getenv('CHECKOUT'))
    repositories { mavenCentral() }
}
plugins { id 'dev.elide.cloud.cache'
          id 'dev.elide.tracing' }
rootProject.name = 'test'
def localOnly = providers.gradleProperty('localOnly').isPresent()
buildCache {
    local {
        enabled = localOnly
        directory = new File(settingsDir, 'local-cache')
    }
    remote(dev.elide.gradle.ElideCloudCache) {
        enabled = !localOnly
        executable = System.getenv('ELIDE_CLOUD_CLI')
        project = 'demo'
        push = providers.gradleProperty('writer').isPresent()
    }
}
elideTracing {
    enabled.set(!providers.gradleProperty('measure').isPresent())
    cloudExecutable.set(System.getenv('ELIDE_CLOUD_CLI'))
    timeoutMillis.set(5000)
    operationSpans.set(true)
    taskNames.add("cloudCache")
}
"""
build = """
plugins { id 'java-library'
          id 'maven-publish'
          id 'dev.elide.cloud' }
group = 'org.example'
version = '1.0'
java { withSourcesJar() }
publishing {
    publications { lib(MavenPublication) { from components.java } }
    repositories { maven { name = 'Stage'; url = layout.buildDirectory.dir('stage') } }
}
elideCloud {
    executable.set(System.getenv('ELIDE_CLOUD_CLI'))
    project.set('demo')
    buildId.set('sample')
}
elideCloudUpload {
    if (providers.gradleProperty('large').isPresent()) source.set(file('large.bin'))
    else source.set(tasks.jar.archiveFile)
}
tasks.register('uploadSources', dev.elide.gradle.ElideCloudUpload) {
    source.set(tasks.sourcesJar.archiveFile)
}
elideCloudDownload {
    sha256.set(providers.gradleProperty('pin'))
    filename.set(providers.gradleProperty('large').isPresent() ? 'large.bin' : 'test-1.0.jar')
    destination.set(layout.buildDirectory.file('download.jar'))
}
elideCloudMaven {
    dependsOn 'publishLibPublicationToStageRepository'
    repository.set('test')
    groupId.set('org.example')
    artifactId.set('test')
    releaseVersion.set('1.0')
    assets.set(layout.buildDirectory.dir('stage/org/example/test/1.0'))
}
"""


def run(folder, *tasks, fails=None, simulate=None):
    global fault
    fault = simulate
    print("Testing", *tasks, "fault =", fault, flush=True)
    env = dict(os.environ, CHECKOUT=str(root), ELIDE_CLOUD_CLI=cli,
               ELIDE_CLOUD_ACCESS_TOKEN=access, ELIDE_CLOUD_BUILD_ENDPOINT=origin,
               ELIDE_CLOUD_TELEMETRY_ENDPOINT=origin, ELIDE_CLOUD_ENDPOINT=origin)
    env.pop("ELIDE_CLOUD_BUILD_LEASE", None)
    env["ELIDE_MAVEN_ACCESS_TOKEN"] = maven
    output = subprocess.run([str(root / ("gradlew.bat" if os.name == "nt" else "gradlew")),
                             "--warning-mode=fail", "--configuration-cache", "--configuration-cache-problems=fail",
                             "--max-workers=2", "--console=plain", "--stacktrace", *tasks],
                            cwd=folder, env=env, text=True, timeout=180,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    assert not errors, f"Endpoint validation failed at lines {errors}"
    assert all(secret not in output.stdout for secret in secrets), "Private value in Gradle output"
    if (output.returncode != 0) != bool(fails) or (fails and fails not in output.stdout):
        raise AssertionError(output.stdout)
    assert not leases, "Build left a live lease"
    return output.stdout


def measure(folder):
    samples = {}
    for mode, flags in {"disabled": ["--no-build-cache"], "local": ["--build-cache", "-PlocalOnly"],
                        "cloud_loopback": ["--build-cache"], "cloud_traced": ["--build-cache"]}.items():
        command = ["clean", "compileJava", *flags]
        if mode != "cloud_traced":
            command.append("-Pmeasure")
        run(folder, *command)
        times = []
        for _ in range(rounds):
            before = len(requests)
            start = time.perf_counter()
            output = run(folder, *command)
            times.append(round(1000 * (time.perf_counter() - start), 2))
            assert (("POST", "/v1/traces") in requests[before:]) == (mode == "cloud_traced")
            assert "Configuration cache entry reused" in output
            assert ("compileJava FROM-CACHE" in output) == (mode != "disabled")
        samples[mode] = dict(milliseconds=times, median=statistics.median(times))
    print(json.dumps(samples))


with Endpoint(("127.0.0.1", 0), Server) as server, tempfile.TemporaryDirectory() as tmp:
    origin = f"http://127.0.0.1:{server.server_port}"
    threading.Thread(target=server.serve_forever, daemon=True).start()
    first, second = Path(tmp)/"producer", Path(tmp)/"reader"
    for folder in (first, second):
        (folder/"src/main/java").mkdir(parents=True)
        (folder/"src/main/java/Demo.java").write_text("public class Demo {}")
        (folder/"settings.gradle").write_text(settings)
        (folder/"build.gradle").write_text(build)
    run(first, "help", "--build-cache")
    assert not requests
    run(first, "compileJava", "--build-cache", "-Pwriter")
    assert any(path.startswith("/v1/cache/gradle/") for path in objects)
    assert ("POST", "/v1/traces") in requests
    assert {"elide.cache.load", "elide.cache.store"} <= {span["name"] for span in spans}, spans
    spans.clear()
    assert "compileJava FROM-CACHE" in run(second, "clean", "compileJava", "--build-cache")
    assert "Configuration cache entry reused" in run(second, "clean", "compileJava", "--build-cache")
    hits = [span for span in spans if span["name"] == "elide.cache.load"]
    assert len(hits) == 2 and all(hit["attributes"][0]["value"]["stringValue"] == "hit" for hit in hits)
    for failure in ("corrupt", "cache"):
        before = len(requests)
        output = run(second, "clean", "compileJava", "--build-cache", "-Pwriter", simulate=failure)
        assert "compileJava FROM-CACHE" not in output and (second/"build/classes/java/main/Demo.class").is_file()
        assert [method for method, url in requests[before:] if url.startswith("/v1/cache/")] == ["GET"]
    before = len(requests)
    run(second, "clean", "compileJava", "--no-build-cache", simulate="trace")
    assert ("POST", "/v1/traces") in requests[before:]
    before = len(requests)
    run(second, "clean", "compileJava", "--build-cache", "--offline")
    preview = run(first, "elideCloudUpload", "--preview", "elideCloudMaven", "--preview", "--offline")
    manifest = next(json.loads(line) for line in preview.splitlines() if line.startswith("{") and '"assets"' in line)
    staged = first/"build/stage/org/example/test/1.0"
    assets = {asset["name"] for asset in manifest["assets"]}
    assert {"test-1.0.jar", "test-1.0-sources.jar", "test-1.0.pom", "test-1.0.module",
            "test-1.0.jar.sha256"} <= assets
    for asset in manifest["assets"]:
        data = (staged/asset["name"]).read_bytes()
        assert asset["size"] == len(data) and asset["sha256"] == hashlib.sha256(data).hexdigest()
    run(first, "elideCloudUpload", "--offline", fails="Cloud transfers are unavailable offline")
    assert len(requests) == before
    for failure, message in [("denied", "Cloud access denied"), ("non-json", "Cloud build lease failed"),
                             ("expired", "Invalid or expired Cloud build lease")]:
        before = len(requests)
        run(first, "elideCloudUpload", simulate=failure, fails=message)
        assert [pair for pair in requests[before:] if pair[1] != "/v1/traces"] == [("POST", "/v1/leases")]
    before = len(requests)
    run(first, "elideCloudUpload", "uploadSources")
    batch = requests[before:]
    assert batch.count(("POST", "/v1/leases")) == batch.count(("DELETE", "/v1/lease")) == 1
    # Gradle may interleave the two independent uploads.
    for filename in ("test-1.0.jar", "test-1.0-sources.jar"):
        path = "/v1/artifacts/sample/artifact/" + filename
        assert [method for method, url in batch if url == path] == ["PUT", "HEAD"], batch
    before = len(requests)
    run(first, "elideCloudUpload", simulate="conflict", fails="Cloud artifacts put failed")
    assert [method for method, url in requests[before:] if "/artifacts/" in url] == ["PUT"]
    run(second, "elideCloudDownload")
    artifact = (first/"build/libs/test-1.0.jar").read_bytes()
    target = second/"build/download.jar"
    assert target.read_bytes() == artifact
    target.write_bytes(b"keep previous download")
    for failure, message in [("corrupt", "Cloud object SHA-256 mismatch"), ("etag", "Invalid Cloud response"),
                             ("changed", "Cloud object changed"), ("pin", "does not match the pinned SHA-256")]:
        before = len(requests)
        flags = ["-Ppin=" + "0" * 64] if failure == "pin" else []
        run(second, "elideCloudDownload", *flags, simulate=failure, fails=message)
        methods = [method for method, url in requests[before:] if "/artifacts/" in url]
        assert methods == (["HEAD"] if failure == "etag" else ["HEAD", "GET"])
        assert target.read_bytes() == b"keep previous download" and not list(target.parent.glob(".elide-download-*"))
    large = first/"large.bin"
    large.write_bytes(b"x" * (32 << 20) + b"more")
    run(first, "elideCloudUpload", "-Plarge", fails="Cloud uploads part failed")
    for failure, message in [("chunk", "Invalid Cloud upload session"), ("gone", "Upload expired or object deleted"),
                             ("session", "Invalid Cloud resume session"),
                             ("duplicate", "Invalid Cloud upload part list"), ("size", "Invalid Cloud upload part list"),
                             ("digest", "Previously uploaded part has an unexpected digest")]:
        before = len(requests)
        run(first, "elideCloudUpload", "-Plarge", simulate=failure, fails=message)
        methods = [method for method, url in requests[before:] if url.startswith("/v1/uploads")]
        assert methods == (["POST"] if failure == "chunk" else ["POST", "GET"])
    run(first, "elideCloudUpload", "-Plarge")
    assert len(sessions) == 1
    assert sum(url.endswith("/parts/1") for _, url in requests) == 1
    run(second, "elideCloudDownload", "-Plarge", simulate="range", fails="Unexpected Cloud download range")
    assert target.read_bytes() == b"keep previous download" and not list(target.parent.glob(".elide-download-*"))
    run(second, "elideCloudDownload", "-Plarge")
    assert (second/"build/download.jar").read_bytes() == large.read_bytes()
    if rounds > 0:
        measure(second)
    assert not leases
    server.shutdown()
    print("Cloud CLI loopback checks passed")
