"""Check published API documentation, catalog versions and local guide links (Python 3.11+)."""

import json
import re
import tomllib
from pathlib import Path
from urllib.parse import unquote, urlsplit
from zipfile import ZipFile

root = Path(__file__).resolve().parents[1]
plugin = root / "elide-gradle-plugin"
properties = dict(line.split("=", 1) for line in (root / "gradle.properties").read_text().splitlines()
                  if "=" in line and not line.startswith("#"))
version = properties["version"]
runtime = properties["elide.version"]
doclet = tomllib.loads((root / "gradle/libs.versions.toml").read_text())["versions"]["elideDoclet"]
catalog = tomllib.loads((root / "elide-gradle-catalog/build/version-catalog/libs.versions.toml").read_text())
readme = (root / "README.md").read_text()
extension = (plugin / "src/main/java/dev/elide/gradle/ElideExtension.java").read_text()

def require(condition, message):
    if not condition:
        raise SystemExit(message)


for alias, expected in {"elide": runtime, "elidePlugin": version, "elideDoclet": doclet}.items():
    require(catalog["versions"].get(alias) == expected, f"Expected {alias} = {expected} in generated catalog")
markers = {"elide": "dev.elide", "elideSettings": "dev.elide.settings", "elideReporting": "dev.elide.reporting",
           "elideCloudCache": "dev.elide.cloud.cache",
           "elideCloud": "dev.elide.cloud",
           "elideTracing": "dev.elide.tracing", "elidePkgSt": "dev.elide.pkgst"}
for alias, marker in markers.items():
    entry = catalog["plugins"][alias]
    require(entry["id"] == marker and entry["version"]["ref"] == "elidePlugin",
            f"Incorrect marker or version for {alias}")
    coordinate = marker.replace(".", "/") + "/" + marker + ".gradle.plugin"
    require(coordinate.removeprefix("dev/elide/") in (root / ".github/workflows/on.release.yml").read_text(),
            f"Missing release metadata for {marker}")
require(catalog["plugins"]["elideDoclet"]["id"] == "dev.elide.doclet", "Missing doclet plugin alias")
require(f'DEFAULT_RUNTIME_VERSION = "{runtime}"' in extension, "Runtime default differs from gradle.properties")
require(runtime in readme, "README does not mention the default runtime")
require(f'id("dev.elide.settings") version "{version}"' in readme, "README settings plugin version is stale")
require(doclet in (root / "docs/javadoc.md").read_text(), "Javadoc guide does not mention pinned doclet version")

for page in [root / "README.md", root / "TODO.md", root / "benchmarks/README.md", *(root / "docs").glob("*.md")]:
    text = re.sub(r"^```.*?^```", "", page.read_text(), flags=re.DOTALL | re.MULTILINE)
    for link in re.findall(r"\]\(([^)\s]+)\)", text):
        url = urlsplit(link)
        if url.scheme or url.netloc:
            continue
        destination = page.parent / unquote(url.path) if url.path else page
        require(destination.exists(), f"{page.name} has a broken link to {link}")
        if url.fragment and destination.suffix == ".md":
            headings = re.findall(r"^#{1,6} +(.+)$", destination.read_text(), re.MULTILINE)
            anchors = {re.sub(r"[^\w -]", "", title.lower()).replace(" ", "-") for title in headings}
            require(unquote(url.fragment) in anchors, f"{page.name} has a broken section link to {link}")

with ZipFile(plugin / f"build/libs/elide-gradle-plugin-{version}.jar") as archive:
    for marker in markers.values():
        descriptor = archive.read(f"META-INF/gradle-plugins/{marker}.properties").decode()
        fields = dict(line.split("=", 1) for line in descriptor.splitlines() if "=" in line)
        name = fields["implementation-class"].replace(".", "/") + ".class"
        require(name in archive.namelist(), f"{marker} is missing its implementation class")
        require(fields.get("compatibility.feature.configuration-cache") == "DECLARED_SUPPORTED",
                f"{marker} is missing the configuration cache declaration")

with ZipFile(plugin / f"build/libs/elide-gradle-plugin-{version}-javadoc.jar") as archive:
    for name in ("index.html", "llms.txt", "contracts.ndjson", "assets/search-index.js",
                 "dev/elide/gradle/ElideExtension.html", "dev/elide/gradle/ElideJavadocTask.md"):
        require(name in archive.namelist() and archive.getinfo(name).file_size, f"Missing or empty {name} in javadocJar")
    model = json.loads(archive.read("api.json"))
    require(model["module"]["version"] == version, "Wrong API version in javadocJar")
    types = {t["name"] for p in model["packages"] for t in p["types"]}
    for name in ["ElideExtension", "ElideSettingsExtension", "ElideJavadocTask", "ElideToolBlocks",
                 "ElideTargetReport", "ElideProject", "ElideProjectTasks", "ElideProjectQuery",
                 "ElideSitePreview", "ElideTracingSettings", "ElideTracingPlugin", "ElideReports",
                 "ElideReportingCommand", "ElideReportIndex", "ElideCloudCache", "ElideCloudSettings",
                 "ElideCloudUpload", "ElideCloudDownload", "ElideCloudMaven"]:
        require(name in types, f"Missing {name} in api.json")

print(f"Validated guides, catalog and API documentation for {version}")
