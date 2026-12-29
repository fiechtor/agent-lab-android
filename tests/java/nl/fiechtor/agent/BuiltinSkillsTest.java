package nl.fiechtor.agent;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.regex.*;

public class BuiltinSkillsTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    static String template(String name) throws IOException {
        return new String(Files.readAllBytes(new File("assets", BuiltinSkills.asset(name)).toPath()), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        File tmp = Files.createTempDirectory("agentlab-builtin-test").toFile();
        try {
            texts();
            turningOn();
            copies(new File(tmp, "copies"));
            reserved(new File(tmp, "reserved"));
            reading(new File(tmp, "reading"));
            slash();
        } finally {
            Quarantine.deleteTree(tmp);
        }
        System.out.println("BuiltinSkillsTest: " + checks + " checks passed.");
    }

    static void texts() throws Exception {
        HashSet<String> names = new HashSet<>();
        for (String area : Grants.areas()) {
            String name = BuiltinSkills.nameFor(area);
            check(name != null && name.startsWith(BuiltinSkills.PREFIX), "a skill for " + area);
            names.add(name);
            File dir = new File("assets/skills", name);
            Skills.Parsed parsed = Skills.inspect(dir, "x");
            equal(name, parsed.name, "frontmatter name");
            check(parsed.description.indexOf('\n') < 0, "a one-line description for " + name);
            check(!parsed.description.contains("phone_") && !parsed.description.contains("`"), "no tool in the description of " + name);
            // Every backticked tool name belongs to the skill's own area.
            Matcher m = Pattern.compile("`([a-z_]+)`").matcher(template(name));
            while (m.find()) if (Grants.tool(m.group(1)) != null) equal(area, Grants.tool(m.group(1)).area, "tool " + m.group(1) + " in " + name);
        }
        equal(names.size(), new File("assets/skills").list().length, "no skill without an area");
        // A profile with just one tool of an area is promised no other.
        for (Grants.Tool tool : Grants.CATALOG) {
            String name = BuiltinSkills.nameFor(tool.area);
            String text = BuiltinSkills.render(template(name), Collections.singletonList(tool.name));
            check(text.contains("`" + tool.name + "`"), name + " says how to use " + tool.name);
            for (Grants.Tool other : Grants.CATALOG) {
                if (other == tool) continue;
                check(!text.contains("`" + other.name + "`"), name + " with only " + tool.name + " names " + other.name);
                if (other.name.startsWith(PhoneTools.PREFIX))
                    check(!Pattern.compile("\\b" + other.name + "\\b").matcher(text).find(), name + " mentions " + other.name);
            }
            Skills.parseFrontmatter(text);
            check(text.startsWith("---\nname: " + name + "\n"), "frontmatter kept");
        }
        ArrayList<String> all = new ArrayList<>();
        for (Grants.Tool tool : Grants.CATALOG) all.add(tool.name);
        for (String name : names) equal(template(name), BuiltinSkills.render(template(name), all), "every line with every tool");
    }

    static void turningOn() {
        equal(Collections.emptyList(), BuiltinSkills.on(Collections.<String>emptyList()), "no tools, no skills");
        equal(Arrays.asList("using-workspace", "using-alarms"),
            BuiltinSkills.on(Arrays.asList("phone_create_timer", "read", "grep", "mcp__home__x", "submit_skill")), "one per area");
        Store.Profile profile = new Store.Profile("p", "P", "", "", "m", "off");
        profile.grants.put("phone_send_message", Store.GRANT_ASK);
        equal(Collections.singletonList("using-sms"), BuiltinSkills.on(Grants.grantedTools(profile)), "Ask counts");
    }

    static void copies(File dir) throws Exception {
        LinkedHashMap<String,String> builtins = new LinkedHashMap<>();
        builtins.put("using-alarms", BuiltinSkills.render(template("using-alarms"), Collections.singletonList("phone_create_timer")));
        File mine = new File(dir, "source/my-skill");
        mine.mkdirs();
        Files.write(new File(mine, "SKILL.md").toPath(), "---\nname: my-skill\ndescription: Mine\n---\nBody\n".getBytes(StandardCharsets.UTF_8));
        SkillCopies copies = SkillCopies.make(builtins, Collections.singletonList(mine.getPath()),
            Collections.<String,SkillCopies.Origin>emptyMap(), new File(dir, "session"));
        equal(2, copies.paths.size(), "built-in and picked skill copied");
        equal("using-alarms", copies.commands.get(0).name, "built-in command");
        equal("How to use your tools for alarms, timers and reminders on this phone.", copies.commands.get(0).description, "its description");
        equal("my-skill", copies.commands.get(1).name, "picked command");
        check(new String(Files.readAllBytes(new File(copies.paths.get(0), "SKILL.md").toPath()), StandardCharsets.UTF_8)
            .contains("phone_create_timer"), "the copy holds the rendered text");
        equal(1, copies.missing(Collections.singleton("skill:using-alarms")).size(), "one not loaded");
        equal(1, copies.commands.size(), "which is no command");

        List<String> none = Collections.emptyList();
        equal(Arrays.asList("phone_create_timer", "read"),
            EngineFiles.sessionTools(Collections.singletonList("phone_create_timer"), copies.paths), "read is added for skills");
        equal(Collections.singletonList("read"), EngineFiles.sessionTools(Collections.singletonList("read"), copies.paths), "once");
        equal(none, EngineFiles.sessionTools(none, none), "no skills, no read");
        check(!EngineFiles.skillReadNote(none, copies.paths).isEmpty(), "the model is told what read is for");
        equal("", EngineFiles.skillReadNote(Collections.singletonList("read"), copies.paths), "not when granted");
    }

    static void reserved(File dir) throws Exception {
        File source = new File(dir, "using-git");
        source.mkdirs();
        Files.write(new File(source, "SKILL.md").toPath(), "---\ndescription: Git\n---\n".getBytes(StandardCharsets.UTF_8));
        try {
            Skills.prepareSource(source, "using-git");
            check(false, "a using- name is refused");
        } catch (IllegalArgumentException e) {
            check(e.getMessage().contains("using-"), "with the reason");
        }
    }

    static void reading(File dir) throws Exception {
        File work = new File(dir, "workspace"), skill = new File(dir, "skills/s/using-alarms"), other = new File(dir, "skills/t/using-sms");
        work.mkdirs(); skill.mkdirs(); other.mkdirs();
        final ArrayList<String> answers = new ArrayList<>();
        Confirmations confirmations = new Confirmations(() -> 0, (request, allow, reason) -> answers.add(allow ? "yes" : reason));
        confirmations.readRoots(Collections.singletonList(skill.getPath()));
        Store.Profile profile = new Store.Profile("p", "P", "", "", "m", "off");
        ask(confirmations, profile, work, "read", skill.getPath() + "/SKILL.md");
        equal("yes", answers.get(0), "a skill file without the grant");
        ask(confirmations, profile, work, "read", "note.txt");
        equal(Confirmations.SKILLS_ONLY, answers.get(1), "but not the workspace");
        ask(confirmations, profile, work, "read", other.getPath() + "/SKILL.md");
        equal(Confirmations.SKILLS_ONLY, answers.get(2), "nor another session's copies");
        ask(confirmations, profile, work, "read", skill.getPath() + "/../../t/using-sms/SKILL.md");
        equal(Confirmations.SKILLS_ONLY, answers.get(3), "nor through ..");
        Files.createSymbolicLink(new File(skill, "out").toPath(), work.toPath());
        ask(confirmations, profile, work, "read", skill.getPath() + "/out/note.txt");
        equal(Confirmations.SKILLS_ONLY, answers.get(4), "nor through a link");
        ask(confirmations, profile, work, "grep", skill.getPath());
        check(!"yes".equals(answers.get(5)), "only read, not grep");
        profile.grants.put("read", Store.GRANT_ASK);
        ask(confirmations, profile, work, "read", skill.getPath() + "/SKILL.md");
        equal("yes", answers.get(6), "no confirmation for a skill file under Ask");
        ask(confirmations, profile, work, "read", "note.txt");
        check(confirmations.hasPending(), "the workspace still asks");
    }

    static void ask(Confirmations confirmations, Store.Profile profile, File work, String tool, String path) throws IOException {
        LinkedHashMap<String,String> args = Grants.canonicalArgs(Collections.singletonMap("path", path));
        confirmations.enqueue(new Confirmations.Request("id", tool, args, args, null, null), profile,
            work.getPath(), work.getPath(), 30);
    }

    static void slash() {
        List<Slash.Command> all = Arrays.asList(new Slash.Command("using-alarms", "a"), new Slash.Command("using-sms", "s"),
            new Slash.Command("my-skill", "m"));
        equal(3, Slash.matches("/", all).size(), "all");
        equal(2, Slash.matches("/using", all).size(), "by prefix");
        equal(0, Slash.matches("/using-sms hello", all).size(), "gone once text follows");
        equal(0, Slash.matches("hello /", all).size(), "only at the start");
        equal("/skill:my-skill", Slash.engineText("/my-skill", all), "bare");
        equal("/skill:using-alarms wake me\nat 7", Slash.engineText("/using-alarms\nwake me\nat 7", all), "text goes with it");
        equal("/sdcard/x", Slash.engineText("/sdcard/x", all), "other text is left alone");
        equal("/", Slash.engineText("/", all), "a lone slash");
        String block = "<skill name=\"my-skill\" location=\"/a/SKILL.md\">\nReferences are relative to /a.\n\nBody\n</skill>";
        equal("/my-skill", Voice.ownerText(block), "history shows the command");
        equal("/my-skill do it\n\nnow", Voice.ownerText(block + "\n\ndo it\n\nnow"), "and its text");
        equal("<skill name=\"x\"", Voice.ownerText("<skill name=\"x\""), "anything else stays");
    }
}
