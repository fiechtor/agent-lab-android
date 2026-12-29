#!/usr/bin/env python3
"""Writes deps.lock: the runtime dependency closure of the droid-mcp modules below, without
Ktor and Netty, as `sha256 url` lines. Run `tools/resolve-deps.py > deps.lock` after adding a module
and check the diff: it trusts what the repositories serve today."""
import hashlib, json, re, sys, urllib.request, xml.etree.ElementTree as ET
MODULES = ["core", "files", "alarms", "location", "apps", "intent", "playback",
           "notification-listener", "notifications-reply", "settings", "dnd", "flashlight", "web",
           "calendar", "contacts", "sms"]
ROOTS = [("com.github.stixez.droid-mcp", "droid-mcp-" + m, "0.20.0") for m in MODULES]
# Markdown replies (commonmark-java, BSD-2-Clause) and its GFM table, strikethrough and task-list
# extensions. No autolink extension: it needs org.nibor.autolink; bare URLs are matched in Markdown.java.
ROOTS += [("org.commonmark", a, "0.33.0") for a in (
    "commonmark", "commonmark-ext-gfm-tables", "commonmark-ext-gfm-strikethrough",
    "commonmark-ext-task-list-items")]
# SKILL.md frontmatter, to compare with what an MCP server lists (snakeyaml-engine, Apache-2.0).
ROOTS += [("org.snakeyaml", "snakeyaml-engine", "2.10")]
# tar.bz2 speech model archives (commons-compress, Apache-2.0).
ROOTS += [("org.apache.commons", "commons-compress", "1.25.0")]
SKIP = ("io.ktor", "io.netty")
REPOS = ["https://dl.google.com/dl/android/maven2/", "https://repo1.maven.org/maven2/", "https://jitpack.io/"]
# Gradle would align these through constraints; this resolver does not read them.
DROP = ("kotlin-stdlib-jdk7", "kotlin-stdlib-jdk8")  # merged into kotlin-stdlib since 1.8
PIN = {"kotlinx-coroutines-android": "1.11.0"}
# Not in a Maven repository, so not part of the dependency graph above. sherpa-onnx's AAR carries its Java
# classes and the arm64 native libraries for the wake word engine; build.sh extracts its libs into the APK.
# The Wake Router also pinned kotlin-stdlib 2.1.20, but droid-mcp already brings the newer 2.4.21.
EXTRA = [("1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc",
          "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar")]
def get(url):
    try:
        with urllib.request.urlopen(url, timeout=60) as r: return r.read()
    except urllib.error.HTTPError: return None
def base(g, a, v): return f"{g.replace('.', '/')}/{a}/{v}/{a}-{v}"
def find(g, a, v):
    for repo in (REPOS[2:] if g.startswith("com.github") else REPOS[:2]):
        pom = get(repo + base(g, a, v) + ".pom")
        if pom: return repo, pom
    sys.exit(f"not found: {g}:{a}:{v}")
def version(s): return [int(x) if x.isdigit() else 0 for x in re.split(r"[.\-]", s)]
def read(g, a, v):
    """-> (artifact url or None, dependencies)"""
    repo, pom = find(g, a, v)
    raw = get(repo + base(g, a, v) + ".module")
    if raw:
        variants = [x for x in json.loads(raw).get("variants", [])
                    if x.get("attributes", {}).get("org.gradle.usage") in ("java-runtime", "kotlin-runtime")
                    and x["attributes"].get("org.gradle.category", "library") == "library"
                    and "sources" not in x["name"].lower()]
        def rank(x):
            p = x["attributes"].get("org.jetbrains.kotlin.platform.type", "jvm")
            return {"androidJvm": 0, "jvm": 1}.get(p, 9)
        variants.sort(key=rank)
        if variants and rank(variants[0]) < 9:
            x = variants[0]
            if "available-at" in x:
                at = x["available-at"]
                return None, [(at["group"], at["module"], at["version"])]
            deps = [(d["group"], d["module"], d.get("version", {}).get("requires") or d.get("version", {}).get("strictly"))
                    for d in x.get("dependencies", []) if d.get("attributes", {}).get("org.gradle.category") != "platform"]
            files = [f["url"] for f in x.get("files", []) if f["url"].endswith((".jar", ".aar"))]
            url = repo + base(g, a, v).rsplit("/", 1)[0] + "/" + files[0] if files else None
            return url, [d for d in deps if d[2]]
    ns = {"m": "http://maven.apache.org/POM/4.0.0"}
    root = ET.fromstring(pom)
    deps = []
    for d in root.findall("m:dependencies/m:dependency", ns):
        t = lambda n, default="": d.findtext("m:" + n, default, ns)
        if t("scope", "compile") in ("compile", "runtime") and t("optional") != "true":
            deps.append((t("groupId"), t("artifactId"), t("version").strip("[]")))
    packaging = root.findtext("m:packaging", "jar", ns)
    return (None if packaging == "pom" else repo + base(g, a, v) + (".aar" if packaging == "aar" else ".jar")), deps
chosen, seen, queue = {}, {}, list(ROOTS)
while queue:
    g, a, v = queue.pop(0)
    v = PIN.get(a, v)
    if a in DROP or g.startswith(SKIP) or ((g, a) in chosen and version(chosen[g, a]) >= version(v)): continue
    chosen[g, a] = v
    seen[g, a] = read(g, a, v)
    queue += seen[g, a][1]
for key in sorted(chosen):
    url = seen[key][0]
    if not url: continue
    data = get(url)
    if data is None: sys.exit("missing artifact " + url)
    print(hashlib.sha256(data).hexdigest(), url)
for sha, url in EXTRA:
    print(sha, url)
