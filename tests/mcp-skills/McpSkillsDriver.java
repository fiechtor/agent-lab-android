package nl.fiechtor.agent;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

// Runs the app's MCP skills client and shared skill list against servers that other people wrote
// (tests/mcp-skills.sh). The app refuses http://localhost, so a forwarder on another address of this
// machine stands in front of a server there.
public class McpSkillsDriver {
    static final Map<String,String> NONE = Collections.emptyMap();
    static final int TIMEOUT = 10000;

    public static void main(String[] args) throws Exception {
        if (args[0].equals("proxy")) { // for the emulator, which reaches this machine's loopback as 10.0.2.2
            forward(args[1], Integer.parseInt(args[2]), new URL(args[3]));
            return;
        }
        boolean conformance = args[0].equals("conformance");
        URL target = new URL(args[conformance ? args.length - 1 : 1]);
        HttpServer proxy = forward(privateAddress(), 0, target);
        String host = proxy.getAddress().getAddress().getHostAddress();
        String url = "http://" + (host.contains(":") ? "[" + host + "]" : host) + ":" + proxy.getAddress().getPort() + target.getPath();
        try {
            if (conformance) conformance(url);
            else if (args[0].equals("first")) first(url, new File(args[2]));
            else second(url, new File(args[2]));
        } finally { proxy.stop(0); }
    }

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        System.out.println("  ok: " + message);
    }

    // ---- the conformance client scenarios ----

    static void conformance(String url) throws Exception {
        String scenario = String.valueOf(System.getenv("MCP_CONFORMANCE_SCENARIO"));
        McpClient.Listing listing = McpClient.list(url, NONE, TIMEOUT);
        check(!listing.skills.skills.isEmpty(), "skills listed " + listing.skills.problem);
        if (!scenario.contains("verify")) return; // listing alone must not read a file
        for (McpSkills.Entry e : listing.skills.skills) {
            File dest = Files.createTempDirectory("skill").toFile();
            String refused = null;
            try { McpClient.readSkill(url, NONE, e, listing.skills.modern, dest, TIMEOUT); }
            catch (IOException ex) { refused = ex.getMessage(); }
            finally { Quarantine.deleteTree(dest); }
            check(refused != null, "refused " + e.name + ": " + refused);
        }
    }

    // ---- the official example server ----

    static final class Saved implements Store.Bytes {
        final Properties map = new Properties();
        final File file;
        Saved(File file) throws IOException {
            this.file = file;
            if (file.isFile()) try (InputStream in = new FileInputStream(file)) { map.load(in); }
        }
        public String get(String key, String def) { return map.getProperty(key, def); }
        public void commit(Map<String,String> puts, Set<String> removals) {
            for (String k : removals) map.remove(k);
            map.putAll(puts);
            try (OutputStream out = new FileOutputStream(file)) { map.store(out, null); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        }
    }
    static final Store.Secrets PLAIN = new Store.Secrets() {
        public String[] encrypt(String value) { return new String[]{"iv", value}; }
        public String decrypt(String iv, String data) { return data; }
    };

    static final class App {
        final Store store;
        final SkillLibrary library;
        App(File state) throws Exception {
            store = Store.load(new Saved(new File(state, "store.properties")), PLAIN, null);
            library = new SkillLibrary(store, new File(state, "skills"));
        }
    }

    static Store.Skill importAndApprove(App app, String url, McpSkills.Listing listing, McpSkills.Entry e) throws Exception {
        McpServers.Server server = app.store.mcpServers.get(0);
        app.library.checkImport(server.id, e);
        File temp = Files.createTempDirectory("skill").toFile();
        try {
            McpClient.readSkill(url, NONE, e, listing.modern, temp, TIMEOUT);
            SkillLibrary.PendingSave save = app.library.planImport(server.id, e, app.library.stageImport(temp, e));
            save.place();
            Store.Skill pending = save.commit();
            save.cleanUp();
            return app.library.approvePending(pending.id, pending.pendingVersion);
        } finally { Quarantine.deleteTree(temp); }
    }

    static McpSkills.Entry entry(McpSkills.Listing listing, String end) {
        for (McpSkills.Entry e : listing.skills) if (e.uri.endsWith(end)) return e;
        throw new AssertionError("no skill at " + end);
    }

    static void first(String url, File state) throws Exception {
        App app = new App(state);
        app.store.addServer("examples", url, NONE);
        McpSkills.Listing listing = McpClient.list(url, NONE, TIMEOUT).skills;
        check(listing.problem == null && listing.modern, "listed with the stateless protocol " + listing.problem);
        check(listing.skills.size() == 3, "three skills");
        for (McpSkills.Entry e : listing.skills) {
            check(e.problem == null, "can be imported: " + e.uri + " " + e.problem);
            Store.Skill skill = importAndApprove(app, url, listing, e);
            check(skill.approved() && skill.imported(), "imported and approved " + skill.name);
            check(app.library.importState(app.store.mcpServers.get(0).id, e).equals(SkillLibrary.CURRENT), "up to date");
        }
    }

    // The script has changed git-workflow and added a second skill called escalation.
    static void second(String url, File state) throws Exception {
        App app = new App(state);
        McpServers.Server server = app.store.mcpServers.get(0);
        app.store.updateServer(server.id, server.name, url, NONE);
        McpSkills.Listing listing = McpClient.list(url, NONE, TIMEOUT).skills;
        check(listing.skills.size() == 4, "four skills");
        McpSkills.Entry changed = entry(listing, "/git-workflow/SKILL.md");
        check(app.library.importState(server.id, changed).equals(SkillLibrary.UPDATE), "the change is seen");
        Store.Skill before = app.store.findImported(server.id, changed.uri);
        File approved = new File(app.library.approvedDir(before.id), "SKILL.md");
        check(!new String(Files.readAllBytes(approved.toPath()), StandardCharsets.UTF_8).contains("Added later."), "old copy in use");
        Store.Skill after = importAndApprove(app, url, listing, changed);
        approved = new File(app.library.approvedDir(after.id), "SKILL.md");
        check(after.id.equals(before.id) && new String(Files.readAllBytes(approved.toPath()), StandardCharsets.UTF_8)
            .contains("Added later."), "updated in place");
        String clash = null;
        try { app.library.checkImport(server.id, entry(listing, "/support/escalation/SKILL.md")); }
        catch (IllegalArgumentException e) { clash = e.getMessage(); }
        check(clash != null && clash.contains("escalation"), "name clash refused: " + clash);
    }

    // ---- the forwarder ----

    static String privateAddress() throws Exception {
        for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces()))
            for (InetAddress a : Collections.list(n.getInetAddresses()))
                if (n.isUp() && McpServers.isPrivateAddress(a.getHostAddress())) {
                    try (ServerSocket listening = new ServerSocket(0, 1, a); Socket socket = new Socket()) {
                        socket.connect(listening.getLocalSocketAddress(), 500);
                        return a.getHostAddress();
                    } catch (IOException unreachable) {}
                }
        throw new AssertionError("no private address to test on");
    }

    // Passes each request on with the Host header the server behind it expects.
    static HttpServer forward(String bind, int port, URL target) throws IOException {
        System.setProperty("sun.net.http.allowRestrictedHeaders", "true");
        HttpServer server = HttpServer.create(new InetSocketAddress(bind, port), 0);
        server.createContext("/", exchange -> {
            try {
                URL to = new URL(target.getProtocol(), target.getHost(), target.getPort(), exchange.getRequestURI().toString());
                HttpURLConnection c = (HttpURLConnection) to.openConnection(java.net.Proxy.NO_PROXY);
                c.setRequestMethod(exchange.getRequestMethod());
                for (Map.Entry<String,List<String>> h : exchange.getRequestHeaders().entrySet())
                    if (!h.getKey().matches("(?i)host|connection|content-length|origin")) c.setRequestProperty(h.getKey(), h.getValue().get(0));
                c.setRequestProperty("Host", target.getHost() + ":" + target.getPort());
                byte[] body = exchange.getRequestBody().readAllBytes();
                if (body.length > 0) {
                    c.setDoOutput(true);
                    try (OutputStream out = c.getOutputStream()) { out.write(body); }
                }
                int status = c.getResponseCode();
                InputStream in = status < 400 ? c.getInputStream() : c.getErrorStream();
                byte[] reply = in == null ? new byte[0] : in.readAllBytes();
                for (String name : new String[]{"Content-Type", "Mcp-Session-Id"})
                    if (c.getHeaderField(name) != null) exchange.getResponseHeaders().add(name, c.getHeaderField(name));
                exchange.sendResponseHeaders(status, reply.length == 0 ? -1 : reply.length);
                if (reply.length > 0) exchange.getResponseBody().write(reply);
            } catch (IOException e) {
                System.err.println("forwarding failed: " + e);
            } finally { exchange.close(); }
        });
        server.start();
        return server;
    }
}
