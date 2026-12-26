package nl.fiechtor.agent;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class McpTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }
    interface Action { void run() throws Exception; }
    static String refused(Action action, String message) {
        try { action.run(); }
        catch (Exception e) { checks++; return String.valueOf(e.getMessage()); }
        throw new AssertionError(message);
    }

    static final class Bytes implements Store.Bytes {
        final HashMap<String,String> map = new HashMap<>();
        public String get(String key, String def) { return map.containsKey(key) ? map.get(key) : def; }
        public void commit(Map<String,String> puts, Set<String> removals) {
            for (String k : removals) map.remove(k);
            map.putAll(puts);
        }
    }
    static final class Secrets implements Store.Secrets {
        boolean broken;
        public String[] encrypt(String value) { return new String[]{"iv", new StringBuilder(value).reverse().toString()}; }
        public String decrypt(String iv, String data) throws Exception {
            if (broken) throw new Exception("no key");
            return new StringBuilder(data).reverse().toString();
        }
    }

    static Map<String,String> headers(String... pairs) {
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) out.put(pairs[i], pairs[i + 1]);
        return out;
    }
    static List<McpServers.Tool> tools(String... names) {
        ArrayList<McpServers.Tool> out = new ArrayList<>();
        for (String n : names) out.add(new McpServers.Tool(n, "Does " + n));
        return out;
    }
    static Store load(Bytes bytes, Secrets secrets) { return Store.load(bytes, secrets, null); }

    public static void main(String[] args) throws Exception {
        addressRule();
        names();
        headerLines();
        paste();
        setupFiles();
        storeGrants();
        upgrade();
        storedOtherHeader();
        movedServer();
        restoredDropsStale();
        renamedByRefresh();
        shownText();
        problems();
        client();
        System.out.println("McpTest: " + checks + " checks passed.");
    }

    static void addressRule() {
        for (String ok : new String[]{"https://example.com/mcp", "https://8.8.8.8/mcp", "http://10.0.0.5:8123/api/mcp",
                "http://172.16.0.1/", "http://172.31.255.254/", "http://192.168.1.2:80/mcp", "http://100.64.0.1/",
                "http://100.127.3.4:8123/", "http://[fd7a:115c:a1e0::1]:8123/mcp", "HTTP://10.1.1.1/mcp"})
            equal(ok, McpServers.checkUrl(ok), "accepted " + ok);
        for (String bad : new String[]{"http://example.com/mcp", "http://homeassistant.local:8123/", "http://8.8.8.8/",
                "http://172.32.0.1/", "http://100.128.0.1/", "http://127.0.0.1/", "http://localhost/", "http://169.254.1.1/",
                "http://010.0.0.1/", "http://10.0.0.256/", "http://10.0.1/", "http://2130706433/", "http://[::1]/",
                "http://[fe80::1]/", "http://[2001:db8::1]/", "http://[::ffff:10.0.0.1]/", "http://10.0.0.1@example.com/",
                "https://user:pw@example.com/", "https://example.com/mcp#x",
                "https://example.com/mcp?token=abc", "https://example.com/mcp?", "http://10.0.0.1/mcp?key=1", "ftp://10.0.0.1/", "example.com/mcp", ""})
            refused(() -> McpServers.checkUrl(bad), "refused " + bad);
    }

    static void names() {
        McpServers.Server clash = new McpServers.Server("1", "s", "https://a");
        String hashed = "a_b_" + McpServers.sha256("s\0a-b").substring(0, 8);
        clash.tools.addAll(tools(hashed, "a-b", "a_b", "other"));
        Map<String,String> clashing = McpServers.engineNames(clash);
        check(!clashing.containsKey(hashed) && !clashing.containsKey("a-b"), "a hashed name already taken grants neither tool");
        equal(new HashSet<>(clashing.values()).size(), clashing.size(), "no two tools share a name");
        check(clashing.containsKey("a_b") && clashing.containsKey("other"), "the rest stay");

        equal("home-assistant", McpServers.checkName(" home-assistant "), "name trimmed");
        for (String bad : new String[]{"", "a b", "a__b", "a-_b", "_a", "a-", "x".repeat(33), "é"})
            refused(() -> McpServers.checkName(bad), "refused name " + bad);
        equal("Home-Assistant", McpServers.cleanName("Home  Assistant!"), "pasted name cleaned");
        equal("server", McpServers.cleanName("--"), "empty pasted name");

        McpServers.Server s = new McpServers.Server("1", "home-assistant", "https://a");
        String longName = "a_very_long_tool_name_that_goes_on_and_on_past_the_limit_of_providers";
        s.tools.addAll(tools("HassTurnOn", "get.state", "a-b", "a_b", longName));
        Map<String,String> names = McpServers.engineNames(s);
        equal("mcp__home_assistant__HassTurnOn", names.get("HassTurnOn"), "engine name");
        equal("mcp__home_assistant__get_state", names.get("get.state"), "other characters become _");
        // The hashes follow the engine: sha256(server + NUL + tool), first 8 hex digits.
        equal("mcp__home_assistant__a_b_" + McpServers.sha256("home-assistant\0a-b").substring(0, 8), names.get("a-b"), "colliding name gets a hash");
        equal("mcp__home_assistant__a_b_" + McpServers.sha256("home-assistant\0a_b").substring(0, 8), names.get("a_b"), "both colliding names get one");
        equal(64, names.get(longName).length(), "long name is cut to 64");
        check(names.get(longName).endsWith("_" + McpServers.sha256("home-assistant\0" + longName).substring(0, 8)), "long name ends in its hash");
    }

    static void headerLines() {
        Map<String,String> stored = headers("Authorization", "Bearer old");
        equal(stored, McpServers.parseHeaders("\n Authorization : " + McpServers.KEPT + " \n", stored), "kept value");
        equal(headers("authorization", "Basic a:b"), McpServers.parseHeaders("authorization: Basic a:b", null), "any case");
        String duplicate = refused(() -> McpServers.checkHeaders(headers("Authorization", "a", "authorization", "b")),
            "case-variant duplicate refused");
        check(duplicate.contains("twice"), "says the header is there twice: " + duplicate);
        for (String other : new String[]{"X-Api-Key: k", "Cookie: a=b", "Authorization: a\nX-Key: b", "Proxy-Authorization: x"})
            check(refused(() -> McpServers.parseHeaders(other, null), "only Authorization: " + other).contains("redirects"), "says why");
        refused(() -> McpServers.parseHeaders("Other: " + McpServers.KEPT, stored), "kept value needs a stored one");
        refused(() -> McpServers.parseHeaders("Authorization: " + McpServers.KEPT, null), "nothing stored");
        refused(() -> McpServers.parseHeaders("no colon", null), "needs a colon");
        refused(() -> McpServers.parseHeaders("Authorization: 1\nauthorization: 2", null), "twice");
        String message = refused(() -> McpServers.parseHeaders("Authorization: sécret", null), "non-ASCII value");
        check(!message.contains("sécret"), "the value is not echoed");
    }

    static void paste() {
        McpServers.Pasted p = McpServers.parsePaste("{\"mcpServers\":{"
            + "\"Home Assistant\":{\"type\":\"http\",\"url\":\"http://192.168.1.2:8123/api/mcp/assist\",\"headers\":{\"Authorization\":\"Bearer tok\"}},"
            + "\"files\":{\"command\":\"npx\",\"args\":[]},"
            + "\"old\":{\"type\":\"sse\",\"url\":\"https://a/sse\"},"
            + "\"signin\":{\"url\":\"https://a/mcp\",\"oauth\":{}},"
            + "\"var\":{\"url\":\"https://a/mcp\",\"headers\":{\"Authorization\":\"Bearer ${TOKEN}\"}},"
            + "\"cmd\":{\"url\":\"https://a/mcp\",\"headers\":{\"Authorization\":\"!cat secret\"}},"
            + "\"plain\":{\"url\":\"http://example.com/mcp\"},"
            + "\"keyed\":{\"url\":\"https://a/mcp\",\"headers\":{\"Authorization\":\"Bearer t\",\"X-Api-Key\":\"secret\"}},"
            + "\"open\":{\"url\":\"https://example.com/mcp\"}}}");
        equal(2, p.servers.size(), "two usable servers");
        equal("Home-Assistant", p.servers.get(0).name, "name made usable");
        equal("Bearer tok", p.servers.get(0).headers.get("Authorization"), "header kept");
        equal("open", p.servers.get(1).name, "server without headers");
        equal(7, p.skipped.size(), "the rest are reported: " + p.skipped);
        for (String line : p.skipped) check(!line.contains("secret") && !line.contains("TOKEN"), "no values in " + line);
        check(p.skipped.toString().contains("keyed: Only the Authorization header"), "another header is refused with the reason");
        McpServers.Pasted duplicate = McpServers.parsePaste("{\"mcpServers\":{\"d\":{\"url\":\"https://a/mcp\",\"headers\":{\"Authorization\":\"Bearer a\",\"authorization\":\"Bearer b\"}}}}");
        equal(0, duplicate.servers.size(), "case-variant duplicate Authorization is refused");
        check(duplicate.skipped.get(0).contains("twice"), "paste says the header is there twice: " + duplicate.skipped);
        refused(() -> McpServers.parsePaste("{\"servers\":{}}"), "needs mcpServers");
        refused(() -> McpServers.parsePaste("not json"), "needs JSON");
    }

    static void setupFiles() {
        McpServers.Server a = new McpServers.Server("id-a", "ha", "http://10.0.0.2/mcp");
        a.headers.put("Authorization", "Bearer secret-token");
        a.tools.addAll(tools("on", "off"));
        McpServers.Server idle = new McpServers.Server("id-b", "idle", "https://b/mcp");
        idle.tools.addAll(tools("x"));
        McpServers.Setup setup = McpServers.setup(Arrays.asList(a, idle), Arrays.asList("read", "mcp__ha__on"));
        check(!setup.json.contains("secret-token"), "no token in mcp.json");
        Map<?,?> root = Json.object(setup.json);
        equal(Boolean.FALSE, root.get("autoEnableCodemode"), "codemode stays off");
        Map<?,?> servers = (Map<?,?>) root.get("mcpServers");
        equal(Collections.singleton("ha"), servers.keySet(), "only a server with a granted tool is connected");
        Map<?,?> entry = (Map<?,?>) servers.get("ha");
        equal("hidden", entry.get("exposure"), "ungranted tools are hidden");
        equal(Collections.singletonMap("on", "direct"), entry.get("toolExposure"), "granted tools are direct");
        String variable = setup.env.keySet().iterator().next();
        equal("${" + variable + "}", ((Map<?,?>) entry.get("headers")).get("Authorization"), "header refers to the environment");
        equal("Bearer secret-token", setup.env.get(variable), "value is in the environment");

        a.url = "http://10.0.0.3/mcp";
        McpServers.Setup moved = McpServers.setup(Arrays.asList(a), Arrays.asList("mcp__ha__on"));
        check(!moved.env.containsKey(variable), "another URL uses another variable");
        equal(Collections.singleton("id-a"), moved.servers, "the session knows which servers it uses");

        equal(null, McpServers.setup(Arrays.asList(a), Arrays.asList("read")).json, "no granted MCP tool, no MCP");
        a.url = "http://example.com/mcp";
        McpServers.Setup bad = McpServers.setup(Arrays.asList(a), Arrays.asList("mcp__ha__on"));
        check(bad.json == null && bad.env.isEmpty() && bad.notices.size() == 1 && bad.notices.get(0).contains("ha"),
            "a stored address outside the rule is not used and is named");
        check(bad.servers.isEmpty(), "a skipped server is not recorded as used by the session");
        a.url = "http://10.0.0.2/mcp";
        a.keyError = true;
        equal(1, McpServers.setup(Arrays.asList(a), Arrays.asList("mcp__ha__on")).notices.size(), "unreadable token is reported");

        equal(Arrays.asList("--tools", "read,mcp__ha__on"), EngineFiles.toolArgs(Arrays.asList("read", "mcp__ha__on"), true), "MCP flags");
    }

    static void storeGrants() throws Exception {
        Bytes bytes = new Bytes();
        Secrets secrets = new Secrets();
        Store store = load(bytes, secrets);
        Store.Provider provider = store.addProvider("Custom", "https://api.example.com/v1", "k");
        Store.Profile profile = store.addProfile("P", "", provider.id, "m", "medium", Grants.defaultGrants());
        McpServers.Server ha = store.addServer("ha", "http://10.0.0.2/mcp", headers("Authorization", "Bearer t0ken"));
        check(!bytes.map.toString().contains("t0ken"), "token is not stored in the clear");
        refused(() -> store.addServer("HA", "https://a/mcp", headers()), "names are unique");
        refused(() -> store.addServer("x", "http://example.com/", headers()), "address rule on save");

        store.setServerTools(ha.id, tools("on", "off"));
        store.setProfileServers(profile.id, Arrays.asList(ha.id));
        equal(null, profile.grants.get("mcp__ha__on"), "tools are off until granted");
        equal(Grants.BLOCK, Grants.check(profile, "mcp__ha__on", null, null).action, "ungranted MCP call blocked");
        store.setGrants(profile.id, headers("mcp__ha__on", Store.GRANT_ASK, "mcp__ha__off", Store.GRANT_ALLOW, "mcp__ha__gone", "ask"));
        equal(null, profile.grants.get("mcp__ha__gone"), "no grant for a tool the server does not list");
        store.addRule(profile.id, "mcp__ha__on", headers("name", "\"lamp\""));
        check(Grants.grantedTools(profile).containsAll(Arrays.asList("read", "mcp__ha__on", "mcp__ha__off")), "MCP tools go to --tools");
        equal(Grants.ASK, Grants.check(profile, "mcp__ha__on", headers("name", "\"door\""), null).action, "Ask asks");
        equal(Grants.ALLOW, Grants.check(profile, "mcp__ha__on", headers("name", "\"lamp\""), null).action, "rule lets it through");

        Store again = load(bytes, secrets);
        Store.Profile reloaded = again.findProfile(profile.id);
        equal("Bearer t0ken", again.findServer(ha.id).headers.get("Authorization"), "header survives a restart");
        equal(2, again.findServer(ha.id).tools.size(), "tool list survives");
        equal(1, again.serversFor(reloaded).size(), "pick survives");
        equal(Store.GRANT_ASK, reloaded.grants.get("mcp__ha__on"), "grant survives");
        equal(1, reloaded.rules.size(), "rule survives");

        equal(Arrays.asList(), store.setServerTools(ha.id, tools("on", "off", "new")), "nothing lost when a tool appears");
        equal(null, profile.grants.get("mcp__ha__new"), "a new tool is off");
        equal(Arrays.asList(profile.id), store.setServerTools(ha.id, tools("on", "new")), "a dropped tool reports the profile");
        equal(null, profile.grants.get("mcp__ha__off"), "its grant is gone");
        store.setServerTools(ha.id, tools("on", "off"));
        equal(null, profile.grants.get("mcp__ha__off"), "and stays off when it comes back");

        store.updateServer(ha.id, "house", "http://10.0.0.2/mcp", ha.headers);
        equal(Store.GRANT_ASK, profile.grants.get("mcp__house__on"), "grant follows a rename");
        equal(null, profile.grants.get("mcp__ha__on"), "old name is gone");
        equal("mcp__house__on", profile.rules.get(0).tool, "rule follows a rename");

        // A deleted profile keeps its picks and grants until the server is gone.
        store.removeProfile(profile.id);
        Store.Profile back = store.restoreProfile(profile.id, "P", "", provider.id, "m", "medium");
        equal(1, store.serversFor(back).size(), "restored profile keeps its pick");
        equal(Store.GRANT_ASK, back.grants.get("mcp__house__on"), "and its grant");
        store.removeProfile(profile.id);
        store.removeServer(ha.id);
        McpServers.Server twin = store.addServer("house", "https://elsewhere/mcp", headers());
        store.setServerTools(twin.id, tools("on"));
        Store.Profile later = store.restoreProfile(profile.id, "P", "", provider.id, "m", "medium");
        equal(0, store.serversFor(later).size(), "a deleted server is not picked again");
        equal(null, later.grants.get("mcp__house__on"), "a new server of the same name inherits no grant");

        store.setProfileServers(later.id, Arrays.asList(twin.id));
        store.setGrants(later.id, headers("mcp__house__on", "allow"));
        store.setProfileServers(later.id, new ArrayList<String>());
        equal(null, later.grants.get("mcp__house__on"), "unpicking removes the grants");
        store.setProfileServers(later.id, Arrays.asList(twin.id));
        store.setGrants(later.id, headers("mcp__house__on", "allow"));
        store.removeServer(twin.id);
        equal(null, later.grants.get("mcp__house__on"), "deleting a server removes its grants");
        equal(0, load(bytes, secrets).mcpServers.size(), "and the server");
        for (String key : bytes.map.keySet()) check(!key.startsWith("mcp."), "no server keys left: " + key);

        McpServers.Server locked = store.addServer("locked", "https://a/mcp", headers("Authorization", "x"));
        secrets.broken = true;
        check(load(bytes, secrets).findServer(locked.id).keyError, "unreadable token is flagged");
    }

    static void movedServer() throws Exception {
        Bytes bytes = new Bytes();
        Secrets secrets = new Secrets();
        Store store = load(bytes, secrets);
        Store.Provider provider = store.addProvider("Custom", "https://api.example.com/v1", "k");
        Store.Profile profile = store.addProfile("P", "", provider.id, "m", "medium", Grants.defaultGrants());
        Store.Profile deleted = store.addProfile("Q", "", provider.id, "m", "medium", Grants.defaultGrants());
        McpServers.Server ha = store.addServer("ha", "https://a/mcp", headers("Authorization", "t"));
        store.setServerTools(ha.id, tools("on", "off"));
        for (Store.Profile p : Arrays.asList(profile, deleted)) {
            store.setProfileServers(p.id, Arrays.asList(ha.id));
            store.setGrants(p.id, headers("mcp__ha__on", "allow", "mcp__ha__off", "ask"));
            store.addRule(p.id, "mcp__ha__off", headers("name", "\"lamp\""));
        }
        store.removeProfile(deleted.id);

        check(!McpServers.changed(ha, "ha", "https://a/mcp", headers("Authorization", "t")), "an unchanged save restarts nothing");
        check(McpServers.changed(ha, "ha", "https://a/mcp", headers("Authorization", "u")), "a new token restarts");
        check(McpServers.changed(ha, "ha", "https://b/mcp", ha.headers), "a new URL restarts");

        store.updateServer(ha.id, "ha", "https://a/mcp", headers("Authorization", "u"));
        equal("allow", profile.grants.get("mcp__ha__on"), "a new token keeps grants");
        store.updateServer(ha.id, "house", "https://a/mcp", ha.headers);
        equal("allow", profile.grants.get("mcp__house__on"), "a rename keeps Allow");
        equal(1, profile.rules.size(), "and rules");

        store.updateServer(ha.id, "house", "https://b/mcp", ha.headers);
        equal("ask", profile.grants.get("mcp__house__on"), "a new URL asks again");
        equal("ask", profile.grants.get("mcp__house__off"), "for every tool");
        equal(0, profile.rules.size(), "and drops rules");
        equal("allow", profile.grants.get("read"), "other grants stay");
        store.setGrants(profile.id, headers("mcp__house__on", "allow"));
        equal("allow", load(bytes, secrets).findProfile(profile.id).grants.get("mcp__house__on"),
            "a grant given for the new URL survives a restart");

        // Back to the first URL while the profile is deleted: still another change.
        store.updateServer(ha.id, "ha", "https://a/mcp", ha.headers);
        Store later = load(bytes, secrets);
        Store.Profile back = later.restoreProfile(deleted.id, "Q", "", provider.id, "m", "medium");
        equal("ask", back.grants.get("mcp__ha__on"), "a restored profile does not keep Allow for an old URL");
        equal(0, back.rules.size(), "nor its rules");
        equal("ask", load(bytes, secrets).findProfile(deleted.id).grants.get("mcp__ha__on"), "and this is stored");
    }

    static void renamedByRefresh() throws Exception {
        Store store = load(new Bytes(), new Secrets());
        Store.Provider provider = store.addProvider("Custom", "https://api.example.com/v1", "k");
        Store.Profile profile = store.addProfile("P", "", provider.id, "m", "medium", null);
        McpServers.Server s = store.addServer("ha", "https://a/mcp", headers());
        store.setServerTools(s.id, tools("get-state"));
        store.setProfileServers(profile.id, Arrays.asList(s.id));
        store.setGrants(profile.id, headers("mcp__ha__get_state", "allow"));
        equal(Arrays.asList(profile.id), store.setServerTools(s.id, tools("get-state", "get_state")),
            "a granted tool that gets another name restarts its profile");
        String renamed = McpServers.engineNames(s).get("get-state");
        equal("allow", profile.grants.get(renamed), "the grant moves to the new name");
        equal(null, profile.grants.get(McpServers.engineNames(s).get("get_state")), "the new tool is off");

        McpServers.Latest latest = new McpServers.Latest();
        int first = latest.begin("a"), second = latest.begin("a"), other = latest.begin("b");
        check(!latest.is("a", first) && latest.is("a", second) && latest.is("b", other), "only the latest request saves");
    }

    static void restoredDropsStale() throws Exception {
        Bytes bytes = new Bytes();
        Secrets secrets = new Secrets();
        Store store = load(bytes, secrets);
        Store.Provider provider = store.addProvider("Custom", "https://api.example.com/v1", "k");
        Store.Profile profile = store.addProfile("P", "", provider.id, "m", "medium", null);
        McpServers.Server server = store.addServer("ha", "https://a/mcp", headers("Authorization", "t"));
        store.setServerTools(server.id, tools("on", "asktool"));
        store.setProfileServers(profile.id, Arrays.asList(server.id));
        store.setGrants(profile.id, headers("mcp__ha__on", "allow", "mcp__ha__asktool", "ask"));
        store.addRule(profile.id, "mcp__ha__asktool", headers("name", "\"lamp\""));

        store.removeProfile(profile.id);
        store.setServerTools(server.id, tools());
        Store.Profile back = store.restoreProfile(profile.id, "P", "", provider.id, "m", "medium");
        equal(null, back.grants.get("mcp__ha__on"), "a dropped tool loses its grant on restore");
        equal(0, back.rules.size(), "and its rule");

        store.removeProfile(profile.id);
        store.setServerTools(server.id, tools("on", "asktool"));
        Store.Profile again = store.restoreProfile(profile.id, "P", "", provider.id, "m", "medium");
        equal(null, again.grants.get("mcp__ha__on"), "a stashed grant does not return with the tool");
        equal(null, again.grants.get("mcp__ha__asktool"), "nor an Ask grant");
        equal(0, again.rules.size(), "nor a stashed rule");
    }

    static void shownText() {
        equal("delete all", McpServers.clean("\u202edelete\n\u2066all\u200f\u0007"), "bidi and control characters go");
        equal("café 🙂", McpServers.clean("café 🙂"), "ordinary text stays");
        equal("line 1\n\tline 2", McpServers.cleanResult("\u202eline 1\n\tline \u20662\u0007"), "tool results keep line breaks");
        List<String> found = McpServers.startupProblems("MCP servers need attention:\n  ha: failed: bad\u202etext\u001b[2J");
        check(!found.get(0).contains("\u202e") && !found.get(0).contains("\u001b"), "server errors are cleaned");
        List<String> failed = McpServers.startupProblems("MCP failed to load: bad\u202etext\u001b[2J");
        check(!failed.get(0).contains("\u202e") && !failed.get(0).contains("\u001b"), "failed-load errors are cleaned");
    }

    static void storedOtherHeader() throws Exception {
        Bytes bytes = new Bytes();
        Secrets secrets = new Secrets();
        Store store = load(bytes, secrets);
        refused(() -> store.addServer("x", "https://a/mcp", headers("X-Api-Key", "k")), "not saved");
        refused(() -> store.addServer("dup", "https://a/mcp", headers("Authorization", "a", "authorization", "b")), "duplicate case not saved");
        McpServers.Server saved = store.addServer("ha", "https://a/mcp", headers("Authorization", "Bearer good"));
        store.setServerTools(saved.id, tools("on"));
        // As an earlier build could have stored it, next to a good header.
        Base64.Encoder b64 = Base64.getUrlEncoder().withoutPadding();
        String key = "mcp." + saved.id + ".headers";
        bytes.map.put(key, bytes.map.get(key) + "," + b64.encodeToString("X-Api-Key".getBytes()) + ":"
            + b64.encodeToString("iv".getBytes()) + ":" + b64.encodeToString("terces".getBytes()));
        McpServers.Server old = load(bytes, secrets).findServer(saved.id);
        equal("secret", old.headers.get("X-Api-Key"), "the stored header is read");
        McpServers.Setup setup = McpServers.setup(Arrays.asList(old), Arrays.asList("mcp__ha__on"));
        check(setup.json == null && setup.env.isEmpty(), "nothing of that server reaches the engine");
        check(setup.notices.size() == 1 && setup.notices.get(0).contains("Authorization"), "and the chat says why");
        check(refused(() -> McpClient.listTools("https://127.0.0.1:1/", old.headers, 500), "the app does not send it either")
            .contains("Authorization"), "refused before any request");
    }

    // Data written by the current release has no MCP keys; existing fields stay unchanged while the export folder map is assigned.
    static void upgrade() {
        Bytes bytes = new Bytes();
        bytes.map.put("schema", "3");
        bytes.map.put("provider_ids", "p");
        bytes.map.put("provider.p.preset", "Custom");
        bytes.map.put("provider.p.base", "https://a/v1");
        bytes.map.put("profile_ids", "f");
        bytes.map.put("profile.f.name", "Work");
        bytes.map.put("profile.f.provider", "p");
        bytes.map.put("profile.f.model", "m");
        bytes.map.put("profile.f.grants", "cmVhZA:allow");
        bytes.map.put("active_profile", "f");
        HashMap<String,String> before = new HashMap<>(bytes.map);
        Store store = load(bytes, new Secrets());
        String folderEntry = bytes.map.remove("profile_folders");
        check(store.findProfile(Builder.ID) != null, "upgrade adds the built-in Builder");
        String builderFields = "profile.builder.";
        for (String key : new ArrayList<>(bytes.map.keySet()))
            if (key.startsWith(builderFields)) bytes.map.remove(key);
        equal("f,builder", bytes.map.get("profile_ids"), "Builder is appended to the profile list");
        bytes.map.put("profile_ids", "f");
        before.put("schema", "6");
        before.put("provider.p.name", "Custom");
        before.put("provider.p.auth", "api_key");
        equal(before, bytes.map, "existing fields are not rewritten");
        check(folderEntry != null && !folderEntry.isEmpty(), "export folder is assigned on upgrade");
        equal("Work", store.findProfile("f").documentsFolder, "upgraded profile gets its export folder");
        equal(Store.GRANT_ALLOW, store.findProfile("f").grants.get("read"), "grant kept");
        equal(0, store.mcpServers.size(), "no servers yet");
        equal(0, store.serversFor(store.findProfile("f")).size(), "no picks yet");
    }

    static void problems() {
        List<String> found = McpServers.startupProblems("MCP servers need attention:\n  ha: failed: fetch failed\n  other: needs sign-in\nRun /mcp to fix.");
        equal(2, found.size(), "one line per server");
        check(found.get(0).contains("ha is unavailable") && found.get(0).contains("fetch failed"), "names the server: " + found.get(0));
        check(found.get(1).contains("other"), "names the second");
        equal(0, McpServers.startupProblems("agentlab-gate:ready").size(), "other notices ignored");
        equal("a [redacted] b [redacted]", McpServers.redact("a Bearer abcdefghij b abcdefghij",
            Arrays.asList("Bearer abcdefghij")), "token redacted with and without its scheme");
    }

    // Some VPN interfaces cannot connect to their own address.
    static boolean reachable(java.net.InetAddress address) {
        try (java.net.ServerSocket listening = new java.net.ServerSocket(0, 1, address); java.net.Socket socket = new java.net.Socket()) {
            socket.connect(listening.getLocalSocketAddress(), 500);
            return true;
        } catch (IOException e) { return false; }
    }

    // A streamable HTTP server on a private address of this machine, or skipped without one.
    static void client() throws Exception {
        String host = null;
        for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces()))
            for (java.net.InetAddress a : Collections.list(n.getInetAddresses()))
                if (host == null && n.isUp() && McpServers.isPrivateAddress(a.getHostAddress()) && reachable(a)) host = a.getHostAddress();
        if (host == null) throw new AssertionError("no private address to test the client on");
        List<String> seen = Collections.synchronizedList(new ArrayList<String>());
        HttpServer server = HttpServer.create(new InetSocketAddress(host, 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String,Object> message = Json.object(body);
            String method = message == null ? exchange.getRequestMethod() : String.valueOf(message.get("method"));
            seen.add(method + " " + exchange.getRequestHeaders().getFirst("Authorization") + " "
                + exchange.getRequestHeaders().getFirst("Mcp-Session-Id"));
            if (path.equals("/slow")) {
                try { Thread.sleep(2000); } catch (InterruptedException ignored) {}
            }
            if (path.equals("/slow-call") && method.equals("tools/call")) {
                try { Thread.sleep(800); } catch (InterruptedException ignored) {}
            }
            if (path.equals("/slowcall") && method.equals("tools/call")) {
                try { Thread.sleep(1500); } catch (InterruptedException ignored) {}
            }
            if (path.equals("/redirect") || (path.equals("/redirect-action") && method.equals("tools/call"))) {
                exchange.getResponseHeaders().add("Location", "/mcp");
                exchange.sendResponseHeaders(307, -1);
            } else if (path.equals("/denied") || (path.equals("/denied-action") && method.equals("tools/call")))
                exchange.sendResponseHeaders(401, -1);
            else if (path.equals("/unavailable")) exchange.sendResponseHeaders(503, -1);
            else if (path.equals("/reject-call") && method.equals("tools/call")) exchange.sendResponseHeaders(403, -1);
            else if (method.equals("notifications/initialized") || method.equals("DELETE")) exchange.sendResponseHeaders(202, -1);
            else {
                Object id = message.get("id");
                boolean sse = path.equals("/sse");
                String result;
                if (method.equals("initialize")) result = "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{}}";
                else if (method.equals("tools/call")) {
                    Map<?,?> params = (Map<?,?>) message.get("params");
                    String tool = String.valueOf(params.get("name"));
                    if (tool.equals("fail")) result = "{\"content\":[{\"type\":\"text\",\"text\":\"Call failed\"}],\"isError\":true}";
                    else if (tool.equals("boom")) result = null;
                    else result = "{\"content\":[{\"type\":\"text\",\"text\":\"Called " + tool + "\"}],\"isError\":false}";
                }
                else if (((Map<?,?>) message.get("params")).get("cursor") == null)
                    result = "{\"tools\":[{\"name\":\"on\",\"description\":\"Turn on\",\"inputSchema\":{}}],\"nextCursor\":\"2\"}";
                else result = "{\"tools\":[{\"name\":\"off\"}]}";
                String answer = result == null
                    ? "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"error\":{\"code\":-32601,\"message\":\"No such tool\"}}"
                    : "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":" + result + "}";
                if (sse) answer = ": hello\r\nevent: message\r\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/message\"}\r\n\r\ndata: " + answer + "\r\n\r\n";
                exchange.getResponseHeaders().add("Content-Type", sse ? "text/event-stream" : "application/json");
                exchange.getResponseHeaders().add("Mcp-Session-Id", "s-1");
                byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
            exchange.close();
        });
        server.start();
        try {
            String base = "http://" + (host.contains(":") ? "[" + host + "]" : host) + ":" + server.getAddress().getPort();
            for (String path : new String[]{"/mcp", "/sse"}) {
                seen.clear();
                List<McpServers.Tool> list = McpClient.listTools(base + path, headers("Authorization", "Bearer t"), 5000);
                equal(2, list.size(), "both pages over " + path);
                equal("on", list.get(0).name, "first tool");
                equal("Turn on", list.get(0).description, "description");
                equal("initialize Bearer t null", seen.get(0), "token sent, no session yet");
                equal("tools/list Bearer t s-1", seen.get(2), "session echoed");
                equal("DELETE Bearer t s-1", seen.get(seen.size() - 1), "session ended");
            }
            seen.clear();
            McpClient.CallResult called = McpClient.callTool(base + "/mcp", headers("Authorization", "Bearer t"),
                "intent__HassTurnOn", Collections.<String,Object>singletonMap("name", "Kitchen light"), 5000);
            check(!called.isError && "Called intent__HassTurnOn".equals(called.text), "tool result text");
            equal("initialize Bearer t null", seen.get(0), "call initializes first");
            equal("tools/call Bearer t s-1", seen.get(2), "tool called with session");
            McpClient.CallResult failed = McpClient.callTool(base + "/mcp", headers(), "fail", Collections.<String,Object>emptyMap(), 5000);
            check(failed.isError && failed.text.equals("Call failed"), "error result kept");
            String refusedBoom = refused(() -> McpClient.callTool(base + "/mcp", headers(), "boom",
                Collections.<String,Object>emptyMap(), 5000), "json-rpc error fails");
            check(refusedBoom.contains("No such tool"), "says the server error");
            try {
                McpClient.callTool(base + "/mcp", headers(), "boom", Collections.<String,Object>emptyMap(), 5000);
                check(false, "json-rpc error must throw");
            } catch (McpClient.RejectedException expected) {
                check(expected.getMessage().contains("No such tool"), "JSON-RPC action error is RejectedException");
            }
            try {
                McpClient.callTool(base + "/redirect-action", headers("Authorization", "Bearer t"), "on",
                    Collections.<String,Object>emptyMap(), 5000);
                check(false, "redirect must throw");
            } catch (McpClient.RejectedException expected) {
                check(expected.getMessage().contains("redirects"), "redirect action is RejectedException");
            }
            try {
                McpClient.callTool(base + "/denied-action", headers(), "on", Collections.<String,Object>emptyMap(), 5000);
                check(false, "denied action must throw");
            } catch (McpClient.RejectedException expected) {
                check(expected.getMessage().contains("401"), "HTTP 401 action is RejectedException");
            }
            seen.clear();
            refused(() -> McpClient.listTools(base + "/redirect", headers("Authorization", "Bearer t"), 5000), "redirect refused");
            equal(1, seen.size(), "the redirect is not followed with the token");
            check(refused(() -> McpClient.listTools(base + "/denied", headers(), 5000), "401").contains("401"), "says 401");
            try {
                McpClient.callTool(base + "/denied", headers(), "on", Collections.<String,Object>emptyMap(), 5000);
                check(false, "401 at initialize must throw");
            } catch (McpClient.UnsentException expected) {
                equal("The call was not sent: HTTP 401: the server rejected the token or headers.",
                    expected.getMessage(), "initialize 401 explains the reached server");
            } catch (Exception e) {
                check(false, "expected UnsentException, got " + e);
            }
            try {
                McpClient.callTool(base + "/unavailable", headers(), "on", Collections.<String,Object>emptyMap(), 5000);
                check(false, "503 at initialize must throw");
            } catch (McpClient.UnsentException expected) {
                equal("The call was not sent: HTTP 503 from the server.",
                    expected.getMessage(), "initialize 503 is an Unsent failure, so timed commands retry it");
            } catch (Exception e) {
                check(false, "expected UnsentException, got " + e);
            }
            try {
                McpClient.callTool(base + "/reject-call", headers(), "on", Collections.<String,Object>emptyMap(), 5000);
                check(false, "HTTP 403 for the action is rejected");
            } catch (McpClient.RejectedException e) {
                check(e.getMessage().contains("403"), "rejected action reports HTTP status");
            } catch (Exception e) {
                check(false, "expected RejectedException, got " + e);
            }
            try {
                McpClient.callTool(base + "/slow-call", headers(), "on", Collections.<String,Object>emptyMap(), 200, 2000);
                check(false, "slow action times out");
            } catch (McpClient.RejectedException | McpClient.UnsentException e) {
                check(false, "timeout after sending is not definite: " + e);
            } catch (IOException e) {
                check(true, "timeout after sending is ambiguous");
            }
        } finally { server.stop(0); }
        int port = server.getAddress().getPort();
        String gone = "http://" + (host.contains(":") ? "[" + host + "]" : host) + ":" + port + "/mcp";
        refused(() -> McpClient.listTools(gone, headers(), 2000), "a server that is down fails");
        try {
            McpClient.callTool(gone, headers(), "on", Collections.<String,Object>emptyMap(), 2000);
            check(false, "down server must fail");
        } catch (McpClient.UnsentException expected) {
            equal(McpClient.UnsentException.UNSENT_MESSAGE, expected.getMessage(), "connection failure keeps plain message");
        } catch (Exception e) {
            check(false, "expected UnsentException, got " + e);
        }
    }
}
