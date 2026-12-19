"""Audit the deployed Gradle guide independently of the checkout's offline documentation checks."""
import concurrent.futures
import re
import subprocess
from pathlib import Path

BASE = "https://elide.help"
GUIDE = "/docs/build-tools-gradle"
ROOT = Path(__file__).resolve().parents[1]
SETTINGS = (ROOT / "example-project-remote/settings.gradle.kts").read_text()
RELEASE = re.search(r'id\("dev.elide.settings"\) version "([^"]+)"', SETTINGS)[1]
RUNTIME = re.search(r'version = "([^"]+)"', SETTINGS)[1]


def fetch(url):
    return subprocess.check_output(["curl", "--fail", "--silent", "--show-error", "--location", "--max-time", "30",
                                    "--proto", "=https", url], text=True)


def check(url):
    try:
        page = fetch(url)
    except subprocess.CalledProcessError:
        return "unreachable"
    if url.endswith(GUIDE + ".md"):
        missing = [literal for literal in ("dev.elide.settings", RELEASE, RUNTIME, 'maven("https://maven.elide.dev")')
                   if literal not in page]
        if missing:
            return "missing " + ", ".join(missing)
    return "ok"


if __name__ == "__main__":
    html = fetch(BASE + GUIDE)
    guide = fetch(BASE + GUIDE + ".md")
    pages = set(re.findall(r'hreflang="[^"]+" href="(https://elide.help/[^"]+)"', html))
    pages.add(BASE + GUIDE)
    urls = pages | {page + ".md" for page in pages} | set(re.findall(r'\]\((https://[^)]+)\)', guide))
    for plugin in ("dev.elide", "dev.elide.settings"):
        marker = plugin + ".gradle.plugin"
        urls.add(f"https://maven.elide.dev/{plugin.replace('.', '/')}/{marker}/{RELEASE}/{marker}-{RELEASE}.pom")
    failures = len(pages) < 2
    if failures:
        print("No translated guides discovered")
    for index in ("/sitemap-0.xml", "/llms.txt"):
        found = GUIDE in fetch(BASE + index)
        print(index, "indexed" if found else "missing")
        failures |= not found
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        for url, result in zip(sorted(urls), pool.map(check, sorted(urls))):
            print(url, result)
            failures |= result != "ok"
    raise SystemExit(int(failures))
