#!/usr/bin/env bash
# The app's MCP skills import against the official example server and the conformance client
# scenarios, both at pinned versions. Needs a JDK 11+, Node 22+ and git; downloads on first use.
set -euo pipefail
cd "$(dirname "$0")/.."
# modelcontextprotocol/typescript-sdk v2.6.0, whose examples/skills is the server.
sdk=fae78de4b96fac9a5999e8dbbaf089750e60461f
out=build/mcp-skills
mkdir -p "$out/node" "$out/classes" build/test-deps

while read -r sha url; do
  case "$url" in
    */org/snakeyaml/*|*/org/commonmark/*)
      f=build/test-deps/${url##*/}
      if [ ! -f "$f" ]; then # Google's mirror first, as in tests/java-tests.sh: Central rate-limits GitHub's runners.
        curl -fsSL --retry 2 -o "$f.tmp" "${url/repo1.maven.org/maven-central.storage-download.googleapis.com}" ||
          curl -fsSL --retry 6 -o "$f.tmp" "$url"
        mv "$f.tmp" "$f"
      fi
      python3 -c 'import hashlib,sys; h,f=sys.argv[1],sys.argv[2]; assert hashlib.sha256(open(f,"rb").read()).hexdigest()==h, f+" hash mismatch"' "$sha" "$f"
      ;;
  esac
done < deps.lock
CP=$(printf '%s:' build/test-deps/*.jar)
javac -nowarn -classpath "$CP" -sourcepath src -d "$out/classes" tests/mcp-skills/McpSkillsDriver.java
driver="java -cp $out/classes:$CP nl.fiechtor.agent.McpSkillsDriver"

if [ ! -d "$out/sdk/.git" ]; then
  git init -q "$out/sdk"
  git -C "$out/sdk" remote add origin https://github.com/modelcontextprotocol/typescript-sdk
  git -C "$out/sdk" sparse-checkout set examples/skills
fi
git -C "$out/sdk" fetch -q --depth 1 --filter=blob:none origin "$sdk"
git -C "$out/sdk" checkout -q --force "$sdk"

cp tests/mcp-skills/package.json tests/mcp-skills/package-lock.json "$out/node/"
(cd "$out/node" && npm ci --no-fund --no-audit --loglevel=error)
shim="$out/node/node_modules/@mcp-examples/shared"
mkdir -p "$shim"
cp tests/mcp-skills/shared.js "$shim/index.js"
echo '{"name":"@mcp-examples/shared","type":"module","exports":"./index.js"}' > "$shim/package.json"

# A copy of the example that the test may edit, beside the node_modules it resolves from.
work="$out/node/example"
rm -rf "$work" "$out/state"
cp -R "$out/sdk/examples/skills" "$work"
mkdir -p "$out/state"

port=${MCP_SKILLS_PORT:-38765}
server=
stop() { [ -z "$server" ] || { kill "$server" 2>/dev/null || true; wait "$server" 2>/dev/null || true; server=; }; }
trap stop EXIT
start() {
  "$out/node/node_modules/.bin/tsx" "$work/server.ts" -- --http --port "$port" 2>"$out/server.log" &
  server=$!
  for _ in $(seq 60); do
    grep -q listening "$out/server.log" && return
    kill -0 "$server" 2>/dev/null || break
    sleep 0.5
  done
  cat "$out/server.log" >&2
  return 1
}

echo "== example server: import"
start
$driver first "http://localhost:$port/mcp" "$out/state"
stop
echo "== example server: update and name clash"
echo "Added later." >> "$work/skills/git-workflow/SKILL.md"
mkdir -p "$work/skills/acme/support/escalation"
printf -- '---\nname: escalation\ndescription: Another one with the same name.\n---\n\nBody.\n' > "$work/skills/acme/support/escalation/SKILL.md"
start
$driver second "http://localhost:$port/mcp" "$out/state"
stop

for scenario in no-prefetch verify-digest verify-size verify-frontmatter; do
  echo "== conformance: sep-2640-client-$scenario"
  # Extension scenarios are on no spec timeline, hence --force. A skipped check must not pass.
  "$out/node/node_modules/.bin/conformance" client --command "$driver conformance" \
    --scenario "sep-2640-client-$scenario" --force --verbose 2>&1 | tee "$out/conformance.log"
  grep -q '"status": *"SUCCESS"' "$out/conformance.log" && ! grep -qE '"status": *"(FAILURE|SKIPPED|WARNING)"' "$out/conformance.log"
done
