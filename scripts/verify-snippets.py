"""Compile guide examples against this checkout without resolving an Elide runtime."""

import os
import re
import subprocess
import tempfile
from pathlib import Path

root = Path(__file__).resolve().parents[1]
wrapper = root / ("gradlew.bat" if os.name == "nt" else "gradlew")
# Resolve the included plugin's own dependencies from the repository cache warmed by the main build.
include = 'includeBuild(System.getenv("ELIDE_PLUGIN_CHECKOUT"))\n    repositories { mavenCentral() }'


def snippets(guide, language="kotlin"):
    text = (root / "docs" / f"{guide}.md").read_text(encoding="utf-8")
    blocks = re.findall(rf"^```{language}\n(.*?)^```$", text, re.MULTILINE | re.DOTALL)
    if not blocks:
        raise SystemExit(f"No {language} snippets in {guide}.md")
    return blocks


def verify(name, settings, projects, expected=()):
    with tempfile.TemporaryDirectory(prefix=f"elide-{name}-") as tmp:
        directory = Path(tmp)
        (directory / "settings.gradle.kts").write_text(
            settings + f'\nrootProject.name = "{name}"\n', encoding="utf-8")
        for project, script in projects.items():
            folder = directory / project
            folder.mkdir()
            filename = "build.gradle" if project == "groovy" else "build.gradle.kts"
            (folder / filename).write_text(script, encoding="utf-8")
        command = [str(wrapper), "--offline", "--max-workers=2", "--console=plain", "--warning-mode=fail",
                   "--configuration-cache", "--configuration-cache-problems=fail", ":tasks", "--all"]
        for attempt in range(2):
            result = subprocess.run(command, cwd=directory, env=dict(os.environ, ELIDE_PLUGIN_CHECKOUT=str(root)),
                                    text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            if result.returncode:
                print(result.stdout)
                raise SystemExit(f"{name} failed to configure")
            required = [*expected, "Configuration cache entry reused"] if attempt else expected
            for entry in required:
                if entry not in result.stdout:
                    print(result.stdout)
                    raise SystemExit(f"{name} missing {entry}")
        print(f"Verified {name} and configuration cache reuse")


# Apply the documented local checkout substitution to both settings plugin examples.
bootstrap, marker, strict = snippets("pkg-st")
bootstrap = bootstrap.replace("pluginManagement {", "pluginManagement {\n    " + include)
bootstrap = bootstrap.replace(' version "<plugin-version>"', "")
marker = marker.replace(' version "<plugin-version>"', "")
managed, local = snippets("runtime-management")
modules, reports = snippets("aggregation")
installer, ecosystems, imports = snippets("install")
doclet_settings, doclet, links, custom_doclet = snippets("javadoc")
java = 'plugins { id("dev.elide")\n    java\n}\n'
settings = bootstrap + managed + modules + 'include(":web", ":groovy", ":python", ":installer", ":interop", ":nativeReports")\n'
verify("guides", settings, {
    "app": java + local + "".join(snippets("checks") + snippets("dependency-insights")
                                   + snippets("build-scans")) + links + custom_doclet,
    "lib": "".join(snippets("testing-elide")),
    "reports": reports,
    "installer": installer + imports,
    "python": "".join(snippets("python")),
    "web": 'plugins { id("dev.elide")\n    java\n    distribution\n}\n' + "".join(snippets("builds")),
    "groovy": "".join(snippets("builds", "groovy") + snippets("projects", "groovy")
                      + snippets("embedded-reports", "groovy")),
    "nativeReports": java + "".join(snippets("embedded-reports")),
    "interop": java + "".join(snippets("projects")),
}, ("app:elideCheckMainJvm", "web:stageCoreLibrary", "web:elideJvmJarCore", "web:elideBundleFrontend", "groovy:elideSite", "lib:integrationTests",
    "reports:elideAggregateReports", "installer:elideInstall", "python:elideUvSync", "interop:elideBuildTools.greet",
    "groovy:stageGreeting", "interop:stageElidePom", "nativeReports:elideReportIndex", "groovy:elideReportIndex"))

# Strict repository policy and the legacy Maven installer are mutually exclusive.
verify("strict", bootstrap + strict + 'include(":packages")\n',
       {"packages": java + ecosystems}, ("packages:elideInstall",))
verify("standalone", bootstrap.split("plugins {")[0] + marker, {})
tracing, = snippets("tracing")
verify("tracing", tracing.replace('includeBuild("/absolute/path/to/gradle")', include), {})
cloud, transfers, release = snippets("cloud")
verify("cloud", cloud.replace('includeBuild("/absolute/path/to/gradle")', include) + 'include(":library")\n',
       {"library": transfers + release},
       ("library:elideCloudUpload", "library:elideCloudDownload", "library:elideCloudMaven"))
verify("doclet", doclet_settings + 'include(":api")\n', {"api": doclet}, ("api:javadocJar",))
