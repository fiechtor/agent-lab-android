package nl.fiechtor.agent;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public class GateTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    static void write(Path path, String content) throws Exception {
        Path parent = path.getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    }

    static void deleteTree(Path path) {
        try {
            if (path == null || !Files.exists(path)) return;
            Files.walk(path).sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        } catch (Exception ignored) {}
    }

    static Map<String,String> pathArg(Object value) {
        LinkedHashMap<String,Object> raw = new LinkedHashMap<>();
        raw.put("path", value);
        return Grants.canonicalArgs(raw);
    }

    static void workspaceConfinement() throws Exception {
        Path root = Files.createTempDirectory("agentlab-gate-test-");
        try {
            Path workspace = root.resolve("workspace");
            Path home = root.resolve("home");
            Path outside = root.resolve("outside");
            Files.createDirectories(workspace);
            Files.createDirectories(home);
            Files.createDirectories(outside);
            Path ok = workspace.resolve("ok.txt");
            Path spaced = workspace.resolve("a b.txt");
            Path secret = outside.resolve("secret.txt");
            write(ok, "ok");
            write(spaced, "spaced");
            write(secret, "secret");
            String cwd = workspace.toRealPath().toString();
            String homeDir = home.toRealPath().toString();
            Path okReal = ok.toRealPath();
            Path secretReal = secret.toRealPath();

            Files.createSymbolicLink(workspace.resolve("link-out.txt"), secret);
            Files.createSymbolicLink(workspace.resolve("link-in.txt"), ok);
            Files.createSymbolicLink(workspace.resolve("link-out-dir"), outside);

            equal(cwd + "/ok.txt", Workspace.resolve("ok.txt", cwd, homeDir), "relative path resolves from workspace");
            equal(root.toRealPath() + "/workspace/ok.txt", Workspace.resolve("~/../workspace/ok.txt", cwd, homeDir), "tilde parent traversal resolves");
            equal("/etc/passwd", Workspace.resolve("@/etc/passwd", cwd, homeDir), "leading @ stripped like Pi");
            equal("/etc/passwd", Workspace.resolve("file:///etc/passwd", cwd, homeDir), "file URL resolves like Pi");
            equal("/etc/passwd", Workspace.resolve("file://localhost/etc/passwd", cwd, homeDir), "localhost file URL resolves");
            equal(cwd + "/a b.txt", Workspace.resolve("a\u00A0b.txt", cwd, homeDir), "unicode space normalized like Pi");
            equal(cwd, Workspace.resolve("", cwd, homeDir), "empty path resolves to workspace like Pi");

            equal(null, Workspace.check("read", pathArg("ok.txt"), cwd, homeDir), "read inside workspace allowed");
            equal(null, Workspace.check("read", pathArg(okReal.toString()), cwd, homeDir), "absolute path inside workspace allowed");
            equal(null, Workspace.check("read", pathArg("sub/../ok.txt"), cwd, homeDir), "dot-dot staying inside allowed");
            equal(null, Workspace.check("read", pathArg("@ok.txt"), cwd, homeDir), "@ inside workspace allowed");
            equal(null, Workspace.check("read", pathArg("a\u00A0b.txt"), cwd, homeDir), "unicode space inside workspace allowed");
            equal(null, Workspace.check("read", pathArg(okReal.toUri().toString()), cwd, homeDir), "file URL inside workspace allowed");
            equal(null, Workspace.check("read", pathArg("link-in.txt"), cwd, homeDir), "symlink staying inside workspace allowed");
            equal(null, Workspace.check("write", pathArg("new-file.txt"), cwd, homeDir), "new file inside workspace allowed");
            equal(null, Workspace.check("edit", pathArg("ok.txt"), cwd, homeDir), "edit inside workspace allowed");

            for (String tool : new String[]{"read", "write", "edit", "grep", "find", "ls"}) {
                String message = Workspace.check(tool, pathArg("../outside/secret.txt"), cwd, homeDir);
                check(message != null && message.contains("workspace"), tool + " refuses relative escape");
                message = Workspace.check(tool, pathArg(secretReal.toString()), cwd, homeDir);
                check(message != null && message.contains("workspace"), tool + " refuses absolute outside path");
            }
            check(Workspace.check("read", pathArg("/proc/self/environ"), cwd, homeDir) != null, "read refuses /proc/self/environ");
            check(Workspace.check("read", pathArg("~"), cwd, homeDir) != null, "read refuses tilde home");
            check(Workspace.check("read", pathArg("~/x"), cwd, homeDir) != null, "read refuses home file");
            check(Workspace.check("read", pathArg("~/../outside/secret.txt"), cwd, homeDir) != null, "tilde traversal outside refused");
            check(Workspace.check("read", pathArg("../outside/file doesn't exist"), cwd, homeDir) != null, "missing outside path refused");
            check(Workspace.check("read", pathArg("@../outside/secret.txt"), cwd, homeDir) != null, "@ escape refused");
            check(Workspace.check("read", pathArg("@/etc/passwd"), cwd, homeDir) != null, "@ absolute refused");
            check(Workspace.check("read", pathArg(secretReal.toUri().toString()), cwd, homeDir) != null, "file URL outside refused");
            check(Workspace.check("read", pathArg("file://example.com/etc/passwd"), cwd, homeDir) != null, "non-local file URL refused");
            check(Workspace.check("read", pathArg("link-out.txt"), cwd, homeDir) != null, "read refuses file symlink to outside");
            check(Workspace.check("write", pathArg("link-out-dir/new.txt"), cwd, homeDir) != null, "write refuses missing file under symlinked outside folder");
            check(Workspace.check("grep", pathArg("link-out-dir"), cwd, homeDir) != null, "grep refuses symlinked outside folder");
            check(Workspace.check("find", pathArg("link-out-dir"), cwd, homeDir) != null, "find refuses symlinked outside folder");
            check(Workspace.check("ls", pathArg("link-out-dir"), cwd, homeDir) != null, "ls refuses symlinked outside folder");
            check(Workspace.check("grep", pathArg("../outside"), cwd, homeDir) != null, "grep refuses relative outside");
            check(Workspace.check("find", pathArg("../outside"), cwd, homeDir) != null, "find refuses relative outside");
            check(Workspace.check("ls", pathArg("../outside"), cwd, homeDir) != null, "ls refuses relative outside");
            check(Workspace.check("read", pathArg("ok.txt\u0000etc"), cwd, homeDir) != null, "NUL path refused");
            check(Workspace.check("read", pathArg(123), cwd, homeDir) != null, "non-text path refused");
            check(Workspace.check("read", Collections.emptyMap(), cwd, homeDir) != null, "read requires path");
            check(Workspace.check("read", pathArg("ok.txt"), null, homeDir) != null, "missing workspace refused");

            check(Workspace.check("grep", Collections.emptyMap(), cwd, homeDir) == null, "grep without path defaults to workspace");
            check(Workspace.check("find", Collections.emptyMap(), cwd, homeDir) == null, "find without path defaults to workspace");
            check(Workspace.check("ls", Collections.emptyMap(), cwd, homeDir) == null, "ls without path defaults to workspace");
            equal(null, Workspace.check("read", pathArg(""), cwd, homeDir), "empty read path resolves to workspace");
            check(Workspace.check("write", Collections.emptyMap(), cwd, homeDir) != null, "write requires path");
            check(Workspace.check("edit", Collections.emptyMap(), cwd, homeDir) != null, "edit requires path");
            check(Workspace.check("write", null, cwd, homeDir) != null, "missing args refuses required path");
            equal(null, Workspace.check("other", pathArg("/etc/passwd"), cwd, homeDir), "non-file tool not path-checked here");
        } finally {
            deleteTree(root);
        }
    }

    static Confirmations.Request request(String id, String tool, Object... pairs) {
        LinkedHashMap<String,Object> raw = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) raw.put((String) pairs[i], pairs[i + 1]);
        LinkedHashMap<String,String> canonical = Grants.canonicalArgs(raw);
        LinkedHashMap<String,String> display = new LinkedHashMap<>();
        for (Map.Entry<String,String> e : canonical.entrySet()) display.put(e.getKey(), Grants.display(e.getValue()));
        return new Confirmations.Request(id, tool, canonical, display);
    }

    static final class FakeClock implements Confirmations.Clock {
        long now = 1000;
        public long nowMs() { return now; }
    }

    static void confirmations() throws Exception {
        Path root = Files.createTempDirectory("agentlab-confirm-test-");
        try {
            Path workspace = root.resolve("workspace");
            Path home = root.resolve("home");
            Path outside = root.resolve("outside");
            Files.createDirectories(workspace);
            Files.createDirectories(home);
            Files.createDirectories(outside);
            write(outside.resolve("secret.txt"), "secret");
            String cwd = workspace.toRealPath().toString();
            String homeDir = home.toRealPath().toString();

            Store.Profile profile = new Store.Profile("p", "P", "", "prov", "m", "medium");
            profile.grants.put("read", "allow");
            profile.grants.put("write", "ask");
            profile.grants.put("ls", "allow");
            FakeClock clock = new FakeClock();
            final ArrayList<String> answers = new ArrayList<>();
            Confirmations q = new Confirmations(clock, new Confirmations.Responder() {
                public void answer(Confirmations.Request request, boolean allow, String reason) {
                    answers.add(request.id + ":" + allow + ":" + reason);
                }
            });

            Confirmations locked = new Confirmations(clock, (request, allow, reason) -> answers.add(request.id + ":" + allow + ":" + reason));
            for (String id : new String[]{"w1", "w2", "w3", "w4"}) {
                Confirmations.Request wake = request(id, "read", "path", "ok.txt");
                wake.forceConfirm = true;
                locked.enqueue(wake, profile, cwd, homeDir, 60);
            }
            check(!locked.deny(Collections.<String>emptyList(), "locked") && answers.isEmpty(), "nothing locked, nothing refused");
            check(locked.deny(Arrays.asList("w1", "w3"), "locked"), "locked commands are refused");
            equal(Arrays.asList("w1:false:locked", "w3:false:locked"), answers, "the shown and the queued one, without an answer");
            equal("w2", locked.pending().id, "the next other call is shown");
            locked.deny(Collections.singletonList("w4"), "locked");
            equal("w2", locked.pending().id, "refusing a queued one leaves the shown one");
            answers.clear();

            q.enqueue(request("r1", "read", "path", "ok.txt"), profile, cwd, homeDir, 60);
            equal(Collections.singletonList("r1:true:null"), answers, "Allow read runs immediately");
            check(!q.hasPending(), "Allow read leaves no pending confirmation");

            q.enqueue(request("r2", "read", "path", "../outside/secret.txt"), profile, cwd, homeDir, 60);
            equal(2, answers.size(), "outside path answers immediately");
            check(answers.get(1).startsWith("r2:false:") && answers.get(1).contains("workspace"), "Allow grant does not override workspace limit");
            check(!q.hasPending(), "outside path does not show a confirmation");

            profile.rules.add(new Store.Rule("write", Collections.singletonMap("path", Grants.canonical("../outside/secret.txt"))));
            q.enqueue(request("w-out", "write", "path", "../outside/secret.txt"), profile, cwd, homeDir, 60);
            check(answers.get(2).startsWith("w-out:false:") && answers.get(2).contains("workspace"), "matching rule does not override workspace limit");
            check(!q.hasPending(), "rule-matched outside path still refused without asking");
            profile.rules.clear();

            profile.rules.add(new Store.Rule("write", Collections.singletonMap("path", Grants.canonical("ok.txt"))));
            q.enqueue(request("w-rule", "write", "path", "ok.txt", "content", "free"), profile, cwd, homeDir, 60);
            equal("w-rule:true:null", answers.get(answers.size() - 1), "matching rule runs with unticked value free");
            check(!q.hasPending(), "matching rule does not ask");

            q.enqueue(request("w-ask", "write", "path", "other.txt", "content", "anything"), profile, cwd, homeDir, 60);
            check(q.hasPending() && "w-ask".equals(q.pending().id), "unmatched Ask grant waits for confirmation");
            equal(60000L, q.remainingMs(), "deadline starts at timeout");
            equal(60L, q.remainingSeconds(), "remaining seconds rounded up");
            int answeredBefore = answers.size();
            q.enqueue(request("w-queued", "write", "path", "third.txt"), profile, cwd, homeDir, 60);
            check(q.hasPending() && "w-ask".equals(q.pending().id), "queue keeps first pending request");
            equal(answeredBefore, answers.size(), "queued request does not answer while pending");

            clock.now += 10000;
            check(!q.tick(), "deadline not reached yet");
            check(q.hasPending() && "w-ask".equals(q.pending().id), "still waiting before deadline");
            equal(50000L, q.remainingMs(), "remaining time tracks elapsed clock");
            equal(50L, q.remainingSeconds(), "remaining seconds tracks elapsed clock");

            q.allowOnce();
            equal("w-ask:true:null", answers.get(answeredBefore), "Once allows the pending call");
            check(q.hasPending() && "w-queued".equals(q.pending().id), "queue advances to next Ask request");
            equal(60000L, q.remainingMs(), "next confirmation gets a fresh deadline");
            q.deny(Confirmations.DENY_REASON);
            equal("w-queued:false:The owner denied this call.", answers.get(answeredBefore + 1), "Deny refuses with reason");
            check(!q.hasPending(), "no pending after deny");

            answers.clear();
            clock.now = 100000;
            q.enqueue(request("t1", "write", "path", "one.txt"), profile, cwd, homeDir, 60);
            q.enqueue(request("t2", "read", "path", "ok.txt"), profile, cwd, homeDir, 60);
            check(q.hasPending() && "t1".equals(q.pending().id), "first Ask pending before timeout");
            clock.now += 59999;
            check(!q.tick(), "tick does not fire one millisecond early");
            clock.now += 1;
            check(q.tick(), "tick fires at deadline");
            equal("t1:false:" + Confirmations.TIMEOUT_REASON, answers.get(0), "timeout refuses and tells the agent no answer");
            equal("t2:true:null", answers.get(1), "queued request runs after timeout");
            check(!q.hasPending(), "no pending after timeout drain");

            answers.clear();
            q.clear();
            q.enqueue(request("s1", "write", "path", "one.txt"), profile, cwd, homeDir, 60);
            check(q.hasPending(), "Ask pending before session allow");
            q.allowForSession();
            equal("s1:true:null", answers.get(0), "For this session allows current call");
            q.enqueue(request("s2", "write", "path", "two.txt"), profile, cwd, homeDir, 60);
            equal("s2:true:null", answers.get(1), "For this session allows later call without asking");
            check(!q.hasPending(), "session allowance leaves no pending");
            q.enqueue(request("s-out", "write", "path", "../outside/secret.txt"), profile, cwd, homeDir, 60);
            check(answers.get(2).startsWith("s-out:false:") && answers.get(2).contains("workspace"), "session allowance does not override workspace limit");
            q.clear();
            answers.clear();
            q.enqueue(request("s3", "write", "path", "three.txt"), profile, cwd, homeDir, 60);
            check(q.hasPending() && "s3".equals(q.pending().id), "clear drops session allowances");
            q.deny(Confirmations.DENY_REASON);
            check(!q.tick(), "tick with no pending is false");
        } finally {
            deleteTree(root);
        }
    }

    static Confirmations.Request guardedRequest(String id, Store.Profile profile, String command, String ruleId, String reason) {
        LinkedHashMap<String,Object> raw = new LinkedHashMap<>();
        raw.put("command", command);
        LinkedHashMap<String,String> canonical = Grants.canonicalArgs(raw);
        LinkedHashMap<String,String> display = new LinkedHashMap<>();
        for (Map.Entry<String,String> e : canonical.entrySet()) display.put(e.getKey(), Grants.display(e.getValue()));
        return new Confirmations.Request(id, "bash", canonical, display, ruleId, reason);
    }

    static void guardConfirmations() throws Exception {
        Path root = Files.createTempDirectory("agentlab-guard-test-");
        try {
            Path workspace = root.resolve("workspace");
            Path home = root.resolve("home");
            Files.createDirectories(workspace);
            Files.createDirectories(home);
            String cwd = workspace.toRealPath().toString();
            String homeDir = home.toRealPath().toString();
            Store.Profile profile = new Store.Profile("p", "P", "", "prov", "m", "medium");
            profile.grants.put("bash", "allow");
            FakeClock clock = new FakeClock();
            final ArrayList<String> answers = new ArrayList<>();
            Confirmations q = new Confirmations(clock, new Confirmations.Responder() {
                public void answer(Confirmations.Request request, boolean allow, String reason) {
                    answers.add(request.id + ":" + allow + ":" + reason);
                }
            });

            q.enqueue(guardedRequest("g-allow", profile, "rm -rf ~", "guard.rm", "Dangerous"), profile, cwd, homeDir, 60);
            check(q.hasPending() && "g-allow".equals(q.pending().id), "guard hit asks even under Allow");
            check(q.pending().guarded(), "pending request carries its guard hit");
            q.allowOnce();
            equal("g-allow:true:null", answers.get(answers.size() - 1), "Run anyway allows that one call");
            check(!q.hasPending(), "no pending after Run anyway");

            profile.rules.add(new Store.Rule("bash", Collections.singletonMap("command", Grants.canonical("echo hi"))));
            q.enqueue(guardedRequest("g-rule", profile, "echo hi", "guard.rm", "Dangerous"), profile, cwd, homeDir, 60);
            check(q.hasPending() && "g-rule".equals(q.pending().id), "guard hit asks even under a matching rule");
            q.deny(Confirmations.DENY_REASON);
            equal("g-rule:false:" + Confirmations.DENY_REASON, answers.get(answers.size() - 1), "Deny refuses the guarded call");
            check(!q.hasPending(), "no pending after Deny");

            profile.rules.clear();
            profile.grants.put("bash", "ask");
            q.enqueue(request("s-ordinary", "bash", "command", "echo hi"), profile, cwd, homeDir, 60);
            check(q.hasPending(), "ordinary bash Ask waits");
            q.allowForSession();
            q.enqueue(guardedRequest("g-session", profile, "echo hi", "guard.rm", "Dangerous"), profile, cwd, homeDir, 60);
            check(q.hasPending() && "g-session".equals(q.pending().id), "guard hit asks even after For this session");
            clock.now += 60000;
            check(q.tick(), "guarded confirmation still times out");
            equal("g-session:false:" + Confirmations.TIMEOUT_REASON, answers.get(answers.size() - 1), "timeout refuses a guarded call");

            profile.grants.remove("bash");
            q.enqueue(guardedRequest("g-off", profile, "echo hi", "guard.rm", "Dangerous"), profile, cwd, homeDir, 60);
            String last = answers.get(answers.size() - 1);
            check(last.startsWith("g-off:false:") && last.contains("granted"), "guard hit on an ungranted tool is blocked without asking");
            check(!q.hasPending(), "ungranted guard hit leaves no pending confirmation");
        } finally {
            deleteTree(root);
        }
    }

    static void freshSheetIgnoresTaps() {
        check(!Confirmations.takesTaps(1000, 1000), "a new sheet ignores a tap");
        check(!Confirmations.takesTaps(1000, 999 + Confirmations.TAP_GUARD_MS), "and a double tap's second half");
        check(Confirmations.takesTaps(1000, 1000 + Confirmations.TAP_GUARD_MS), "then it takes taps");
    }

    static void guardPayloadParsing() {
        equal(null, Grants.guardFields(false, null), "absent guard claim means unguarded");
        LinkedHashMap<String,Object> valid = new LinkedHashMap<>();
        valid.put("ruleId", "secret.deny-path");
        valid.put("reason", "Blocked");
        String[] fields = Grants.guardFields(true, valid);
        equal("secret.deny-path", fields[0], "guard rule id parsed");
        equal("Blocked", fields[1], "guard reason parsed");
        for (Object bad : new Object[]{null, "text", Arrays.asList("a", "b"), Collections.emptyMap(),
                Collections.singletonMap("ruleId", "x"), Collections.singletonMap("ruleId", 7L),
                new LinkedHashMap<String,Object>(valid) {{ put("reason", 9L); }}}) {
            boolean rejected = false;
            try { Grants.guardFields(true, bad); } catch (IllegalArgumentException expected) { rejected = true; }
            check(rejected, "malformed guard claim is rejected: " + bad);
        }
    }

    static void catalog() {
        equal("allow", Grants.tool("ask").defaultLevel(), "ask is Allow on new profiles");
        equal("allow", Grants.tool("todo").defaultLevel(), "todo is Allow on new profiles");
        equal("allow", Grants.tool("search_sessions").defaultLevel(), "session search is Allow on new profiles");
        equal("allow", Grants.tool("read_session").defaultLevel(), "session read is Allow on new profiles");
        equal("ask", Grants.tool("bash").defaultLevel(), "bash defaults to Ask");
        check(Grants.tool("bash").write, "bash is a changing tool");
        equal("Shell", Grants.tool("bash").area, "bash is in the Shell area");
        equal(1, Grants.areaTools("Shell", null).size(), "the Shell area holds bash");
        check(!Grants.defaultGrants().containsKey("bash"), "bash is off until granted");
        check(Grants.areas().contains("Sessions"), "the Sessions grant area exists");
        equal(2, Grants.areaTools("Sessions", null).size(), "both session tools are in the Sessions area");
        Store.Profile profile = new Store.Profile("p", "P", "", "prov", "m", "medium");
        for (String tool : new String[]{"ask", "todo", "search_sessions", "read_session"})
            profile.grants.put(tool, Grants.tool(tool).defaultLevel());
        for (String tool : new String[]{"ask", "todo", "search_sessions", "read_session"})
            equal(Grants.ALLOW, Grants.check(profile, tool, Collections.emptyMap(), null).action, tool + " runs without a confirmation by default");
        profile.grants.remove("todo");
        equal(Grants.BLOCK, Grants.check(profile, "todo", Collections.emptyMap(), null).action, "a tool without a grant is blocked");
        check(!Grants.grantedTools(profile).contains("todo"), "todo is not exposed without its grant");
        profile.grants.put("todo", Grants.tool("todo").defaultLevel());
        check(Grants.grantedTools(profile).contains("todo"), "todo is exposed with its grant");
        profile.grants.put("bash", "ask");
        equal(Grants.ASK, Grants.check(profile, "bash", Collections.singletonMap("command", Grants.canonical("ls")), null).action, "bash Ask asks");
        profile.grants.put("bash", "allow");
        equal(Grants.ALLOW, Grants.check(profile, "bash", Collections.singletonMap("command", Grants.canonical("ls")), null).action, "bash Allow allows");
    }

    public static void main(String[] args) throws Exception {
        workspaceConfinement();
        confirmations();
        guardConfirmations();
        guardPayloadParsing();
        freshSheetIgnoresTaps();
        catalog();
        System.out.println("PASS: " + checks + " checks");
    }
}
