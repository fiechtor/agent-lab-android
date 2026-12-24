package nl.fiechtor.agent;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

public class ExtensionsTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual),
            message + " (expected " + expected + ", got " + actual + ")");
    }
    interface Action { void run() throws Exception; }
    static String refused(Action action, String message) {
        try { action.run(); }
        catch (Exception e) { checks++; return String.valueOf(e.getMessage()); }
        throw new AssertionError(message);
    }

    static final class Bytes implements Store.Bytes {
        final LinkedHashMap<String,String> map = new LinkedHashMap<>();
        int commits = 0;
        public String get(String key, String def) { return map.containsKey(key) ? map.get(key) : def; }
        public void commit(Map<String,String> puts, Set<String> removals) {
            commits++;
            for (String k : removals) map.remove(k);
            map.putAll(puts);
        }
    }
    static final class Secrets implements Store.Secrets {
        boolean broken;
        public String[] encrypt(String value) throws Exception {
            if (broken) throw new IllegalStateException("encrypt failed");
            return new String[]{"iv", Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8))};
        }
        public String decrypt(String iv, String data) throws Exception {
            if (broken) throw new IllegalStateException("decrypt failed");
            return new String(Base64.getDecoder().decode(data), StandardCharsets.UTF_8);
        }
    }
    static Store load(Bytes bytes) { return load(bytes, new Secrets()); }
    static Store load(Bytes bytes, Secrets secrets) { return Store.load(bytes, secrets, null); }

    static void write(File file, String text) throws IOException {
        file.getParentFile().mkdirs();
        try (Writer out = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) { out.write(text); }
    }
    static File tempDir(File parent, String prefix) throws IOException {
        File dir = new File(parent, prefix + "-" + UUID.randomUUID());
        if (!dir.mkdirs()) throw new IOException("could not make " + dir);
        return dir;
    }
    static String manifest(String name, String desc, String tools, String settings) {
        return "{\"name\":" + q(name) + ",\"description\":" + q(desc) + ",\"tools\":[" + tools + "]"
            + (settings == null ? "" : ",\"settings\":[" + settings + "]") + "}";
    }
    static String tool(String name, String desc) { return "{\"name\":" + q(name) + ",\"description\":" + q(desc) + "}"; }
    static String q(String s) {
        StringBuilder b = new StringBuilder("\"");
        Grants.quote(b, s);
        return b.substring(1);
    }
    static File extension(File parent, String folder, String name, String toolName) throws IOException {
        File dir = new File(parent, folder);
        write(new File(dir, "manifest.json"), manifest(name, "Does " + name,
            tool(toolName, "Run " + toolName), null));
        write(new File(dir, "index.js"), "export default function (pi) {}\n");
        return dir;
    }

    public static void main(String[] args) throws Exception {
        File tmp = Files.createTempDirectory("agentlab-extensions-test").toFile();
        try {
            manifestValidation(tmp);
            settingsAndStore(tmp);
            libraryLifecycle(tmp);
            settingsIsolationAndIntegrity(tmp);
            builderToolsAndProposals(tmp);
            statusAndEncoding();
        } finally {
            Quarantine.deleteTree(tmp);
        }
        System.out.println("ExtensionsTest: " + checks + " checks passed.");
    }

    static void manifestValidation(File tmp) throws Exception {
        String full = "{"
            + "\"name\":\"weather\",\"description\":\"Forecasts\","
            + "\"tools\":[" + tool("weather_forecast", "Forecast a place") + "],"
            + "\"settings\":["
            + "{\"key\":\"api_key\",\"label\":\"API key\",\"type\":\"secret\",\"required\":true},"
            + "{\"key\":\"units\",\"label\":\"Units\",\"type\":\"choice\",\"choices\":[\"metric\",\"imperial\"],\"default\":\"metric\"},"
            + "{\"key\":\"days\",\"label\":\"Days\",\"type\":\"number\",\"default\":3},"
            + "{\"key\":\"loud\",\"label\":\"Loud\",\"type\":\"switch\",\"default\":false},"
            + "{\"key\":\"note\",\"label\":\"Note\",\"type\":\"text\"}"
            + "]}";
        Extensions.Manifest m = Extensions.parse(full);
        equal("weather", m.name, "manifest name");
        equal("Forecasts", m.description, "manifest description");
        equal(1, m.tools.size(), "tool count");
        equal("weather_forecast", m.tools.get(0).name, "tool name");
        equal(5, m.settings.size(), "setting count");
        check(m.setting("api_key").required, "secret setting required");
        equal("metric", m.setting("units").defaultText, "choice default");
        equal("3", m.setting("days").defaultText, "number default normalized");
        equal("false", m.setting("loud").defaultText, "switch default");

        check(refused(() -> Extensions.parse("not json"), "invalid JSON refused").contains("JSON"), "invalid JSON message");
        check(refused(() -> Extensions.parse("{\"name\":\"x\",\"description\":\"d\",\"tools\":[" + tool("a_b", "d") + "],\"extra\":1}"),
            "unknown top field refused").contains("unknown field"), "unknown field message");
        check(refused(() -> Extensions.parse("{\"name\":\"Bad_Name\",\"description\":\"d\",\"tools\":[" + tool("a_b", "d") + "]}"),
            "bad name refused").contains("lowercase"), "bad name message");
        check(refused(() -> Extensions.parse("{\"name\":\"x\",\"description\":\"d\",\"tools\":[]}"),
            "empty tools refused").contains("at least one tool"), "empty tools message");
        check(refused(() -> Extensions.parse(manifest("x", "d", tool("phone_call", "x"), null)),
            "phone prefix refused").contains("phone_"), "phone prefix message");
        check(refused(() -> Extensions.parse(manifest("x", "d", tool("mcp__a", "x"), null)),
            "mcp prefix refused").contains("mcp__"), "mcp prefix message");
        check(refused(() -> Extensions.parse(manifest("x", "d", tool("read", "x"), null)),
            "built-in clash refused").contains("clashes"), "built-in clash message");
        check(refused(() -> Extensions.parse(manifest("x", "d", tool("a_b", "x") + "," + tool("a_b", "y"), null)),
            "duplicate tool refused").contains("twice"), "duplicate tool message");
        check(refused(() -> Extensions.parse(manifest("x", "d", "{\"name\":\"a_b\"}", null)),
            "tool description required").contains("description"), "tool description message");
        check(refused(() -> Extensions.parse(manifest("x", "d", tool("a_b", "x"),
            "{\"key\":\"mode\",\"label\":\"Mode\",\"type\":\"choice\"}")),
            "choice needs choices").contains("choices"), "choice choices message");
        check(refused(() -> Extensions.parse(manifest("x", "d", tool("a_b", "x"),
            "{\"key\":\"mode\",\"label\":\"Mode\",\"type\":\"choice\",\"choices\":[\"a\",\"b\"],\"default\":\"c\"}")),
            "choice default checked").contains("default"), "choice default message");
        check(refused(() -> Extensions.parse(manifest("x", "d", tool("a_b", "x"),
            "{\"key\":\"n\",\"label\":\"N\",\"type\":\"number\",\"default\":\"x\"}")),
            "number default type checked").contains("number"), "number default message");
        check(refused(() -> Extensions.parse(manifest("x", "d", tool("a_b", "x"),
            "{\"key\":\"s\",\"label\":\"S\",\"type\":\"switch\",\"default\":\"yes\"}")),
            "switch default type checked").contains("true or false"), "switch default message");
        check(refused(() -> Extensions.parse(manifest("x", "d", tool("a_b", "x"),
            "{\"key\":\"mode\",\"label\":\"Mode\",\"type\":\"choice\",\"choices\":[\"a\"],\"unknown\":1}")),
            "loading unknown setting field refused").contains("unknown field"), "setting unknown field message");

        File folder = tempDir(tmp, "inspect");
        check(refused(() -> Extensions.inspect(folder), "missing manifest refused").contains("manifest.json"), "missing manifest message");
        write(new File(folder, "manifest.json"), manifest("weather", "Forecasts", tool("weather_forecast", "Forecast"), null));
        check(refused(() -> Extensions.inspect(folder), "missing index refused").contains("index.js"), "missing index message");
        write(new File(folder, "index.js"), "export default function(){}");
        equal("weather", Extensions.inspect(folder).name, "inspect reads manifest and index");

        LinkedHashMap<String,String> a = new LinkedHashMap<>();
        a.put("a.txt", "one");
        a.put("b.txt", "two");
        LinkedHashMap<String,String> b = new LinkedHashMap<>();
        b.put("a.txt", "changed");
        b.put("c.txt", "three");
        List<Skills.Change> changes = Extensions.changedPaths(a, b);
        HashSet<String> got = new HashSet<>();
        for (Skills.Change c : changes) got.add(c.type + ":" + c.path);
        check(got.contains("changed:a.txt") && got.contains("removed:b.txt") && got.contains("added:c.txt"), "hash diff lists all changes");
        equal(a, Extensions.decodeHashes(Extensions.encodeHashes(a)), "hash map round trip");
    }

    static void settingsAndStore(File tmp) throws Exception {
        Extensions.Manifest m = Extensions.parse("{"
            + "\"name\":\"weather\",\"description\":\"Forecasts\",\"tools\":[" + tool("weather_forecast", "Forecast") + "],"
            + "\"settings\":["
            + "{\"key\":\"api_key\",\"label\":\"API key\",\"type\":\"secret\",\"required\":true},"
            + "{\"key\":\"units\",\"label\":\"Units\",\"type\":\"choice\",\"choices\":[\"metric\",\"imperial\"],\"default\":\"metric\"},"
            + "{\"key\":\"days\",\"label\":\"Days\",\"type\":\"number\",\"default\":3},"
            + "{\"key\":\"loud\",\"label\":\"Loud\",\"type\":\"switch\",\"default\":false},"
            + "{\"key\":\"note\",\"label\":\"Note\",\"type\":\"text\"}"
            + "]}");
        LinkedHashMap<String,String> raw = new LinkedHashMap<>();
        raw.put("api_key", "sk-secret");
        raw.put("units", "imperial");
        raw.put("days", " 2.50 ");
        raw.put("loud", "true");
        raw.put("note", "  hello  ");
        LinkedHashMap<String,String> normalized = Extensions.normalizeValues(m, raw);
        equal("sk-secret", normalized.get("api_key"), "secret value kept");
        equal("2.5", normalized.get("days"), "number normalized");
        equal("true", normalized.get("loud"), "switch normalized");
        equal("  hello  ", normalized.get("note"), "text kept");
        check(Extensions.missingRequired(m, new LinkedHashMap<String,String>()).contains("api_key"), "required secret missing");
        LinkedHashMap<String,String> effective = Extensions.effective(m, normalized);
        equal("metric", Extensions.effective(m, new LinkedHashMap<String,String>()).get("units"), "default fills effective value");
        equal("false", Extensions.effective(m, new LinkedHashMap<String,String>()).get("loud"), "switch defaults false");
        equal("{\"api_key\":\"sk-secret\",\"units\":\"imperial\",\"days\":2.5,\"loud\":true,\"note\":\"  hello  \"}",
            Extensions.settingsJson(m, normalized), "settings JSON uses typed values");
        check(refused(() -> Extensions.normalizeValues(m, Collections.singletonMap("days", "abc")), "bad number refused").contains("number"), "bad number message");
        check(refused(() -> Extensions.normalizeValues(m, Collections.singletonMap("units", "kelvin")), "bad choice refused").contains("choices"), "bad choice message");

        Bytes bytes = new Bytes();
        Secrets secrets = new Secrets();
        Store store = load(bytes, secrets);
        LinkedHashMap<String,String> stored = new LinkedHashMap<>(normalized);
        stored.put("secret2", "another");
        store.setExtensionSettings("weather", stored);
        check(!bytes.map.toString().contains("sk-secret") && !bytes.map.toString().contains("another"), "extension settings are encrypted");
        equal(stored, store.extensionSettings("weather"), "settings kept in memory");
        Store again = load(bytes, secrets);
        equal(stored, again.extensionSettings("weather"), "settings survive reload");
        again.setExtensionSettings("weather", new LinkedHashMap<String,String>());
        equal(0, again.extensionSettings("weather").size(), "empty settings clear values");
        Store third = load(bytes, secrets);
        equal(0, third.extensionSettings("weather").size(), "cleared settings persist");

        Extensions.SettingsSection one = new Extensions.SettingsSection("weather", Extensions.settingsJson(m, normalized));
        equal("{\"weather\":{\"api_key\":\"sk-secret\",\"units\":\"imperial\",\"days\":2.5,\"loud\":true,\"note\":\"  hello  \"}}",
            Extensions.settingsFileJson(Collections.singletonList(one)), "settings file JSON");
    }

    static void libraryLifecycle(File tmp) throws Exception {
        Bytes bytes = new Bytes();
        Secrets secrets = new Secrets();
        Store store = load(bytes, secrets);
        Store.Provider provider = store.addProvider("Custom", "https://api.example.com/v1", "k");
        Store.Profile profile = store.addProfile("Work", "", provider.id, "m", "medium", Grants.defaultGrants());
        ExtensionLibrary library = new ExtensionLibrary(store, tempDir(tmp, "ext-store"));

        File v1 = extension(tempDir(tmp, "src1"), "weather", "weather", "weather_forecast");
        write(new File(v1, "manifest.json"), manifest("weather", "Does weather", tool("weather_forecast", "Run weather_forecast"),
            "{\"key\":\"api_key\",\"label\":\"API key\",\"type\":\"secret\",\"required\":true}"));
        write(new File(v1, "lib/notes.txt"), "hello\n");
        ExtensionLibrary.Staged staged = library.stage(v1);
        equal("weather", staged.manifest.name, "staged manifest name");
        ExtensionLibrary.PendingSave save = library.planPending("", staged, "Forecasts");
        check(save.rejectionNotice.isEmpty(), "new extension has no rejection note");
        save.place();
        Store.Extension pending = save.commit();
        save.cleanUp();
        check(pending.pending() && !pending.approved(), "submission is pending");
        equal("weather", pending.pendingName, "pending name saved");
        equal(1, library.pending().size(), "pending list has extension");
        check(staged.claimed, "staged copy moved to store");
        check(refused(() -> library.submitPending(v1, "Again"), "duplicate pending refused").contains("already"), "duplicate pending message");

        Store.Extension approved = library.approvePending(pending.id, pending.pendingVersion);
        check(approved.approved() && !approved.pending(), "approval makes extension current");
        equal("weather", approved.name, "approved name");
        equal("v1", approved.currentVersion, "first version");
        check(approved.tools.contains("weather_forecast"), "approved tool saved");
        equal(0, library.pending().size(), "approved leaves pending list");
        check(library.approvedDir(approved.id).isDirectory(), "approved files copied");
        equal("hello\n", new String(Files.readAllBytes(new File(library.approvedDir(approved.id), "lib/notes.txt").toPath()), StandardCharsets.UTF_8),
            "exact files kept");

        // Picks and grants, selection with required setting missing then filled.
        store.setProfileExtensions(profile.id, Collections.singletonList(approved.id));
        check(profile.extensions.contains(approved.id), "profile picks extension");
        store.setGrants(profile.id, Collections.singletonMap("weather_forecast", Store.GRANT_ASK));
        store.addRule(profile.id, "weather_forecast", Collections.singletonMap("place", "\"home\""));
        ExtensionLibrary.Selection missing = library.selection(profile);
        equal(0, missing.extensions.size(), "required setting missing skips extension");
        check(!missing.notices.isEmpty() && missing.notices.get(0).contains("required setting"), "missing required setting notice");
        equal(Grants.ALLOW, Grants.check(profile, "weather_forecast", Grants.canonicalArgs(Collections.singletonMap("place", "home")), null).action,
            "gate sees extension tool grant and rule");
        equal(Grants.ASK, Grants.check(profile, "weather_forecast", Grants.canonicalArgs(Collections.singletonMap("place", "away")), null).action,
            "extension tool asks outside the rule");
        library.saveSettings("weather", Extensions.parse(new String(Files.readAllBytes(new File(library.approvedDir(approved.id), "manifest.json").toPath()), StandardCharsets.UTF_8)),
            Collections.singletonMap("api_key", "sk"));
        ExtensionLibrary.Selection sel = library.selection(profile);
        equal(1, sel.extensions.size(), "granted picked extension selected");
        equal(Collections.singletonList("weather_forecast"), sel.extensions.get(0).tools, "granted tools listed");
        check(sel.extensions.get(0).settingsJson.contains("\"api_key\":\"sk\""), "runtime settings JSON carries value");
        check(sel.toolNames.contains("weather_forecast"), "selection tool names returned");

        // Update adds a tool; existing grant and rule stay, new tool starts off.
        File v2 = extension(tempDir(tmp, "src2"), "weather", "weather", "weather_forecast");
        write(new File(v2, "manifest.json"), manifest("weather", "Forecasts v2",
            tool("weather_forecast", "Forecast") + "," + tool("weather_alert", "Alert"),
            "{\"key\":\"api_key\",\"label\":\"API key\",\"type\":\"secret\",\"required\":true}"));
        ExtensionLibrary.Staged updateStage = library.stage(v2);
        Store.Extension updatePending = library.submitPending(approved.id, updateStage, "Adds alerts");
        equal("v2", updatePending.pendingVersion, "update version");
        check(updatePending.approved() && updatePending.pending(), "update keeps approved version while pending");
        Store.Extension updated = library.approvePending(approved.id, updatePending.pendingVersion);
        equal("v2", updated.currentVersion, "update becomes current");
        equal("v1", updated.previousVersion, "old current becomes previous");
        equal(Store.GRANT_ASK, profile.grants.get("weather_forecast"), "existing grant survives update");
        equal(null, profile.grants.get("weather_alert"), "new tool starts off");
        equal(1, profile.rules.size(), "existing rule survives update");
        store.setGrants(profile.id, Collections.singletonMap("weather_alert", Store.GRANT_ALLOW));
        Store.Extension back = library.goBack(approved.id);
        equal("v1", back.currentVersion, "go back restores previous version");
        equal("v2", back.previousVersion, "old current becomes previous");
        equal(Store.GRANT_ASK, profile.grants.get("weather_forecast"), "grant of tool in previous version stays");
        equal(null, profile.grants.get("weather_alert"), "grant for tool only in newer version is pruned");
        check(!back.tools.contains("weather_alert") && back.tools.contains("weather_forecast"), "tools follow version");

        // Unpick prunes grants and rules; removing quarantines and clears picks everywhere.
        store.setProfileExtensions(profile.id, new ArrayList<String>());
        equal(null, profile.grants.get("weather_forecast"), "unpick removes extension tool grants");
        equal(0, profile.rules.size(), "unpick removes extension rules");
        store.setProfileExtensions(profile.id, Collections.singletonList(approved.id));
        store.setGrants(profile.id, Collections.singletonMap("weather_forecast", Store.GRANT_ASK));
        Quarantine quarantine = new Quarantine(new File(tmp, "quarantine"));
        Store.Extension removed = library.remove(approved.id, quarantine);
        equal("weather", removed.name, "removed extension returned");
        equal(0, store.extensions.size(), "extension record removed");
        check(profile.extensions.isEmpty() && profile.grants.get("weather_forecast") == null, "remove clears picks and grants");
        equal(1, quarantine.list().size(), "extension moved to quarantine");
        equal(Quarantine.KIND_EXTENSION, quarantine.list().get(0).kind, "quarantine kind extension");
        Store.Extension restored = library.restore(quarantine.list().get(0), quarantine);
        equal(approved.id, restored.id, "restored extension id");
        check(restored.approved(), "restored extension approved");
        equal("sk", store.extensionSettings("weather").get("api_key"), "settings survive remove and restore");
        check(profile.extensions.isEmpty(), "profile picks are not restored");

        // Rejection keeps record for the next submission's note.
        File bad = extension(tempDir(tmp, "bad-src"), "bad", "bad", "bad_tool");
        Store.Extension badPending = library.submitPending(bad, "Try bad");
        library.rejectPending(badPending.id, "Needs work");
        check(library.pending().isEmpty(), "rejected leaves pending list");
        check(library.rejected().size() == 1, "rejected extension recorded");
        File bad2 = extension(tempDir(tmp, "bad-src2"), "bad", "bad", "bad_tool");
        ExtensionLibrary.Staged badStaged = library.stage(bad2);
        ExtensionLibrary.PendingSave badPlan = library.planPending("", badStaged, "Try again");
        check(badPlan.rejectionNotice.contains("Needs work"), "rejection note delivered");
        badPlan.place();
        badPlan.commit();
        badPlan.cleanUp();

        // Name and tool conflicts and readability checks.
        File clashName = extension(tempDir(tmp, "clash-name"), "bad", "bad", "other_tool");
        check(refused(() -> library.submitPending(clashName, "x"), "name clash refused").contains("already"), "name clash message");
        File clashTool = extension(tempDir(tmp, "clash-tool"), "other", "other", "bad_tool");
        check(refused(() -> library.submitPending(clashTool, "x"), "tool clash refused").contains("bad_tool"), "tool clash message");
        File binary = extension(tempDir(tmp, "binary"), "bin", "bin", "bin_tool");
        write(new File(binary, "blob.bin"), "x\0y");
        check(Extensions.submissionProblem(binary).contains("blob.bin"), "binary extension file named");
        write(new File(binary, "blob.bin"), "ok");
        File tooBig = extension(tempDir(tmp, "toobig"), "big", "big", "big_tool");
        write(new File(tooBig, "big.txt"), new String(new char[Skills.PREVIEW_LIMIT + 1]).replace('\0', 'x'));
        check(Extensions.submissionProblem(tooBig).contains("big.txt"), "oversize extension file named");

        // Last test record persists and compares file hashes.
        LinkedHashMap<String,String> hashes = Extensions.fileHashes(library.approvedDir(restored.id));
        store.saveExtensionTest("weather", hashes, "digest", true, "Loaded and registered 1 tool.", 1234);
        Store reloaded = load(bytes, secrets);
        Store.ExtensionTest test = reloaded.extensionTest("weather");
        check(test != null && test.passed && test.time == 1234 && test.files.equals(hashes), "test record survives reload");

        File draftPkg = extension(tempDir(tmp, "pkg-src"), "pkg", "pkg", "pkg_tool");
        write(new File(draftPkg, "package.json"), "{\"dependencies\":{\"left-pad\":\"1.0.0\"}}");
        check(Extensions.submissionProblem(draftPkg).contains("package.json"), "package.json dependencies refused");
        write(new File(draftPkg, "package.json"), "{\"dependencies\":{}}");
        check(Extensions.submissionProblem(draftPkg) == null, "package.json without dependencies accepted");
        write(new File(draftPkg, "node_modules/foo/index.js"), "module.exports = 1;");
        check(Extensions.submissionProblem(draftPkg).contains("node_modules"), "node_modules refused");

        LinkedHashMap<String,Skills.PreviewText> previewMap = Extensions.filePreviews(library.approvedDir(restored.id));
        List<Skills.FilePreview> draftPreviews = Extensions.draftPreviews(
            Extensions.changedPaths(Collections.<String,String>emptyMap(), hashes), previewMap);
        boolean showedContent = false;
        for (Skills.FilePreview preview : draftPreviews)
            if ("index.js".equals(preview.path) && preview.newText != null && preview.newText.shown
                && preview.newText.text.contains("export default")) showedContent = true;
        check(showedContent, "draft test previews include readable file contents");

        // Per-session copies and entries JSON.
        store.setProfileExtensions(profile.id, Collections.singletonList(restored.id));
        store.setGrants(profile.id, Collections.singletonMap("weather_forecast", Store.GRANT_ASK));
        ExtensionLibrary.Selection selection = library.selection(profile);
        ExtensionCopies copies = ExtensionCopies.make(selection.extensions, tempDir(tmp, "session-ext"));
        equal(1, copies.copied.size(), "extension copied for session");
        String entries = copies.entriesJson();
        check(entries.contains("\"weather\"") && entries.contains("weather_forecast"), "entries JSON carries extension and tools");
        check(entries.contains("index.js"), "entries JSON points to copied entry");
        copies.delete();
        check(!copies.dir.exists(), "copies deleted");
    }

    static void settingsIsolationAndIntegrity(File tmp) throws Exception {
        Bytes bytes = new Bytes();
        Secrets secrets = new Secrets();
        Store store = load(bytes, secrets);
        Store.Provider provider = store.addProvider("Custom", "https://api.example.com/v1", "k");
        Store.Profile profile = store.addProfile("Work", "", provider.id, "m", "medium", Grants.defaultGrants());
        ExtensionLibrary library = new ExtensionLibrary(store, tempDir(tmp, "iso-store"));
        File v1 = extension(tempDir(tmp, "iso-v1"), "weather", "weather", "weather_forecast");
        write(new File(v1, "manifest.json"), manifest("weather", "Does weather", tool("weather_forecast", "Run weather_forecast"),
            "{\"key\":\"api_key\",\"label\":\"API key\",\"type\":\"secret\",\"required\":true}"));
        write(new File(v1, "index.js"), "export default function (pi) {}\n");
        ExtensionLibrary.Staged staged = library.stage(v1);
        ExtensionLibrary.PendingSave save = library.planPending("", staged, "First");
        save.place();
        Store.Extension pending = save.commit();
        save.cleanUp();
        LinkedHashMap<String,String> firstValues = new LinkedHashMap<>();
        firstValues.put("api_key", "live-key");
        Store.Extension approved = library.approvePending(pending.id, pending.pendingVersion, firstValues);
        String v1Digest = approved.digest;
        equal("live-key", store.extensionSettings("weather").get("api_key"), "approval saves submitted settings");
        check(v1Digest != null && !v1Digest.isEmpty(), "approval records content digest");
        store.setProfileExtensions(profile.id, Collections.singletonList(approved.id));
        store.setGrants(profile.id, Collections.singletonMap("weather_forecast", Store.GRANT_ASK));
        equal(1, library.selection(profile).extensions.size(), "approved tree verifies for selection");

        LinkedHashMap<String,String> hashes = Extensions.fileHashes(library.approvedDir(approved.id));
        LinkedHashMap<String,String> testValues = new LinkedHashMap<>();
        testValues.put("api_key", "draft-secret");
        store.saveExtensionTest("weather", hashes, "digest", true, "Loaded.", testValues, 5000);
        check(!bytes.map.toString().contains("draft-secret"), "draft test values are encrypted");
        equal("live-key", store.extensionSettings("weather").get("api_key"), "test values do not change live settings");
        Store reloaded = load(bytes, secrets);
        equal(testValues, reloaded.extensionTest("weather").values, "draft test values survive reload");
        equal(v1Digest, reloaded.findExtension(approved.id).digest, "approved digest survives reload");
        Extensions.Manifest m1 = Extensions.inspect(library.approvedDir(approved.id));
        equal("", Extensions.formValues(m1, Collections.<String,String>emptyMap()).get("api_key"),
            "draft form defaults never prefill stored secrets");

        File approvedIndex = new File(library.approvedDir(approved.id), "index.js");
        String originalIndex = new String(Files.readAllBytes(approvedIndex.toPath()), StandardCharsets.UTF_8);
        write(approvedIndex, "export default function (pi) { /* tampered */ }\n");
        ExtensionLibrary.Selection tampered = library.selection(profile);
        equal(0, tampered.extensions.size(), "changed approved files are refused");
        check(!tampered.notices.isEmpty() && tampered.notices.get(0).contains("failed to load"), "tamper gives load notice");
        write(approvedIndex, originalIndex);
        equal(1, library.selection(profile).extensions.size(), "restored approved files verify again");
        ExtensionLibrary.Selection beforeCopy = library.selection(profile);
        write(approvedIndex, "export default function (pi) { /* raced */ }\n");
        ExtensionCopies tamperedCopies = ExtensionCopies.make(beforeCopy.extensions, tempDir(tmp, "iso-tampered-copies"));
        equal(0, tamperedCopies.copied.size(), "copying changed approved files is refused");
        check(!tamperedCopies.notices.isEmpty(), "changed copy gives load notice");
        write(approvedIndex, originalIndex);

        // Update drops api_key and adds token; approval keeps the old key for go back.
        File v2 = extension(tempDir(tmp, "iso-v2"), "weather", "weather", "weather_forecast");
        write(new File(v2, "manifest.json"), manifest("weather", "Does weather v2",
            tool("weather_forecast", "Run weather_forecast"),
            "{\"key\":\"token\",\"label\":\"Token\",\"type\":\"secret\",\"required\":true}"));
        write(new File(v2, "index.js"), "export default function (pi) { /* v2 */ }\n");
        ExtensionLibrary.Staged staged2 = library.stage(v2);
        ExtensionLibrary.PendingSave save2 = library.planPending(approved.id, staged2, "Second");
        save2.place();
        Store.Extension pending2 = save2.commit();
        save2.cleanUp();
        LinkedHashMap<String,String> secondValues = new LinkedHashMap<>();
        secondValues.put("token", "tok");
        Store.Extension updated = library.approvePending(approved.id, pending2.pendingVersion, secondValues);
        String v2Digest = updated.digest;
        equal("live-key", store.extensionSettings("weather").get("api_key"), "update keeps dropped key for previous version");
        equal("tok", store.extensionSettings("weather").get("token"), "update saves newly added setting");
        Extensions.Manifest m2 = Extensions.inspect(library.approvedDir(approved.id));
        library.saveSettings("weather", m2, Collections.singletonMap("token", "tok2"));
        equal("live-key", store.extensionSettings("weather").get("api_key"),
            "settings screen keeps dropped key for previous version");
        equal("tok2", store.extensionSettings("weather").get("token"), "settings screen updates current key");
        check(v2Digest != null && !v2Digest.equals(v1Digest), "update records new digest");
        equal(v1Digest, updated.previousDigest, "update keeps previous digest");
        check(store.extensionTest("weather") == null, "approval clears stored draft test values");
        Store.Extension back = library.goBack(approved.id);
        equal(v1Digest, back.digest, "go back restores previous digest");
        equal(v2Digest, back.previousDigest, "go back keeps newer digest for returning");
        equal(1, library.selection(profile).extensions.size(), "rolled-back tree verifies");
        equal("live-key", store.extensionSettings("weather").get("api_key"), "rolled-back version keeps its setting");

        store.saveExtensionTest("weather", hashes, "digest", true, "Loaded.", testValues, 6000);
        Quarantine quarantine = new Quarantine(new File(tmp, "iso-quarantine"));
        library.remove(approved.id, quarantine);
        check(store.extensionTest("weather") == null, "removal clears stored draft test values");

        // A new extension reusing a removed name starts with no old secrets.
        File fresh = extension(tempDir(tmp, "iso-fresh"), "weather", "weather", "weather_forecast");
        write(new File(fresh, "manifest.json"), manifest("weather", "Fresh weather",
            tool("weather_forecast", "Run weather_forecast"),
            "{\"key\":\"fresh\",\"label\":\"Fresh\",\"type\":\"secret\",\"required\":true}"));
        write(new File(fresh, "index.js"), "export default function (pi) { /* fresh */ }\n");
        ExtensionLibrary.Staged staged3 = library.stage(fresh);
        ExtensionLibrary.PendingSave save3 = library.planPending("", staged3, "Fresh");
        save3.place();
        Store.Extension pending3 = save3.commit();
        save3.cleanUp();
        LinkedHashMap<String,String> freshValues = new LinkedHashMap<>();
        freshValues.put("fresh", "new-secret");
        library.approvePending(pending3.id, pending3.pendingVersion, freshValues);
        LinkedHashMap<String,String> freshLive = store.extensionSettings("weather");
        equal("new-secret", freshLive.get("fresh"), "new extension saves its own setting");
        check(!freshLive.containsKey("api_key") && !freshLive.containsKey("token"),
            "new extension does not inherit removed same-name secrets");

        File rejected = extension(tempDir(tmp, "iso-rejected"), "bad", "bad", "bad_tool");
        ExtensionLibrary.Staged stagedBad = library.stage(rejected);
        ExtensionLibrary.PendingSave saveBad = library.planPending("", stagedBad, "Bad");
        saveBad.place();
        Store.Extension pendingBad = saveBad.commit();
        saveBad.cleanUp();
        store.saveExtensionTest("bad", Collections.<String,String>emptyMap(), "digest", true, "ok",
            Collections.singletonMap("x", "secret"), 7000);
        library.rejectPending(pendingBad.id, "Not wanted");
        check(store.extensionTest("bad") == null, "rejection clears stored draft test values");

        File emptySrc = extension(tempDir(tmp, "iso-empty"), "empty", "empty", "empty_tool");
        write(new File(emptySrc, "manifest.json"), manifest("empty", "Empty settings",
            tool("empty_tool", "Run empty_tool"),
            "{\"key\":\"api_key\",\"label\":\"API key\",\"type\":\"secret\",\"required\":true}"));
        write(new File(emptySrc, "index.js"), "export default function (pi) {}\n");
        ExtensionLibrary.Staged stagedEmpty = library.stage(emptySrc);
        ExtensionLibrary.PendingSave saveEmpty = library.planPending("", stagedEmpty, "Empty");
        saveEmpty.place();
        Store.Extension pendingEmpty = saveEmpty.commit();
        saveEmpty.cleanUp();
        Store.Extension emptyApproved = library.approvePending(pendingEmpty.id, pendingEmpty.pendingVersion,
            Collections.<String,String>emptyMap());
        check(store.extensionSettings("empty").isEmpty(), "approval with empty settings keeps no map entry");
        Extensions.Manifest emptyManifest = Extensions.inspect(library.approvedDir(emptyApproved.id));
        library.saveSettings("empty", emptyManifest, Collections.singletonMap("api_key", "later"));
        Store reloadedEmpty = load(bytes, secrets);
        equal("later", reloadedEmpty.extensionSettings("empty").get("api_key"),
            "settings entered after empty approval survive reload");
        store.setExtensionSettings("empty", Collections.<String,String>emptyMap());
        store.setExtensionSettings("empty", Collections.singletonMap("api_key", "later2"));
        Store reloadedAgain = load(bytes, secrets);
        equal("later2", reloadedAgain.extensionSettings("empty").get("api_key"),
            "settings cleared then re-entered survive reload");
    }

    static void builderToolsAndProposals(File tmp) throws Exception {
        check(Arrays.asList(Builder.TOOLS).contains(Builder.TEST_EXTENSION), "Builder exposes test_extension");
        check(Arrays.asList(Builder.TOOLS).contains(Builder.SUBMIT_EXTENSION), "Builder exposes submit_extension");
        File workspace = tempDir(tmp, "builder-ws"), home = tempDir(tmp, "builder-home"), outside = tempDir(tmp, "outside");
        File draft = extension(workspace, "draft", "weather", "weather_forecast");
        BuilderTools.Request testReq = BuilderTools.parse(
            "{\"tool\":\"test_extension\",\"params\":{\"path\":\"draft\"}}", workspace.getCanonicalPath(), home.getCanonicalPath());
        equal(Builder.TEST_EXTENSION, testReq.tool, "test_extension parsed");
        equal(draft.getCanonicalPath(), testReq.folder.getCanonicalPath(), "test folder resolved");
        BuilderTools.Request submitReq = BuilderTools.parse(
            "{\"tool\":\"submit_extension\",\"params\":{\"path\":\"draft\",\"reason\":\"Forecasts\"}}",
            workspace.getCanonicalPath(), home.getCanonicalPath());
        equal(Builder.SUBMIT_EXTENSION, submitReq.tool, "submit_extension parsed");
        equal("Forecasts", submitReq.reason, "submit extension reason");
        refused(() -> BuilderTools.parse("{\"tool\":\"submit_extension\",\"params\":{\"path\":\"draft\"}}",
            workspace.getCanonicalPath(), home.getCanonicalPath()), "submit_extension without reason refused");
        refused(() -> BuilderTools.parse("{\"tool\":\"test_extension\",\"params\":{\"path\":\"../outside\"}}",
            workspace.getCanonicalPath(), home.getCanonicalPath()), "outside extension folder refused");

        Bytes bytes = new Bytes();
        Store store = load(bytes);
        Store.Provider provider = store.addProvider("Custom", "https://api.example.com/v1", "k");
        Store.Profile work = store.addProfile("Work", "", provider.id, "m", "medium", Grants.defaultGrants());
        ExtensionLibrary library = new ExtensionLibrary(store, tempDir(tmp, "proposal-store"));
        File src = extension(tempDir(tmp, "prop-src"), "weather", "weather", "weather_forecast");
        Store.Extension ext = library.submitPending(src, "Forecasts");
        ext = library.approvePending(ext.id, ext.pendingVersion);

        Proposals.Proposal good = Proposals.create(store, "Use weather", Arrays.<Object>asList(
            change("pick_extension", "profile", "Work", "extension", "weather"),
            change("set_grant", "profile", "Work", "tool", "weather_forecast", "level", "ask"),
            change("add_rule", "profile", "Work", "tool", "weather_forecast", "args", map("place", "home"))
        ));
        equal(3, good.changes.size(), "extension proposal accepted");
        check(good.changes.get(1).dependsOn.contains(0), "extension grant depends on its pick");
        check(good.changes.get(2).dependsOn.contains(0) && good.changes.get(2).dependsOn.contains(1),
            "extension rule depends on its pick and grant");
        check(Proposals.effectiveSelection(good,
            new LinkedHashSet<>(Arrays.asList(1, 2))).isEmpty(),
            "unpicked extension drops dependent grants and rules");
        refused(() -> Proposals.create(store, "No pick", Arrays.<Object>asList(
            change("set_grant", "profile", "Work", "tool", "weather_forecast", "level", "ask")
        )), "extension grant without pick refused").contains("extension");
        refused(() -> Proposals.create(store, "Conflict", Arrays.<Object>asList(
            change("pick_extension", "profile", "Work", "extension", "weather"),
            change("unpick_extension", "profile", "Work", "extension", "weather")
        )), "pick and unpick extension refused");
        check(Proposals.describe(good.changes.get(0), store).contains("weather"), "extension pick described");
        Proposals.Proposal remove = Proposals.create(store, "Remove weather", Arrays.<Object>asList(
            change("remove_extension", "extension", "weather")
        ));
        check(Proposals.risk(remove.changes.get(0), store) != null, "removing extension is risky");
        Quarantine quarantine = new Quarantine(new File(tmp, "prop-quarantine"));
        Proposals.Result applied = Proposals.apply(store, null, library, quarantine, good,
            new LinkedHashSet<>(Arrays.asList(0, 1, 2)), (s, p) -> s.removeProfile(p.id));
        check(work.extensions.contains(ext.id) && Store.GRANT_ASK.equals(work.grants.get("weather_forecast"))
            && work.rules.size() == 1, "extension proposal applied");
        equal(Collections.singletonList(ext.id), Proposals.removedExtensionIds(remove, Collections.singleton(0)),
            "removed extension ids listed");
        Proposals.Result removed = Proposals.apply(store, null, library, quarantine, remove,
            Collections.singleton(0), (s, p) -> s.removeProfile(p.id));
        check(removed.removedExtensions.contains(ext.id) && store.findExtension(ext.id) == null
            && work.extensions.isEmpty() && work.grants.get("weather_forecast") == null, "extension removal applied");
    }

    static LinkedHashMap<String,Object> map(Object... pairs) {
        LinkedHashMap<String,Object> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) out.put((String) pairs[i], pairs[i + 1]);
        return out;
    }
    static LinkedHashMap<String,Object> change(String type, Object... pairs) {
        LinkedHashMap<String,Object> out = map("type", type);
        for (int i = 0; i < pairs.length; i += 2) out.put((String) pairs[i], pairs[i + 1]);
        return out;
    }

    static void statusAndEncoding() {
        String payload = "[{\"name\":\"weather\",\"ok\":false,\"error\":\"bad import\",\"registered\":[],\"missing\":[]},"
            + "{\"name\":\"notes\",\"ok\":true,\"error\":\"\",\"registered\":[\"notes_add\"],\"missing\":[\"notes_list\"]}]";
        List<Extensions.Status> list = Extensions.parseStatus(payload);
        equal(2, list.size(), "status list parsed");
        check(!list.get(0).ok && list.get(0).error.contains("bad"), "failed status parsed");
        check(list.get(1).ok && list.get(1).missing.contains("notes_list"), "missing listed tools parsed");
        equal(payload, Extensions.statusPayload(Extensions.STATUS_PREFIX + payload), "status payload prefix stripped");
        check(Extensions.failedNotice(list.get(0)).contains("weather") && Extensions.failedNotice(list.get(0)).contains("bad import"),
            "failed notice names extension and reason");
        String entry = Extensions.engineEntryJson("weather", "/tmp/x/index.js",
            Collections.singletonList(new Extensions.Tool("weather_forecast", "Forecast")));
        check(entry.contains("\"name\":\"weather\"") && entry.contains("weather_forecast") && entry.contains("index.js"),
            "engine entry JSON");
    }
}
