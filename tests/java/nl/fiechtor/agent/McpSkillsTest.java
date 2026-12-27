package nl.fiechtor.agent;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;

// Skills offered by an MCP server: the entries, the checked download, both protocol revisions
// against a small fake server, and what the shared skill list does with an import.
public class McpSkillsTest {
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

    public static void main(String[] args) throws Exception {
        File tmp = Files.createTempDirectory("agentlab-mcp-skills-test").toFile();
        try {
            frontmatter();
            entries();
            download(tmp);
            protocol(tmp);
            library(tmp);
        } finally { Quarantine.deleteTree(tmp); }
        System.out.println("McpSkillsTest: " + checks + " checks passed.");
    }

    // ---- a server's side ----

    static String sha(byte[] data) throws Exception {
        StringBuilder b = new StringBuilder("sha256:");
        for (byte x : MessageDigest.getInstance("SHA-256").digest(data)) b.append(String.format("%02x", x & 0xff));
        return b.toString();
    }

    static String md(String name, String body) {
        return "---\nname: " + name + "\ndescription: Does " + name + "\n---\n\n" + body + "\n";
    }

    static final class Served {
        final String uri, name;
        final LinkedHashMap<String,byte[]> files = new LinkedHashMap<>();
        Map<String,Object> frontmatter = new LinkedHashMap<>();
        boolean dynamic;
        Served(String prefix, String name, String body) {
            this.name = name;
            this.uri = "skill://" + prefix + name + "/SKILL.md";
            frontmatter.put("name", name);
            frontmatter.put("description", "Does " + name);
            files.put("SKILL.md", md(name, body).getBytes(StandardCharsets.UTF_8));
        }
        String base() { return uri.substring(0, uri.length() - "SKILL.md".length()); }
        Served with(String path, String text) { files.put(path, text.getBytes(StandardCharsets.UTF_8)); return this; }
        Map<String,Object> entry() throws Exception {
            LinkedHashMap<String,Object> out = new LinkedHashMap<>();
            out.put("uri", uri);
            out.put("frontmatter", frontmatter);
            if (dynamic) { out.put("resources", "dynamic"); return out; }
            ArrayList<Object> resources = new ArrayList<>();
            for (Map.Entry<String,byte[]> f : files.entrySet())
                resources.add(map("uri", base() + f.getKey(), "digest", sha(f.getValue()), "size", (long) f.getValue().length));
            out.put("resources", resources);
            return out;
        }
    }

    static Map<String,Object> map(Object... pairs) {
        LinkedHashMap<String,Object> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) out.put((String) pairs[i], pairs[i + 1]);
        return out;
    }

    static McpSkills.Entry parsed(Served served) throws Exception { return McpSkills.parse(served.entry()); }

    static McpSkills.Reader reader(Served served, List<String> read) {
        return uri -> {
            read.add(uri);
            byte[] data = served.files.get(uri.substring(served.base().length()));
            if (data == null) throw new IOException("no such resource " + uri);
            return data;
        };
    }

    static File dir(File parent) throws IOException {
        File out = new File(parent, UUID.randomUUID().toString());
        if (!out.mkdirs()) throw new IOException("could not make " + out);
        return out;
    }

    static String text(File file) throws IOException { return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8); }

    // ---- frontmatter ----

    static void frontmatter() throws Exception {
        String content = "---\nname: a\ndescription: >-\n  Two\n  lines.\nmetadata:\n  version: 1.0\n  count: 3\n  on: true\n"
            + "  none:\n  tags: [x, y]\n  date: 2026-01-02\n---\nbody\n---\n";
        Map<?,?> yaml = Yaml.frontmatter(content);
        Map<String,Object> json = Json.object("{\"name\":\"a\",\"description\":\"Two lines.\",\"metadata\":{\"version\":1,"
            + "\"count\":3,\"on\":true,\"none\":null,\"tags\":[\"x\",\"y\"],\"date\":\"2026-01-02\"}}");
        check(Yaml.same(yaml, json), "YAML and JSON say the same: " + yaml);
        check(!Yaml.same(yaml, Json.object("{\"name\":\"a\",\"description\":\"Two lines.\"}")), "a missing field differs");
        check(!Yaml.same("1", 1L) && !Yaml.same(1, "1") && !Yaml.same(true, "true"), "types differ");
        check(!Yaml.same(Arrays.asList("x"), Arrays.asList("y")), "list items differ");
        equal("body\n---\n", content.substring(Yaml.frontmatterEnd(content)), "the frontmatter ends at its own closing line");
        equal("Use: when asked", Skills.parseFrontmatter("---\nname: a\ndescription: \"Use: when asked\"\n---\n").get("description"), "quoted");
        equal("Use: when asked", Skills.parseFrontmatter("---\nname: a\ndescription: Use: when asked\n---\n").get("description"),
            "not quite YAML is still read, as before");
        refused(() -> Yaml.frontmatter("name: a\n"), "no frontmatter");
        refused(() -> Yaml.frontmatter("---\nname: a\nname: b\n---\n"), "duplicate keys");
        refused(() -> Yaml.frontmatter("---\n- a\n---\n"), "not fields");
        StringBuilder bomb = new StringBuilder("---\na: &a [x, x, x, x, x, x, x, x, x]\n");
        for (int i = 0; i < 9; i++) bomb.append((char) ('b' + i)).append(": &").append((char) ('b' + i)).append(" [*")
            .append((char) ('a' + i)).append(", *").append((char) ('a' + i)).append(", *").append((char) ('a' + i)).append("]\n");
        refused(() -> Yaml.frontmatter(bomb.append("---\n").toString()), "too many aliases");
    }

    // ---- entries ----

    static String problem(Served served) throws Exception { return String.valueOf(parsed(served).problem); }

    static Map<String,Object> withResource(Served served, String uri) throws Exception {
        Map<String,Object> entry = served.entry();
        @SuppressWarnings("unchecked") List<Object> resources = (List<Object>) entry.get("resources");
        resources.add(map("uri", uri, "digest", sha(new byte[0]), "size", 0L));
        return entry;
    }

    static void entries() throws Exception {
        Served good = new Served("acme/", "refunds", "body").with("references/a%20b.md", "a").with("scripts/run.sh", "echo");
        McpSkills.Entry e = parsed(good);
        equal(null, e.problem, "a good entry");
        equal("refunds", e.name, "name");
        equal("SKILL.md", e.files.get(0).path, "SKILL.md comes first");
        equal("references/a b.md", e.files.get(1).path, "the path is decoded");
        equal(e.manifest(), parsed(good).manifest(), "the same files have the same fingerprint");
        check(!e.manifest().equals(parsed(new Served("acme/", "refunds", "other")).manifest()), "other files differ");
        equal(null, McpSkills.parse("x"), "not an object");
        equal(null, McpSkills.parse(map("uri", "skill://a b/SKILL.md")), "not a URI");

        Served dynamic = new Served("", "live", "x");
        dynamic.dynamic = true;
        check(problem(dynamic).contains("on request"), "dynamic skills can't be imported");
        check(parsed(dynamic).dynamic, "and say so");
        Served renamed = new Served("", "refunds", "x");
        renamed.frontmatter.put("name", "other");
        check(problem(renamed).contains("match its address"), "name and address");
        Served noDescription = new Served("", "refunds", "x");
        noDescription.frontmatter.remove("description");
        check(problem(noDescription).contains("description"), "description needed");
        for (String bad : new String[]{"../x", "a/../x", "%2e%2e/x", "a%2fb", "a%5cb", "a//b", "x?y", "x#y", "%00", "%zz", "%ff", "dir/"}) {
            McpSkills.Entry entry = McpSkills.parse(withResource(good, good.base() + bad));
            check(entry.problem != null, "refused path " + bad);
        }
        check(McpSkills.parse(withResource(good, "skill://acme/other/x")).problem.contains("outside"), "outside the skill");
        check(McpSkills.parse(withResource(good, good.base() + "scripts/run.sh")).problem.contains("twice"), "listed twice");
        Served none = new Served("", "refunds", "x").with("a", "a");
        none.files.remove("SKILL.md");
        check(problem(none).contains("no SKILL.md"), "SKILL.md is needed");
        Served big = new Served("", "refunds", "x").with("big", "y".repeat(Skills.PREVIEW_LIMIT + 1));
        check(problem(big).contains("too large"), "a file over the limit");
        Served many = new Served("", "refunds", "x");
        for (int i = 0; i < Skills.MAX_PENDING_FILES; i++) many.with("f" + i, "");
        check(problem(many).contains("files"), "too many files");
        Served heavy = new Served("", "refunds", "x");
        for (int i = 0; i < 9; i++) heavy.with("f" + i, "y".repeat(Skills.PREVIEW_LIMIT));
        check(problem(heavy).contains("in total"), "too much in total");
        Map<String,Object> bad = good.entry();
        bad.put("resources", Arrays.asList(map("uri", good.uri, "digest", "sha256:XY", "size", 1L)));
        check(McpSkills.parse(bad).problem.contains("checksum"), "a checksum is needed");
        Served wordy = new Served("", "refunds", "x");
        wordy.frontmatter.put("description", "y".repeat(100000));
        check(parsed(wordy).description.length() <= Skills.MAX_DESCRIPTION, "only so much is kept for drawing");
        check(McpSkills.parse(withResource(good, good.base() + "z".repeat(100000))).problem.length() <= 300, "short problems");
    }

    // ---- download ----

    static void download(File tmp) throws Exception {
        Served served = new Served("", "refunds", "body").with("references/a.md", "a");
        McpSkills.Entry entry = parsed(served);
        List<String> read = new ArrayList<>();
        File dest = dir(tmp);
        McpSkills.download(entry, reader(served, read), dest);
        equal("a", text(new File(dest, "references/a.md")), "files saved");
        equal(served.uri, read.get(0), "SKILL.md is read first");

        served.files.put("references/a.md", "b".getBytes(StandardCharsets.UTF_8));
        check(refused(() -> McpSkills.download(entry, reader(served, read), dir(tmp)), "checksum").contains("checksum"), "says checksum");
        served.files.put("references/a.md", "aa".getBytes(StandardCharsets.UTF_8));
        check(refused(() -> McpSkills.download(entry, reader(served, read), dir(tmp)), "size").contains("size"), "says size");

        Served drifted = new Served("", "refunds", "body").with("references/a.md", "a");
        drifted.frontmatter.put("license", "MIT");
        McpSkills.Entry wrong = parsed(drifted);
        read.clear();
        check(refused(() -> McpSkills.download(wrong, reader(drifted, read), dir(tmp)), "frontmatter").contains("frontmatter"),
            "says frontmatter");
        equal(1, read.size(), "nothing else is read after that");

        Served binary = new Served("", "refunds", "body").with("a.bin", "\u0000");
        McpSkills.Entry nul = parsed(binary);
        check(refused(() -> McpSkills.download(nul, reader(binary, read), dir(tmp)), "binary").contains("binary"), "plain text only");

        Served both = new Served("", "refunds", "body").with("x", "a").with("x/y", "b");
        McpSkills.Entry clash = parsed(both);
        refused(() -> McpSkills.download(clash, reader(both, read), dir(tmp)), "a file cannot also be a folder");
    }

    // ---- the protocol ----

    static final class Fake {
        final LinkedHashMap<String,Served> skills = new LinkedHashMap<>();
        boolean modern = true, sessions = true, legacySkills = false, tools = true, failList = false, ask = false;
        // Says nothing of tools in its capabilities, though it has them.
        boolean quietTools = false;
        final List<String> seen = Collections.synchronizedList(new ArrayList<String>());
        final List<String> problems = Collections.synchronizedList(new ArrayList<String>());

        Fake add(Served... all) { for (Served s : all) skills.put(s.uri, s); return this; }

        Map<String,Object> capabilities(boolean withSkills) {
            Map<String,Object> out = map();
            if (tools && !quietTools) out.put("tools", map());
            if (withSkills) out.put("extensions", map(McpSkills.EXTENSION, map()));
            return out;
        }

        // The result, or an Integer HTTP status for a refusal.
        Object answer(String method, Map<?,?> params, boolean stateless) throws Exception {
            if (method.equals("server/discover"))
                return map("resultType", "complete", "supportedVersions", Arrays.asList("2026-07-28"), "capabilities", capabilities(true));
            if (method.equals("initialize") && !sessions) return -32601;
            if (method.equals("initialize"))
                return map("protocolVersion", "2025-06-18", "capabilities", capabilities(legacySkills));
            if (method.equals("tools/list"))
                return tools ? map("tools", Arrays.asList(map("name", "on"))) : -32601;
            if (method.equals("skills/list")) {
                if (failList) return -32603;
                ArrayList<Object> page = new ArrayList<>();
                List<Served> all = new ArrayList<>(skills.values());
                int from = params.get("cursor") == null ? 0 : Integer.parseInt((String) params.get("cursor"));
                if (from < all.size()) page.add(all.get(from).entry());
                Map<String,Object> out = map("skills", page);
                if (from + 1 < all.size()) out.put("nextCursor", String.valueOf(from + 1));
                return out;
            }
            if (method.equals("resources/read")) {
                String uri = (String) params.get("uri");
                if (ask) return map("resultType", "input_required");
                for (Served s : skills.values()) if (uri.startsWith(s.base())) {
                    byte[] data = s.files.get(uri.substring(s.base().length()));
                    if (data == null) break;
                    Map<String,Object> content = uri.endsWith(".md") ? map("uri", uri, "text", new String(data, StandardCharsets.UTF_8))
                        : map("uri", uri, "blob", Base64.getEncoder().encodeToString(data));
                    return map("contents", Arrays.asList(content));
                }
                return -32602;
            }
            return -32601;
        }
    }

    static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }

    static String json(Object value) {
        if (value == null || value instanceof Number || value instanceof Boolean) return String.valueOf(value);
        StringBuilder b = new StringBuilder();
        if (value instanceof Map) {
            for (Map.Entry<?,?> e : ((Map<?,?>) value).entrySet())
                b.append(b.length() == 0 ? "" : ",").append(quote(String.valueOf(e.getKey()))).append(':').append(json(e.getValue()));
            return "{" + b + "}";
        }
        if (value instanceof List) {
            for (Object item : (List<?>) value) b.append(b.length() == 0 ? "" : ",").append(json(item));
            return "[" + b + "]";
        }
        return quote((String) value);
    }

    static HttpServer serve(String host, Fake fake) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(host, 0), 0);
        server.createContext("/", exchange -> {
            try {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String,Object> message = Json.object(body);
                if (message == null || !message.containsKey("id")) { exchange.sendResponseHeaders(202, -1); return; }
                String method = (String) message.get("method");
                Map<?,?> params = (Map<?,?>) message.get("params");
                boolean stateless = "2026-07-28".equals(exchange.getRequestHeaders().getFirst("MCP-Protocol-Version"));
                fake.seen.add((stateless ? "modern " : "legacy ") + method);
                if (stateless) {
                    Object meta = params.get("_meta");
                    if (!(meta instanceof Map) || !"2026-07-28".equals(((Map<?,?>) meta).get("io.modelcontextprotocol/protocolVersion"))
                        || !(((Map<?,?>) meta).get("io.modelcontextprotocol/clientCapabilities") instanceof Map))
                        fake.problems.add("no _meta on " + method);
                    if (!method.equals(exchange.getRequestHeaders().getFirst("Mcp-Method"))) fake.problems.add("no Mcp-Method on " + method);
                    if (method.equals("resources/read") && !params.get("uri").equals(exchange.getRequestHeaders().getFirst("Mcp-Name")))
                        fake.problems.add("no Mcp-Name");
                    if (exchange.getRequestHeaders().getFirst("Mcp-Session-Id") != null) fake.problems.add("a session id");
                }
                Object result = stateless && !fake.modern ? (Object) Integer.valueOf(-32022) : fake.answer(method, params, stateless);
                LinkedHashMap<Object,Object> reply = new LinkedHashMap<>();
                reply.put("jsonrpc", "2.0");
                reply.put("id", message.get("id"));
                int status = 200;
                if (result instanceof Integer) {
                    reply.put("error", map("code", result, "message", "refused " + method));
                    if (stateless) status = ((Integer) result) == -32601 ? 404 : 400;
                } else reply.put("result", result);
                byte[] bytes = json(reply).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                if (!stateless) exchange.getResponseHeaders().add("Mcp-Session-Id", "s-1");
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (Exception e) {
                fake.problems.add(String.valueOf(e));
            } finally { exchange.close(); }
        });
        server.start();
        return server;
    }

    static void protocol(File tmp) throws Exception {
        String host = null;
        for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces()))
            for (java.net.InetAddress a : Collections.list(n.getInetAddresses()))
                if (host == null && n.isUp() && McpServers.isPrivateAddress(a.getHostAddress()) && McpTest.reachable(a)) host = a.getHostAddress();
        if (host == null) throw new AssertionError("no private address to test the client on");
        Fake fake = new Fake();
        HttpServer server = serve(host, fake);
        String url = "http://" + (host.contains(":") ? "[" + host + "]" : host) + ":" + server.getAddress().getPort() + "/mcp";
        Map<String,String> none = Collections.emptyMap();
        try {
            Served one = new Served("acme/", "refunds", "body").with("data.json", "{}");
            Served two = new Served("", "triage", "body");
            fake.add(one, two);
            McpClient.Listing listing = McpClient.list(url, none, 5000);
            equal(1, listing.tools.size(), "tools still listed");
            equal(2, listing.skills.skills.size(), "both pages of skills");
            check(listing.skills.modern, "the stateless revision is used when it works");
            equal(null, listing.skills.problem, "no problem");
            for (McpSkills.Entry e : listing.skills.skills) {
                File dest = dir(tmp);
                McpClient.readSkill(url, none, e, listing.skills.modern, dest, 5000);
                check(new File(dest, "SKILL.md").isFile(), "downloaded " + e.name);
            }
            check(fake.seen.contains("modern skills/list") && !fake.seen.contains("legacy skills/list"), "one way of asking");
            fake.ask = true;
            McpSkills.Entry first = listing.skills.skills.get(0);
            check(refused(() -> McpClient.readSkill(url, none, first, true, dir(tmp), 5000), "input").contains("input"), "no input requests");
            fake.ask = false;

            fake.tools = false;
            McpClient.Listing only = McpClient.list(url, none, 5000);
            equal(0, only.tools.size(), "a server with only skills");
            equal(2, only.skills.skills.size(), "keeps them");
            fake.tools = true;
            fake.quietTools = true;
            equal(1, McpClient.list(url, none, 5000).tools.size(), "tools are asked for even when not declared");
            fake.quietTools = false;

            fake.sessions = false;
            McpClient.Listing stateless = McpClient.list(url, none, 5000);
            equal(null, stateless.tools, "no session, so nothing is known about tools");
            equal(2, stateless.skills.skills.size(), "but the skills are listed");
            fake.sessions = true;

            fake.failList = true;
            McpClient.Listing broken = McpClient.list(url, none, 5000);
            equal(1, broken.tools.size(), "a failing skill list keeps the tools");
            check(broken.skills.problem.startsWith("Could not list the skills"), "and says so: " + broken.skills.problem);
            fake.failList = false;

            fake.modern = false;
            fake.seen.clear();
            McpClient.Listing old = McpClient.list(url, none, 5000);
            equal(0, old.skills.skills.size(), "an older server without the extension has no skills");
            equal(null, old.skills.problem, "and that is no problem");
            check(!fake.seen.contains("legacy skills/list"), "it is not asked");
            fake.legacySkills = true;
            McpClient.Listing legacy = McpClient.list(url, none, 5000);
            equal(2, legacy.skills.skills.size(), "skills over the session protocol");
            check(!legacy.skills.modern, "and remembered as such");
            McpClient.readSkill(url, none, legacy.skills.skills.get(1), false, dir(tmp), 5000);
            check(fake.seen.contains("legacy resources/read"), "files read the same way");
            equal(Collections.emptyList(), fake.problems, "every request was well formed");
        } finally { server.stop(0); }
    }

    // ---- the shared skill list ----

    static Store.Skill install(SkillLibrary library, String serverId, Served served, File tmp) throws Exception {
        McpSkills.Entry entry = parsed(served);
        File temp = dir(tmp);
        McpSkills.download(entry, reader(served, new ArrayList<>()), temp);
        SkillLibrary.PendingSave save = library.planImport(serverId, entry, library.stageImport(temp, entry));
        save.place();
        Store.Skill saved = save.commit();
        save.cleanUp();
        return saved;
    }

    static void library(File tmp) throws Exception {
        McpTest.Bytes bytes = new McpTest.Bytes();
        McpTest.Secrets secrets = new McpTest.Secrets();
        Store store = McpTest.load(bytes, secrets);
        SkillLibrary library = new SkillLibrary(store, dir(tmp));
        Quarantine quarantine = new Quarantine(dir(tmp));
        Store.Provider provider = store.addProvider("Custom", "https://api.example.com/v1", "k");
        Store.Profile profile = store.addProfile("P", "", provider.id, "m", "medium", null);
        McpServers.Server server = store.addServer("ha", "https://a/mcp", McpTest.headers());
        McpServers.Server other = store.addServer("docs", "https://b/mcp", McpTest.headers());
        Served served = new Served("", "refunds", "version one").with("scripts/run.sh", "echo 1");

        McpSkills.Entry entry = parsed(served);
        equal(SkillLibrary.NEW, library.importState(server.id, entry), "not imported");
        Store.Skill skill = install(library, server.id, served, tmp);
        equal(SkillLibrary.PENDING, library.importState(server.id, entry), "waits for approval");
        check(!skill.approved() && skill.imported(), "nothing is active");
        check(store.findProfile(profile.id).skills.isEmpty(), "no profile picks it");
        refused(() -> library.checkImport(server.id, entry), "not twice");
        library.approvePending(skill.id, skill.pendingVersion);
        equal(SkillLibrary.CURRENT, library.importState(server.id, entry), "up to date");
        Served grown = new Served("", "refunds", "version one").with("scripts/run.sh", "echo 1").with("big", "y".repeat(Skills.PREVIEW_LIMIT + 1));
        equal(SkillLibrary.UPDATE, library.importState(server.id, parsed(grown)), "a change that cannot be imported still shows");
        store.setProfileSkills(profile.id, Arrays.asList(skill.id));
        Store reloaded = McpTest.load(bytes, secrets);
        equal(served.uri, reloaded.findSkill(skill.id).uri, "origin is saved");
        equal(server.id, reloaded.findSkill(skill.id).serverId, "with the server");

        // Another server's skill, or one added by hand, never replaces it.
        String clash = refused(() -> library.checkImport(other.id, entry), "same name from another server");
        check(clash.contains("refunds") && clash.contains("ha"), "names the holder: " + clash);
        File hand = new File(dir(tmp), "refunds");
        hand.mkdirs();
        Files.write(new File(hand, "SKILL.md").toPath(), md("refunds", "mine").getBytes(StandardCharsets.UTF_8));
        check(refused(() -> library.addByHand(hand, "refunds"), "by hand over an import").contains("MCP server"), "says why");
        refused(() -> library.submitPending(null, hand, "refunds", "better"), "nor the Builder");
        refused(() -> library.submitPending(skill.id, hand, "refunds", "better"), "nor the Builder by id");
        File mine = new File(dir(tmp), "mine");
        mine.mkdirs();
        Files.write(new File(mine, "SKILL.md").toPath(), md("mine", "x").getBytes(StandardCharsets.UTF_8));
        Store.Skill own = library.addByHand(mine, "mine");
        check(refused(() -> library.checkImport(server.id, parsed(new Served("", "mine", "theirs"))), "over a hand skill")
            .contains("already a skill"), "an import never replaces the owner's skill");
        check(!own.imported(), "and it stays the owner's");

        // An update waits while the approved copy stays in use.
        served.files.put("SKILL.md", md("refunds", "version two").getBytes(StandardCharsets.UTF_8));
        McpSkills.Entry changed = parsed(served);
        equal(SkillLibrary.UPDATE, library.importState(server.id, changed), "the server changed it");
        Store.Skill pending = install(library, server.id, served, tmp);
        equal(skill.id, pending.id, "the same skill");
        check(text(new File(library.approvedDir(skill.id), "SKILL.md")).contains("version one"), "approved copy still in use");
        Store.Skill kept = library.rejectPending(skill.id, "no");
        check(!kept.pending() && kept.approved() && kept.rejectionNote.isEmpty(), "rejecting keeps the approved one, with no note");
        equal(SkillLibrary.UPDATE, library.importState(server.id, changed), "the update is offered again");
        pending = install(library, server.id, served, tmp);
        library.approvePending(skill.id, pending.pendingVersion);
        equal(SkillLibrary.CURRENT, library.importState(server.id, changed), "updated");
        library.goBack(skill.id);
        equal(SkillLibrary.UPDATE, library.importState(server.id, changed), "going back offers it again");

        // What a session gets.
        SkillLibrary.Selection selection = library.selection(store.findProfile(profile.id));
        SkillCopies copies = SkillCopies.make(selection.paths, selection.origins, new File(dir(tmp), "copy"));
        String copy = copies.paths.get(0);
        check(copy.endsWith("/mcp-ha/refunds"), "the location shows the server: " + copy);
        String content = text(new File(copy, "SKILL.md"));
        check(content.startsWith("---\nname: refunds\n") && content.contains("Imported from the MCP server ha (" + served.uri + ")"),
            "the skill says where it is from: " + content);
        check(copies.prompt.contains("refunds (from ha)") && copies.prompt.contains("grant"), "and so does the prompt");
        check(!text(new File(library.approvedDir(skill.id), "SKILL.md")).contains("Imported from"), "the approved copy is as it came");

        // Deleting the server keeps the skill.
        equal(1, store.skillsFrom(server.id).size(), "listed for the delete prompt");
        store.updateServer(server.id, "house", "https://a/mcp", McpTest.headers());
        equal("house", store.skillServer(store.findSkill(skill.id)), "a renamed server shows its new name");
        store.removeServer(server.id);
        Store.Skill left = McpTest.load(bytes, secrets).findSkill(skill.id);
        equal("house", store.skillServer(left), "the last name is kept");
        check(left.approved(), "and the skill with it");

        // Quarantine keeps the origin.
        library.remove(skill.id, quarantine);
        Store.Skill restored = library.restore(quarantine.list().get(0), quarantine);
        check(restored.imported() && restored.uri.equals(served.uri) && restored.serverName.equals("house"), "origin restored");

        // Rejecting a first import leaves nothing.
        Store.Skill fresh = install(library, other.id, new Served("", "triage", "x"), tmp);
        library.rejectPending(fresh.id, "");
        equal(null, store.findSkill(fresh.id), "no record");
        check(!library.skillDir(fresh.id).exists(), "no files");
    }
}
