package nl.fiechtor.agent;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public class BuilderTest {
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
        int failAtCommit = -1;
        public String get(String key, String def) { return map.containsKey(key) ? map.get(key) : def; }
        public void commit(Map<String,String> puts, Set<String> removals) {
            commits++;
            if (commits == failAtCommit) throw new IllegalStateException("commit failed");
            for (String k : removals) map.remove(k);
            map.putAll(puts);
        }
    }
    static final class Secrets implements Store.Secrets {
        public String[] encrypt(String value) {
            return new String[]{"iv", Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8))};
        }
        public String decrypt(String iv, String data) {
            return new String(Base64.getDecoder().decode(data), StandardCharsets.UTF_8);
        }
    }
    static Store load(Bytes bytes) { return Store.load(bytes, new Secrets(), null); }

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
    static void write(File file, String text) throws IOException {
        file.getParentFile().mkdirs();
        try (Writer out = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) { out.write(text); }
    }
    static File skill(File parent, String folder, String name, String description, String body) throws IOException {
        File dir = new File(parent, folder);
        write(new File(dir, "SKILL.md"), "---\nname: " + name + "\ndescription: " + description + "\n---\n\n" + body);
        return dir;
    }
    static File tempDir(File parent, String prefix) throws IOException {
        File dir = new File(parent, prefix + "-" + UUID.randomUUID());
        if (!dir.mkdirs()) throw new IOException("could not make " + dir);
        return dir;
    }

    public static void main(String[] args) throws Exception {
        File tmp = Files.createTempDirectory("agentlab-builder-test").toFile();
        try {
            builderProfile();
            upgradeExistingBuilderName(tmp);
            builderToolsAndWorkspace(tmp);
            submissionReadability(tmp);
            proposalValidation(tmp);
            proposalDescriptionsAndDependencies(tmp);
            proposalStorage(tmp);
            proposalApply(tmp);
            pendingSkillPlans(tmp);
        } finally {
            Quarantine.deleteTree(tmp);
        }
        System.out.println("BuilderTest: " + checks + " checks passed.");
    }

    static void builderProfile() throws Exception {
        Bytes bytes = new Bytes();
        Store store = load(bytes);
        Store.Profile builder = store.findProfile(Builder.ID);
        check(builder != null, "fresh store has the built-in Builder");
        equal("Builder", builder.name, "Builder name");
        check(!builder.grants.containsKey("bash"), "Builder starts without shell");
        equal("allow", builder.grants.get("read"), "Builder has ordinary read grants");
        check(store.activeProfileId.isEmpty(), "fresh install has no active profile");
        check(Grants.grantedTools(builder).contains(Builder.SUBMIT_SKILL), "Builder exposes its own tools");
        check(Grants.grantedTools(builder).contains(Builder.PROPOSE_CHANGES), "Builder exposes proposal tool");

        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk");
        Store.Profile work = store.addProfile("Work", "", provider.id, "model-1", "high", Grants.defaultGrants());
        equal(provider.id, builder.providerId, "Builder takes the first profile's provider when it had none");
        equal("model-1", builder.model, "Builder takes the first profile's model when it had none");
        equal(work.id, store.activeProfileId, "first added profile becomes active");
        check(!Grants.grantedTools(work).contains(Builder.SUBMIT_SKILL), "another profile does not get Builder tools");
        equal(Grants.BLOCK, Grants.check(work, Builder.SUBMIT_SKILL, Collections.<String,String>emptyMap(), null).action,
            "another profile is blocked from a Builder tool");
        work.grants.put(Builder.SUBMIT_SKILL, "allow");
        equal(Grants.BLOCK, Grants.check(work, Builder.SUBMIT_SKILL, Collections.<String,String>emptyMap(), null).action,
            "even a stored grant cannot let another profile use a Builder tool");
        equal(Grants.ALLOW, Grants.check(builder, Builder.SUBMIT_SKILL, Collections.<String,String>emptyMap(), null).action,
            "Builder's own tool needs no grant");
        boolean rejected = false;
        try { store.setGrant(work.id, Builder.SUBMIT_SKILL, "allow"); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "Builder tool cannot be granted through the store");
        rejected = false;
        try { store.addProfile("Second", "", provider.id, "m", "medium",
                Collections.singletonMap(Builder.PROPOSE_CHANGES, "allow")); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "Builder tool cannot be added as an initial grant");

        equal("Builder", builder.name, "Builder keeps its name");
        rejected = false;
        try { store.updateProfile(Builder.ID, "MyBuilder", "x", provider.id, "m", "low"); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "Builder cannot be renamed");
        store.updateProfile(Builder.ID, "Builder", "Custom Builder prompt", provider.id, "model-2", "low");
        Store reloaded = load(bytes);
        Store.Profile again = reloaded.findProfile(Builder.ID);
        equal("Custom Builder prompt", again.systemPrompt, "Builder prompt can change");
        equal("model-2", again.model, "Builder model can change");
        equal("low", again.thinking, "Builder thinking can change");
        rejected = false;
        try { reloaded.removeProfile(Builder.ID); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "Builder cannot be deleted");
        rejected = false;
        try { reloaded.addProfile("builder", "", provider.id, "m", "medium"); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "another profile cannot take the Builder name");
        check(reloaded.activeProfile() != null && !Builder.isBuiltin(reloaded.activeProfile()),
            "Builder never takes over the default active profile");
    }

    static void upgradeExistingBuilderName(File tmp) throws Exception {
        Bytes bytes = new Bytes();
        bytes.map.put("schema", "3");
        bytes.map.put("provider_ids", "p");
        bytes.map.put("provider.p.preset", "Custom");
        bytes.map.put("provider.p.base", "https://a/v1");
        bytes.map.put("profile_ids", "f,g");
        bytes.map.put("profile.f.name", "Builder");
        bytes.map.put("profile.f.prompt", "Keep me");
        bytes.map.put("profile.f.provider", "p");
        bytes.map.put("profile.f.model", "m");
        bytes.map.put("profile.g.name", "Other");
        bytes.map.put("profile.g.provider", "p");
        bytes.map.put("profile.g.model", "m2");
        bytes.map.put("active_profile", "f");
        Store store = load(bytes);
        Store.Profile built = store.findProfile(Builder.ID);
        check(built != null, "upgrade adds the built-in Builder");
        Store.Profile existing = store.findProfile("f");
        check(existing != null, "existing profile survives");
        equal("Builder (2)", existing.name, "existing user profile named Builder is renamed to a free name");
        equal("Keep me", existing.systemPrompt, "renamed existing profile keeps its prompt");
        equal("m", existing.model, "renamed existing profile keeps its model");
        equal("f", store.activeProfileId, "renamed existing profile stays active");
        equal("p", built.providerId, "built-in Builder takes the provider");
        equal(Builder.DEFAULT_PROMPT, built.systemPrompt, "built-in Builder keeps its own default prompt");
        store.updateProfile("f", "Builder (2)", "Keep me", "p", "m3", "high");
        Store again = load(bytes);
        equal("Builder (2)", again.findProfile("f").name, "renamed profile can be saved");
        equal("m3", again.findProfile("f").model, "saved change persists");
        equal(Builder.NAME, again.findProfile(Builder.ID).name, "built-in Builder still holds its fixed name");
        // Another existing collision gets the next free suffix.
        Bytes second = new Bytes();
        second.map.put("schema", "3");
        second.map.put("provider_ids", "p");
        second.map.put("profile_ids", "f1,f2");
        for (String id : new String[]{"f1", "f2"}) {
            second.map.put("profile." + id + ".name", id.equals("f1") ? "builder" : "Builder (2)");
            second.map.put("profile." + id + ".provider", "p");
            second.map.put("profile." + id + ".model", "m");
        }
        Store renamed = load(second);
        equal("builder (3)", renamed.findProfile("f1").name, "lowercase builder collision skips taken (2) and gets (3)");
    }

    static void builderToolsAndWorkspace(File tmp) throws Exception {
        File workspace = tempDir(tmp, "workspace");
        File home = tempDir(tmp, "home");
        File outside = tempDir(tmp, "outside");
        File draft = new File(workspace, "draft");
        write(new File(draft, "SKILL.md"), "---\nname: draft-skill\ndescription: Draft\n---\n");
        write(new File(outside, "SKILL.md"), "---\nname: outside\ndescription: Outside\n---\n");
        Files.createSymbolicLink(new File(workspace, "link").toPath(), outside.toPath());

        File found = Builder.skillFolder(workspace.getCanonicalPath(), home.getCanonicalPath(), "draft");
        equal(draft.getCanonicalPath(), found.getCanonicalPath(), "relative draft folder resolves inside workspace");
        refused(() -> Builder.skillFolder(workspace.getCanonicalPath(), home.getCanonicalPath(), "../outside"),
            "escaping folder refused");
        refused(() -> Builder.skillFolder(workspace.getCanonicalPath(), home.getCanonicalPath(), outside.getAbsolutePath()),
            "absolute outside folder refused");
        refused(() -> Builder.skillFolder(workspace.getCanonicalPath(), home.getCanonicalPath(), "link"),
            "symlinked folder refused");
        refused(() -> Builder.skillFolder(workspace.getCanonicalPath(), home.getCanonicalPath(), "missing"),
            "missing folder refused");
        refused(() -> Builder.skillFolder(workspace.getCanonicalPath(), home.getCanonicalPath(), " "),
            "blank folder refused");

        String payload = "{\"tool\":\"submit_skill\",\"params\":{\"path\":\"draft\",\"reason\":\"Useful\"}}";
        BuilderTools.Request submit = BuilderTools.parse(payload, workspace.getCanonicalPath(), home.getCanonicalPath());
        equal(Builder.SUBMIT_SKILL, submit.tool, "submit payload parsed");
        equal("Useful", submit.reason, "submit reason parsed");
        equal("draft", submit.folder.getName(), "submit folder parsed");
        refused(() -> BuilderTools.parse("{\"tool\":\"submit_skill\",\"params\":{\"path\":\"draft\"}}",
            workspace.getCanonicalPath(), home.getCanonicalPath()), "missing reason refused");
        refused(() -> BuilderTools.parse("{\"tool\":\"submit_skill\",\"params\":{\"path\":\"../outside\",\"reason\":\"x\"}}",
            workspace.getCanonicalPath(), home.getCanonicalPath()), "outside payload refused");
        refused(() -> BuilderTools.parse("{\"tool\":\"unknown\",\"params\":{}}",
            workspace.getCanonicalPath(), home.getCanonicalPath()), "unknown tool refused");
        refused(() -> BuilderTools.parse("not json", workspace.getCanonicalPath(), home.getCanonicalPath()),
            "invalid payload refused");

        String proposalPayload = "{\"tool\":\"propose_profile_changes\",\"params\":{\"reason\":\"Better\",\"changes\":[{\"type\":\"remove_skill\",\"skill\":\"x\"}]}}";
        BuilderTools.Request propose = BuilderTools.parse(proposalPayload, workspace.getCanonicalPath(), home.getCanonicalPath());
        equal(Builder.PROPOSE_CHANGES, propose.tool, "proposal payload parsed");
        equal(1, propose.changes.size(), "proposal changes list parsed");
        refused(() -> BuilderTools.parse("{\"tool\":\"propose_profile_changes\",\"params\":{\"reason\":\"x\"}}",
            workspace.getCanonicalPath(), home.getCanonicalPath()), "proposal without changes refused");
        check(BuilderTools.ok("line\n\"quoted\"").contains("\\n"), "response JSON escapes newlines");
        check(!BuilderTools.error("bad").startsWith("{\"ok\":true"), "error response is not ok");
    }

    static void submissionReadability(File tmp) throws Exception {
        Bytes bytes = new Bytes();
        Store store = load(bytes);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk");
        store.addProfile("Work", "", provider.id, "m", "medium", Grants.defaultGrants());
        SkillLibrary library = new SkillLibrary(store, tempDir(tmp, "readable-store"));
        File valid = skill(tempDir(tmp, "readable-valid"), "valid-skill", "valid-skill", "Valid", "Body");
        equal(null, Skills.submissionProblem(valid), "small text skill is readable");
        File big = skill(tempDir(tmp, "readable-big"), "big-skill", "big-skill", "Big", "Body");
        write(new File(big, "scripts/run.sh"), new String(new char[Skills.PREVIEW_LIMIT + 1]).replace('\0', 'x'));
        check(Skills.submissionProblem(big).contains("scripts/run.sh"), "oversize file is refused and named");
        SkillLibrary.Staged bigStaged = library.stage(big, "big-skill");
        String bigError = refused(() -> library.checkSubmission(bigStaged), "oversize submission refused");
        check(bigError.contains("too large") && bigError.contains("run.sh"), "checkSubmission names oversize file: " + bigError);
        bigStaged.discard();
        String submitError = refused(() -> library.submitPending("", big, "big-skill", "try"), "oversize submitPending refused");
        check(submitError.contains("run.sh"), "submitPending names oversize file: " + submitError);
        File binary = skill(tempDir(tmp, "readable-bin"), "bin-skill", "bin-skill", "Bin", "Body");
        write(new File(binary, "scripts/run.sh"), "echo ok\0echo hidden\n");
        check(Skills.submissionProblem(binary).contains("scripts/run.sh"), "NUL file is refused and named");
        check(Skills.submissionProblem(binary).contains("binary"), "NUL file error says binary or unreadable");
        File tooMany = skill(tempDir(tmp, "readable-many"), "many-skill", "many-skill", "Many", "Body");
        for (int i = 0; i < Skills.MAX_PENDING_FILES; i++) write(new File(tooMany, "notes/" + i + ".txt"), "x");
        check(Skills.submissionProblem(tooMany).contains("at most " + Skills.MAX_PENDING_FILES), "too many files refused");
        File tooBig = skill(tempDir(tmp, "readable-total"), "total-skill", "total-skill", "Total", "Body");
        char[] chunk = new char[60000];
        Arrays.fill(chunk, 'x');
        for (int i = 0; i < 9; i++) write(new File(tooBig, "data/" + i + ".txt"), new String(chunk));
        check(Skills.submissionProblem(tooBig).contains("total"), "total bytes over the bound refused");
        equal(0, library.pending().size(), "refused submission leaves no pending skill");
    }

    static void proposalValidation(File tmp) throws Exception {
        Bytes bytes = new Bytes();
        Store store = load(bytes);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk");
        Store.Profile work = store.addProfile("Work", "Be brief.", provider.id, "model-1", "medium", Grants.defaultGrants());
        Store.Skill skill = new SkillLibrary(store, tempDir(tmp, "store"))
            .addByHand(skill(tempDir(tmp, "s"), "writer", "writer", "Writes things", "Use it."), "writer");
        McpServers.Server server = store.addServer("ha", "https://a.example/mcp", Collections.<String,String>emptyMap());

        Proposals.Proposal good = Proposals.create(store, "Make research profile", Arrays.<Object>asList(
            change("create_profile", "name", "Research", "provider", provider.id, "model", "model-2"),
            change("set_grant", "profile", "Research", "tool", "write", "level", "ask"),
            change("add_rule", "profile", "Research", "tool", "write", "args", map("path", "notes.md")),
            change("pick_skill", "profile", "Research", "skill", "writer"),
            change("pick_server", "profile", "Research", "server", "ha")
        ));
        equal(5, good.changes.size(), "good proposal keeps all changes");
        equal("Research", good.changes.get(0).name, "create change name");
        equal(provider.id, good.changes.get(0).provider, "create change provider resolved to id");
        equal(skill.id, good.changes.get(3).skill, "skill resolved to id");
        equal(server.id, good.changes.get(4).server, "server resolved to id");
        equal("\"notes.md\"", good.changes.get(2).args.get("path"), "rule argument canonicalized");

        String ruleOnAllow = refused(() -> Proposals.create(store, "Bad", Arrays.<Object>asList(
            change("set_grant", "profile", "Work", "tool", "write", "level", "allow"),
            change("add_rule", "profile", "Work", "tool", "write", "args", map("path", "x"))
        )), "rule on Allow grant refused");
        check(ruleOnAllow.contains("Ask"), "rule error mentions Ask");
        refused(() -> Proposals.create(store, "Bad", Arrays.<Object>asList(
            change("add_rule", "profile", "Work", "tool", "bash", "args", map("command", "ls"))
        )), "rule on ungranted tool refused");
        refused(() -> Proposals.create(store, "Bad", Arrays.<Object>asList(
            change("delete_profile", "profile", "self")
        )), "deleting Builder refused").contains("Builder");
        refused(() -> Proposals.create(store, "Bad", Arrays.<Object>asList(
            change("edit_profile", "profile", "Builder", "name", "Bob")
        )), "renaming Builder refused");
        refused(() -> Proposals.create(store, "Bad", Arrays.<Object>asList(
            change("create_profile", "name", "Work", "provider", provider.id, "model", "m")
        )), "creating duplicate name refused");
        refused(() -> Proposals.create(store, "Bad", Arrays.<Object>asList(
            change("set_grant", "profile", "Work", "tool", "write", "level", "allow"),
            change("set_grant", "profile", "Work", "tool", "write", "level", "ask")
        )), "duplicate grant change refused");
        refused(() -> Proposals.create(store, "Bad", Arrays.<Object>asList(
            change("edit_profile", "profile", "Work", "model", "m2"),
            change("delete_profile", "profile", "Work")
        )), "edit plus delete conflict refused");
        refused(() -> Proposals.create(store, "Bad", Arrays.<Object>asList(
            change("delete_profile", "profile", "Work"),
            change("edit_profile", "profile", "Work", "model", "m2")
        )), "delete plus edit conflict refused");
        refused(() -> Proposals.create(store, "Bad", Arrays.<Object>asList(
            change("set_grant", "profile", "Work", "tool", "nope", "level", "allow")
        )), "unknown tool refused");
        refused(() -> Proposals.create(store, "Bad", Arrays.<Object>asList(
            change("pick_skill", "profile", "Work", "skill", "missing")
        )), "unknown skill refused");
        refused(() -> Proposals.create(store, "Bad", Arrays.<Object>asList(
            change("pick_server", "profile", "Work", "server", "missing")
        )), "unknown MCP server refused");
        refused(() -> Proposals.create(store, "Bad", Arrays.<Object>asList(
            change("set_grant", "profile", "Work", "tool", Builder.SUBMIT_SKILL, "level", "allow")
        )), "granting a Builder tool refused");
        refused(() -> Proposals.create(store, "Bad", Arrays.<Object>asList(
            change("edit_profile", "profile", "Work", "thinking", "huge")
        )), "invalid thinking level refused");
        refused(() -> Proposals.create(store, "Bad", Arrays.<Object>asList(
            change("edit_profile", "profile", "Work")
        )), "empty edit refused");

        // Rules can target a tool on a new profile with the default Ask grant (write).
        // MCP tools must belong to a server this profile picks, including picks made in the proposal.
        store.setServerTools(server.id, Arrays.asList(new McpServers.Tool("forecast", "Forecast a place")));
        store.setProfileServers(work.id, Arrays.asList(server.id));
        Proposals.Proposal mcpGood = Proposals.create(store, "MCP grant", Arrays.<Object>asList(
            change("set_grant", "profile", "Work", "tool", "mcp__ha__forecast", "level", "ask")));
        equal(1, mcpGood.changes.size(), "grant on a picked server's tool is accepted");
        Proposals.Proposal mcpNew = Proposals.create(store, "MCP new", Arrays.<Object>asList(
            change("create_profile", "name", "MCP New", "provider", provider.id, "model", "m"),
            change("pick_server", "profile", "MCP New", "server", "ha"),
            change("set_grant", "profile", "MCP New", "tool", "mcp__ha__forecast", "level", "ask"),
            change("add_rule", "profile", "MCP New", "tool", "mcp__ha__forecast",
                "args", map("place", "home"))));
        equal(4, mcpNew.changes.size(), "MCP grant and rule on a server picked in the same proposal are accepted");
        refused(() -> Proposals.create(store, "Bad MCP", Arrays.<Object>asList(
            change("set_grant", "profile", "Work", "tool", "mcp__nope__tool", "level", "ask")
        )), "unknown MCP tool refused").contains("MCP server");
        store.setGrant(work.id, "mcp__ha__forecast", "ask");
        refused(() -> Proposals.create(store, "Bad unpick", Arrays.<Object>asList(
            change("unpick_server", "profile", "Work", "server", "ha"),
            change("add_rule", "profile", "Work", "tool", "mcp__ha__forecast", "args", map("place", "home"))
        )), "rule after unpicking its server refused").contains("MCP server");
        store.addProfile("Temp", "", provider.id, "m4", "medium");
        refused(() -> Proposals.create(store, "Double rename", Arrays.<Object>asList(
            change("edit_profile", "profile", "Work", "name", "Same Name"),
            change("edit_profile", "profile", "Temp", "name", "Same Name")
        )), "two renames to one name refused").contains("two profiles");
        refused(() -> Proposals.create(store, "Conflict server", Arrays.<Object>asList(
            change("pick_server", "profile", "Work", "server", "ha"),
            change("unpick_server", "profile", "Work", "server", "ha")
        )), "picking and unpicking a server refused");
        refused(() -> Proposals.create(store, "Conflict skill", Arrays.<Object>asList(
            change("pick_skill", "profile", "Work", "skill", "writer"),
            change("unpick_skill", "profile", "Work", "skill", "writer")
        )), "picking and unpicking a skill refused");

        // Visible text keeps line breaks and shows hidden characters instead of dropping them.
        equal("a\\u202eb\nc", Proposals.visibleText("a\u202eb\nc"), "hidden bidi char is shown as an escape");
        equal("line1\nline2", Proposals.ruleValueText(Grants.canonical("line1\nline2")), "rule value text keeps line breaks");
        check(Proposals.ruleValueText(Grants.canonical("a\u202eb")).contains("\\u202e"), "rule value shows hidden characters");
        check(Proposals.defaultGrantsText().contains("read Allow"), "default grants text lists read Allow");
        check(Proposals.defaultGrantsText().contains("write Ask"), "default grants text lists write Ask");
        check(!Proposals.defaultGrantsText().contains("bash"), "default grants text does not list bash");

        Proposals.Proposal defaultRule = Proposals.create(store, "Default rule", Arrays.<Object>asList(
            change("create_profile", "name", "Fresh", "provider", "OpenRouter", "model", "m3"),
            change("add_rule", "profile", "Fresh", "tool", "write", "args", map("path", "a.txt"))
        ));
        equal(2, defaultRule.changes.size(), "default Ask rule accepted on new profile");
        equal(1, defaultRule.changes.get(1).dependsOn.size(), "rule on a new profile depends on its create change");
        check(defaultRule.changes.get(1).dependsOn.contains(0), "rule depends on the create change, not a missing grant change");

        // Existing rule deletion must match a stored rule.
        Map<String,String> args = new LinkedHashMap<>();
        args.put("path", Grants.canonical("a.txt"));
        store.addRule(work.id, "write", args);
        Proposals.Proposal deleteRule = Proposals.create(store, "Delete rule", Arrays.<Object>asList(
            change("delete_rule", "profile", "Work", "tool", "write", "args", map("path", "a.txt"))
        ));
        equal(1, deleteRule.changes.size(), "delete existing rule accepted");
        equal(work.id, deleteRule.changes.get(0).profile, "delete rule resolves profile");
        refused(() -> Proposals.create(store, "Bad", Arrays.<Object>asList(
            change("delete_rule", "profile", "Work", "tool", "write", "args", map("path", "missing.txt"))
        )), "deleting missing rule refused");
    }

    static void proposalDescriptionsAndDependencies(File tmp) throws Exception {
        Bytes bytes = new Bytes();
        Store store = load(bytes);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk");
        Store.Profile work = store.addProfile("Work", "", provider.id, "m", "medium", Grants.defaultGrants());
        store.addProfile("Temp", "", provider.id, "m2", "low", Grants.defaultGrants());
        SkillLibrary library = new SkillLibrary(store, tempDir(tmp, "desc-store"));
        Store.Skill writer = library.addByHand(skill(tempDir(tmp, "desc-s"), "writer", "writer", "Writes", "Do it"), "writer");
        library.addByHand(skill(tempDir(tmp, "desc-s2"), "other", "other", "Other skill", "Do it too"), "other");
        Proposals.Proposal p = Proposals.create(store, "Tidy up", Arrays.<Object>asList(
            change("create_profile", "name", "New", "provider", provider.id, "model", "m3", "thinking", "high"),
            change("set_grant", "profile", "New", "tool", "write", "level", "ask"),
            change("add_rule", "profile", "New", "tool", "write", "args", map("path", "plan.md")),
            change("set_grant", "profile", "Work", "tool", "read", "level", "allow"),
            change("delete_profile", "profile", "Temp"),
            change("edit_profile", "profile", "Work", "systemPrompt", "Change it"),
            change("pick_skill", "profile", "New", "skill", "other"),
            change("remove_skill", "skill", "writer")
        ));
        // create is 0, grant for new profile is 1, rule is 2, pick is 6.
        check(p.changes.get(1).dependsOn.contains(0), "new profile grant depends on create");
        check(p.changes.get(2).dependsOn.contains(0) && p.changes.get(2).dependsOn.contains(1),
            "new profile rule depends on create and its grant");
        check(p.changes.get(6).dependsOn.contains(0), "new profile skill pick depends on create");
        check(p.changes.get(3).dependsOn.isEmpty(), "existing profile grant has no dependency");
        check(Proposals.dependencyLabel(p, 2).contains("set grant"), "dependency label names prerequisite");

        LinkedHashSet<Integer> all = new LinkedHashSet<>();
        for (int i = 0; i < p.changes.size(); i++) all.add(i);
        LinkedHashSet<Integer> withoutGrant = Proposals.effectiveSelection(p, setWithout(all, 1));
        check(!withoutGrant.contains(2), "unticking grant drops dependent rule");
        check(withoutGrant.contains(0) && withoutGrant.contains(6), "other changes remain");
        LinkedHashSet<Integer> withoutCreate = Proposals.effectiveSelection(p, setWithout(all, 0));
        check(!withoutCreate.contains(1) && !withoutCreate.contains(2) && !withoutCreate.contains(6),
            "unticking create drops all changes on the new profile");
        check(withoutCreate.contains(3) && withoutCreate.contains(4), "existing profile changes remain");

        check(Proposals.describe(p.changes.get(0), store).contains("New"), "create description names profile");
        check(Proposals.describe(p.changes.get(2), store).contains("write rule"), "rule description names tool and rule");
        check(Proposals.describe(p.changes.get(4), store).contains("Temp"), "delete description names profile");
        check(Proposals.describe(p.changes.get(7), store).contains("writer"), "remove skill description names skill");
        check(Proposals.risk(p.changes.get(2), store) != null, "rule is marked risky");
        check(Proposals.risk(p.changes.get(3), store) != null
            && Proposals.risk(p.changes.get(3), store).contains("without asking"), "Allow grant is risky");
        check(Proposals.risk(p.changes.get(4), store) != null, "deleting a profile is risky");
        check(Proposals.risk(p.changes.get(5), store) != null, "changing the system prompt is risky");
        check(Proposals.risk(p.changes.get(7), store) != null, "removing a skill is risky");
        check(Proposals.risk(p.changes.get(1), store) == null, "Ask grant is not marked risky");
        Proposals.Proposal bashAsk = Proposals.create(store, "Shell", Arrays.<Object>asList(
            change("set_grant", "profile", work.id, "tool", "bash", "level", "ask")));
        Proposals.Proposal bashAllow = Proposals.create(store, "Shell allow", Arrays.<Object>asList(
            change("set_grant", "profile", work.id, "tool", "bash", "level", "allow")));
        check(Proposals.risk(bashAsk.changes.get(0), store).contains("trusted"), "bash grant warns shell is trusted");
        check(Proposals.risk(bashAllow.changes.get(0), store).contains("trusted"), "bash Allow warns shell is trusted");
        store.setGrant(work.id, "write", "ask");
        store.addRule(work.id, "write", Collections.singletonMap("path", "\"a.txt\""));
        store.setGrant(work.id, "write", "off");
        Proposals.Proposal thaw = Proposals.create(store, "Write again", Arrays.<Object>asList(
            change("set_grant", "profile", work.id, "tool", "write", "level", "ask")));
        check(Proposals.risk(thaw.changes.get(0), store).contains("saved rules"), "Ask warns that frozen rules work again");
    }

    static LinkedHashSet<Integer> setWithout(LinkedHashSet<Integer> source, int skip) {
        LinkedHashSet<Integer> out = new LinkedHashSet<>(source);
        out.remove(skip);
        return out;
    }

    static void proposalStorage(File tmp) throws Exception {
        Bytes bytes = new Bytes();
        Store store = load(bytes);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk");
        Store.Profile work = store.addProfile("Work", "Old", provider.id, "m", "medium", Grants.defaultGrants());
        store.addProfile("Temp", "", provider.id, "m2", "low", Grants.defaultGrants());
        SkillLibrary library = new SkillLibrary(store, tempDir(tmp, "storage-store"));
        Store.Skill writer = library.addByHand(skill(tempDir(tmp, "st1"), "writer", "writer", "Writes", "body"), "writer");
        Store.Skill old = library.addByHand(skill(tempDir(tmp, "st2"), "old", "old", "Old", "body"), "old");
        store.setProfileSkills(work.id, Arrays.asList(old.id));
        McpServers.Server server = store.addServer("ha", "https://a.example/mcp", Collections.<String,String>emptyMap());
        Proposals.Proposal p = Proposals.create(store, "Add rule line\nsecond line", Arrays.<Object>asList(
            change("create_profile", "name", "Research", "provider", provider.id, "model", "rm",
                "systemPrompt", "Do research.", "thinking", "high"),
            change("edit_profile", "profile", "Work", "systemPrompt", "New text", "model", "m3", "thinking", "low"),
            change("set_grant", "profile", "Work", "tool", "bash", "level", "ask"),
            change("add_rule", "profile", "Work", "tool", "bash", "args", map("command", "ls -la", "n", 2)),
            change("pick_skill", "profile", "Research", "skill", "writer"),
            change("pick_server", "profile", "Research", "server", "ha"),
            change("remove_skill", "skill", "old"),
            change("delete_profile", "profile", "Temp")
        ));
        int before = bytes.commits;
        store.addProposal(p);
        equal(before + 1, bytes.commits, "adding a proposal is one commit");
        check(p.changes.get(3).dependsOn.contains(2), "stored proposal records rule dependency");
        refused(() -> store.addProposal(p), "duplicate proposal id refused");
        Store reloaded = load(bytes);
        Proposals.Proposal again = reloaded.findProposal(p.id);
        check(again != null, "proposal survives reload");
        equal("Add rule line\nsecond line", again.reason, "proposal reason survives reload");
        equal(8, again.changes.size(), "proposal changes survive reload");
        equal("Research", again.changes.get(0).name, "created profile name survives reload");
        equal("Do research.", again.changes.get(0).systemPrompt, "created profile prompt survives reload");
        equal("high", again.changes.get(0).thinking, "created profile thinking survives reload");
        equal("New text", again.changes.get(1).systemPrompt, "edited prompt survives reload");
        equal("m3", again.changes.get(1).model, "edited model survives reload");
        check(again.changes.get(1).has("thinking"), "edited field presence survives reload");
        equal("ask", again.changes.get(2).level, "grant level survives reload");
        check("\"ls -la\"".equals(again.changes.get(3).args.get("command")), "rule args survive canonical form");
        equal("2", again.changes.get(3).args.get("n"), "numeric rule arg survives canonical form");
        equal(writer.id, again.changes.get(4).skill, "skill pick id survives reload");
        equal(server.id, again.changes.get(5).server, "server pick id survives reload");
        equal(old.id, again.changes.get(6).skill, "removed skill id survives reload");
        check(again.changes.get(4).dependsOn.contains(0), "new-profile skill pick keeps its create dependency");
        check(again.changes.get(3).dependsOn.contains(2), "rule keeps its grant dependency after reload");
        check(again.changes.get(7).dependsOn.isEmpty(), "delete profile has no dependency");
        before = bytes.commits;
        reloaded.removeProposal(p.id);
        equal(before + 1, bytes.commits, "removing a proposal is one commit");
        check(load(bytes).findProposal(p.id) == null, "removed proposal stays gone");
        refused(() -> reloaded.removeProposal(p.id), "removing missing proposal refused");
        // Corrupt stored proposals are skipped rather than breaking the store.
        Bytes corrupt = new Bytes();
        corrupt.map.put("schema", "3");
        corrupt.map.put("proposal_ids", "bad");
        corrupt.map.put("proposal.bad.data", "not json");
        check(load(corrupt).proposals.isEmpty(), "corrupt proposal record is skipped");
    }

    static void proposalApply(File tmp) throws Exception {
        Bytes bytes = new Bytes();
        Store store = load(bytes);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk");
        Store.Profile work = store.addProfile("Work", "Old prompt", provider.id, "m", "medium", Grants.defaultGrants());
        Store.Profile temp = store.addProfile("Temp", "", provider.id, "m2", "low", Grants.defaultGrants());
        SkillLibrary library = new SkillLibrary(store, tempDir(tmp, "apply-store"));
        Quarantine quarantine = new Quarantine(tempDir(tmp, "apply-quarantine"));
        Store.Skill writer = library.addByHand(skill(tempDir(tmp, "ap1"), "writer", "writer", "Writes", "one"), "writer");
        Store.Skill oldSkill = library.addByHand(skill(tempDir(tmp, "ap2"), "old-skill", "old-skill", "Old", "two"), "old-skill");
        store.setProfileSkills(work.id, Arrays.asList(oldSkill.id));
        McpServers.Server server = store.addServer("ha", "https://a.example/mcp", Collections.<String,String>emptyMap());
        Map<String,String> keepArgs = new LinkedHashMap<>();
        keepArgs.put("path", Grants.canonical("keep.txt"));
        store.addRule(work.id, "write", keepArgs);

        Proposals.Proposal p = Proposals.create(store, "Apply all", Arrays.<Object>asList(
            change("create_profile", "name", "Research", "provider", provider.id, "model", "research-model"),
            change("set_grant", "profile", "Research", "tool", "bash", "level", "ask"),
            change("add_rule", "profile", "Research", "tool", "bash", "args", map("command", "echo hi")),
            change("pick_skill", "profile", "Research", "skill", "writer"),
            change("pick_server", "profile", "Research", "server", "ha"),
            change("edit_profile", "profile", "Work", "model", "changed-model", "systemPrompt", "New prompt"),
            change("set_grant", "profile", "Work", "tool", "read", "level", "off"),
            change("add_rule", "profile", "Work", "tool", "write", "args", map("path", "new.txt")),
            change("delete_rule", "profile", "Work", "tool", "write", "args", map("path", "keep.txt")),
            change("remove_skill", "skill", "old-skill"),
            change("delete_profile", "profile", "Temp")
        ));
        LinkedHashSet<Integer> all = new LinkedHashSet<>();
        for (int i = 0; i < p.changes.size(); i++) all.add(i);
        final ArrayList<String> deleted = new ArrayList<>();
        int commitsBefore = bytes.commits;
        Proposals.Result result = Proposals.apply(store, library, quarantine, p, all, (s, profile) -> {
            deleted.add(profile.id);
            s.removeProfile(profile.id);
        });
        check(bytes.commits > commitsBefore, "applying changes commits to the store");
        Store.Profile research = store.findProfileByName("Research");
        check(research != null && result.createdProfiles.contains(research.id), "new profile created and reported");
        equal("research-model", research.model, "new profile model");
        equal("ask", research.grants.get("bash"), "new profile grant applied");
        equal(1, store.rulesFor(research, "bash").size(), "new profile rule applied");
        equal(1, research.skills.size(), "new profile picks the skill");
        equal(1, store.serversFor(research).size(), "new profile picks the server");
        equal("changed-model", work.model, "edited model applied");
        equal("New prompt", work.systemPrompt, "edited prompt applied");
        check(store.grantFor(work, "read") == null, "grant turned off");
        check(result.restartProfiles.contains(work.id), "removing a grant restarts the profile's sessions");
        check(store.rulesFor(work, "write").size() == 1, "one write rule remains on Work");
        check(Grants.ruleMatches(store.rulesFor(work, "write").get(0), "write",
            Collections.singletonMap("path", Grants.canonical("new.txt"))), "new rule matches");
        check(store.findSkill(oldSkill.id) == null, "removed skill record is gone");
        check(work.skills.isEmpty(), "removed skill pick is gone from profiles");
        check(result.removedSkills.contains(oldSkill.id), "removed skill reported");
        equal(1, quarantine.list().size(), "removed skill moved to quarantine");
        equal(Quarantine.KIND_SKILL, quarantine.list().get(0).kind, "quarantine item is a skill");
        check(store.findProfile(temp.id) == null, "deleted profile record is gone");
        equal(1, deleted.size(), "custom profile deleter ran");
        equal(temp.id, deleted.get(0), "deleter received deleted profile");
        equal(temp.id, result.deletedProfiles.iterator().next(), "deleted profile reported");

        Store reloaded = load(bytes);
        Store.Profile researchAgain = reloaded.findProfileByName("Research");
        check(researchAgain != null && researchAgain.skills.contains(writer.id), "applied profile survives reload");
        check(reloaded.rulesFor(researchAgain, "bash").size() == 1, "applied rule survives reload");

        // Unticking a grant drops its dependent rule before applying.
        Proposals.Proposal dependent = Proposals.create(store, "Bash rule", Arrays.<Object>asList(
            change("set_grant", "profile", "Work", "tool", "bash", "level", "ask"),
            change("add_rule", "profile", "Work", "tool", "bash", "args", map("command", "ls"))
        ));
        Proposals.Result none = Proposals.apply(store, library, quarantine, dependent,
            Collections.singleton(1), null);
        check(store.grantFor(work, "bash") == null, "unselected grant stays off");
        check(store.rulesFor(work, "bash").isEmpty(), "dependent rule was dropped");
        check(none.changedProfiles.isEmpty(), "nothing applied when the dependency is unselected");
        Proposals.Result both = Proposals.apply(store, library, quarantine, dependent,
            new LinkedHashSet<>(Arrays.asList(0, 1)), null);
        equal("ask", store.grantFor(work, "bash"), "selected grant applied");
        equal(1, store.rulesFor(work, "bash").size(), "selected dependent rule applied");
        check(both.changedProfiles.contains(work.id), "changed profile reported");

        // A pending proposal is revalidated against the current store.
        Proposals.Proposal stalePick = Proposals.create(store, "Pick writer", Arrays.<Object>asList(
            change("pick_skill", "profile", "Work", "skill", "writer")
        ));
        library.remove(writer.id, quarantine);
        String error = refused(() -> Proposals.apply(store, library, quarantine, stalePick,
            Collections.singleton(0), null), "stale proposal refused");
        check(error.contains("no longer approved") || error.contains("no longer"), "stale apply error explains: " + error);

        // set_grant off removes rules via Store, and creating a profile with defaults copies to an empty Builder only once.
        check(!store.checkName("Builder").isEmpty(), "checkName still works");
        refused(() -> Proposals.apply(store, library, quarantine, p, all, null),
            "reapplying a consumed proposal fails validation");

        // A mid-apply commit failure carries the changes already made, including session restarts.
        Bytes failing = new Bytes();
        Store failStore = load(failing);
        Store.Provider failProvider = failStore.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk");
        Store.Profile failWork = failStore.addProfile("FailWork", "Old", failProvider.id, "m", "medium", Grants.defaultGrants());
        Proposals.Proposal failProposal = Proposals.create(failStore, "Fail midway", Arrays.<Object>asList(
            change("edit_profile", "profile", "FailWork", "systemPrompt", "Half applied"),
            change("set_grant", "profile", "FailWork", "tool", "read", "level", "off"),
            change("add_rule", "profile", "FailWork", "tool", "write", "args", map("path", "x.txt"))
        ));
        failing.failAtCommit = failing.commits + 3;
        String failError = "";
        Proposals.Result partial = null;
        try {
            Proposals.apply(failStore, library, quarantine, failProposal,
                new LinkedHashSet<>(Arrays.asList(0, 1, 2)), null);
        } catch (Proposals.ApplyError ex) {
            failError = ex.getMessage();
            partial = ex.partial;
        }
        check(failError.contains("commit failed"), "apply error carries the commit error");
        check(partial != null, "apply error carries partial result");
        check(partial.changedProfiles.contains(failWork.id), "partial result lists changed profile");
        check(partial.restartProfiles.contains(failWork.id), "partial result lists restarts already applied");
        equal("Half applied", failStore.findProfile(failWork.id).systemPrompt, "earlier change is applied before the failure");
    }

    static void pendingSkillPlans(File tmp) throws Exception {
        Bytes bytes = new Bytes();
        Store store = load(bytes);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk");
        store.addProfile("Work", "", provider.id, "m", "medium", Grants.defaultGrants());
        File root = tempDir(tmp, "plan-store");
        SkillLibrary library = new SkillLibrary(store, root);
        File source = skill(tempDir(tmp, "plan-src"), "plan-skill", "plan-skill", "Planned", "Body");
        SkillLibrary.Staged staged = library.stage(source, "plan-skill");
        SkillLibrary.PendingSave save = library.planPending("", staged, "Please approve");
        check(store.findSkill(save.desired.id) == null, "planned pending skill is not in the store yet");
        save.place();
        Store.Skill pending = save.commit();
        check(pending.pending(), "pending version stored");
        equal("v1", pending.pendingVersion, "first pending version number");
        equal("", pending.name, "new pending skill has no approved name yet");
        equal(1, library.pending().size(), "pending list shows the new submission");
        equal(0, library.approved().size(), "pending submission is not approved");
        save.cleanUp();
        check(library.versionDir(pending.id, "v1").isDirectory(), "committed pending files remain");
        Store.Skill approved = library.approvePending(pending.id, pending.pendingVersion);
        equal("plan-skill", approved.name, "approval takes the pending version's name");
        equal(0, library.pending().size(), "approved skill leaves the pending list");
        equal(1, library.approved().size(), "approved skill is in the shared list");

        // Second plan for the same new name fails to commit after the first committed.
        File race = skill(tempDir(tmp, "race-src"), "race-skill", "race-skill", "Race", "Body");
        SkillLibrary.Staged firstStage = library.stage(race, "race-skill");
        SkillLibrary.Staged secondStage = library.stage(race, "race-skill");
        SkillLibrary.PendingSave first = library.planPending("", firstStage, "first");
        SkillLibrary.PendingSave second = library.planPending("", secondStage, "second");
        first.place();
        second.place();
        first.commit();
        first.cleanUp();
        String error = refused(second::commit, "stale pending plan refused");
        check(error.contains("changed"), "stale pending error names the change: " + error);
        second.cleanUp();
        check(!library.skillDir(second.desired.id).exists(), "failed pending files cleaned up");
        equal(1, library.pending().size(), "only the first race pending remains");
        library.rejectPending(first.desired.id, "");
        equal(0, library.pending().size(), "rejected race pending leaves the list");

        // A rejection note reaches the next submission of that skill and is then consumed.
        File noteSrc = skill(tempDir(tmp, "note-src"), "note-skill", "note-skill", "Needs work", "Body");
        SkillLibrary.Staged noteStage = library.stage(noteSrc, "note-skill");
        SkillLibrary.PendingSave notePlan = library.planPending("", noteStage, "first try");
        notePlan.place();
        Store.Skill notePending = notePlan.commit();
        notePlan.cleanUp();
        library.rejectPending(notePending.id, "Please add examples");
        File noteSrc2 = skill(tempDir(tmp, "note-src2"), "note-skill", "note-skill", "Fixed", "Body with examples");
        SkillLibrary.Staged noteStage2 = library.stage(noteSrc2, "note-skill");
        SkillLibrary.PendingSave notePlan2 = library.planPending("", noteStage2, "second try");
        check(notePlan2.rejectionNotice.contains("Please add examples"), "next submission carries the rejection note: " + notePlan2.rejectionNotice);
        check(notePlan2.rejectionNotice.contains("first try"), "next submission carries the rejected reason");
        notePlan2.place();
        Store.Skill notePending2 = notePlan2.commit();
        notePlan2.cleanUp();
        check(store.findSkill(notePending.id).rejectedTime == 0, "delivered rejection note is consumed");
        equal(1, library.pending().size(), "resubmitted skill is pending");
        library.rejectPending(notePending2.id, "");
        equal(0, library.pending().size(), "resubmitted note skill cleaned up");

        // A pending update plans against the approved skill and keeps the old version until approval.
        File updateSource = skill(tempDir(tmp, "upd-src"), "plan-skill", "plan-skill", "Planned better", "Body 2");
        SkillLibrary.Staged updateStage = library.stage(updateSource, "plan-skill");
        SkillLibrary.PendingSave update = library.planPending("", updateStage, "Improve it");
        check(update.desired.id.equals(approved.id), "update targets the approved skill id");
        update.place();
        update.commit();
        Store.Skill updatedPending = store.findSkill(approved.id);
        equal("v2", updatedPending.pendingVersion, "update has pending v2");
        equal("v1", updatedPending.currentVersion, "approved version stays current while pending");
        equal(1, library.pending().size(), "pending update listed");
        refused(() -> {
            SkillLibrary.Staged another = library.stage(updateSource, "plan-skill");
            try { library.planPending("", another, "again"); }
            finally { another.discard(); }
        }, "second pending update refused").contains("already");
        Store.Skill updated = library.approvePending(approved.id, updatedPending.pendingVersion);
        equal("v2", updated.currentVersion, "approved update becomes current");
        equal("v1", updated.previousVersion, "old version kept for going back");
        equal("Planned better", updated.description, "approved update description");

        // goBack while a pending update is placed is not overwritten by the stale plan.
        File goBackSource = skill(tempDir(tmp, "gb-src"), "plan-skill", "plan-skill", "Planned v3", "Body 3");
        SkillLibrary.Staged goBackStage = library.stage(goBackSource, "plan-skill");
        SkillLibrary.PendingSave goBackSave = library.planPending("", goBackStage, "third");
        goBackSave.place();
        library.goBack(approved.id);
        String stale = refused(goBackSave::commit, "stale update after goBack refused");
        check(stale.contains("changed"), "goBack stale message: " + stale);
        goBackSave.cleanUp();
        equal("v1", store.findSkill(approved.id).currentVersion, "goBack version is not overwritten by stale pending");
        equal("", store.findSkill(approved.id).pendingVersion, "stale plan leaves no pending version");

        // A failure clearing the delivered rejection note after the record save must not delete the saved skill.
        File cfSource = skill(tempDir(tmp, "cf-src"), "clear-fail", "clear-fail", "Clear fail", "Body");
        SkillLibrary.Staged cfStage = library.stage(cfSource, "clear-fail");
        SkillLibrary.PendingSave cfPlan = library.planPending("", cfStage, "first");
        cfPlan.place();
        Store.Skill cfFirst = cfPlan.commit();
        cfPlan.cleanUp();
        library.rejectPending(cfFirst.id, "note-cf");
        File cfSource2 = skill(tempDir(tmp, "cf-src2"), "clear-fail", "clear-fail", "Clear fail fixed", "Body 2");
        SkillLibrary.Staged cfStage2 = library.stage(cfSource2, "clear-fail");
        SkillLibrary.PendingSave cfPlan2 = library.planPending("", cfStage2, "second");
        cfPlan2.place();
        bytes.failAtCommit = bytes.commits + 2;
        Store.Skill cfSecond = cfPlan2.commit();
        bytes.failAtCommit = -1;
        cfPlan2.cleanUp();
        check(cfSecond.pending(), "pending record saved before the rejection clear failure");
        check(library.versionDir(cfSecond.id, cfSecond.pendingVersion).isDirectory(),
            "saved pending files are not deleted when the rejection clear fails");
        library.rejectPending(cfSecond.id, "");
    }
}
