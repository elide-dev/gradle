#!/usr/bin/env python3
"""Loopback-only subset of the elide-cloud CLI for CI without the private binary."""

import http.client
import json
import os
import sys
from pathlib import Path
from urllib.parse import urlsplit

routes = {
    "build lease": ("POST", "/v1/leases"),
    "build revoke-lease": ("DELETE", "/v1/lease"),
    "telemetry traces": ("POST", "/v1/traces"),
    "cache gradle-get": ("GET", "/v1/cache/gradle/{key}"),
    "cache gradle-put": ("PUT", "/v1/cache/gradle/{key}"),
    "artifacts put": ("PUT", "/v1/artifacts/{build}/{kind}/{filename}"),
    "artifacts head": ("HEAD", "/v1/artifacts/{build}/{kind}/{filename}"),
    "artifacts get": ("GET", "/v1/artifacts/{build}/{kind}/{filename}"),
    "uploads create": ("POST", "/v1/uploads"),
    "uploads get": ("GET", "/v1/uploads/{upload}"),
    "uploads part": ("PUT", "/v1/uploads/{upload}/parts/{part}"),
    "uploads complete": ("POST", "/v1/uploads/{upload}/complete"),
}

command = " ".join(sys.argv[1:3])
method, route = routes[command]
env = os.environ
origin = urlsplit(env["ELIDE_CLOUD_TELEMETRY_ENDPOINT" if command == "telemetry traces"
                      else "ELIDE_CLOUD_BUILD_ENDPOINT"])
if origin.scheme != "http" or origin.hostname != "127.0.0.1" or not origin.port:
    sys.exit("Fixture requires a loopback endpoint")
forbidden = "ELIDE_CLOUD_ACCESS_TOKEN"
credential = "ELIDE_CLOUD_BUILD_LEASE"
if command in ("build lease", "telemetry traces"):
    forbidden, credential = credential, forbidden
assert forbidden not in env and "ELIDE_MAVEN_ACCESS_TOKEN" not in env
assert sys.argv[3:5] == ["--json", "-"]
request = json.load(sys.stdin)
assert env[credential] not in json.dumps([sys.argv, request])
headers = {"Authorization": "Bearer " + env[credential]}
if "metadata" in request:
    headers["x-elide-artifact-metadata"] = json.dumps(request["metadata"])
if "range" in request:
    headers["Range"] = request["range"]
body = json.dumps(request["body"]).encode() if "body" in request else None
if method == "PUT":
    assert sys.argv[5] == "--input"
    body = Path(sys.argv[6]).read_bytes()
connection = http.client.HTTPConnection("127.0.0.1", origin.port, timeout=15)
connection.request(method, route.format(**request.get("path", {})), body, headers)
response = connection.getresponse()
data = response.read()
if not 200 <= response.status < 300:
    error = {"message": f"HTTP {response.status} {response.reason}"}
    if method != "HEAD" and "--output" not in sys.argv:
        try:
            error["details"] = json.loads(data or b"{}")
        except ValueError:
            print(json.dumps({"error": {"message": "server returned non-JSON"}}), file=sys.stderr)
            sys.exit(1)
    print(json.dumps({"error": error}), file=sys.stderr)
    sys.exit(3 if response.status in (401, 403) else 1)
if method == "HEAD" or (method == "GET" and command != "uploads get"):
    if method == "GET":
        assert sys.argv[5] == "--output"
        with open(sys.argv[6], "xb") as output:
            output.write(data)
    print(json.dumps({"headers": {k.lower(): v for k, v in response.getheaders()}, "bytes": len(data)}))
else:
    print(data.decode() or "{}")
