package nl.fiechtor.agent;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

public class SkillsTest {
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
        int commits = 0;
        public String get(String key, String def) { return map.containsKey(key) ? map.get(key) : def; }
        public void commit(Map<String,String> puts, Set<String> removals) {
            commits++;
            for (String k : removals) map.remove(k);
            map.putAll(puts);
        }
    }
    static final class Secrets implements Store.Secrets {
        public String[] encrypt(String value) { return new String[]{"iv", Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8))}; }
        public String decrypt(String iv, String data) { return new String(Base64.getDecoder().decode(data), StandardCharsets.UTF_8); }
    }
    static Store load(Bytes bytes) { return Store.load(bytes, new Secrets(), null); }

    static void write(File file, String text) throws IOException {
        file.getParentFile().mkdirs();
        try (Writer out = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) { out.write(text); }
    }
    static void writeBytes(File file, byte[] data) throws IOException {
        file.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(file)) { out.write(data); }
    }
    static byte[] readBytes(File file) throws IOException {
        return Files.readAllBytes(file.toPath());
    }
    static String skillMd(String name, String description, String body) {
        return "---\n" + (name == null ? "" : "name: " + name + "\n") + "description: " + description + "\n---\n\n" + body;
    }
    static File skill(File parent, String folder, String name, String description, String body) throws IOException {
        File dir = new File(parent, folder);
        write(new File(dir, "SKILL.md"), skillMd(name, description, body));
        return dir;
    }
    static File tempDir(File parent, String prefix) throws IOException {
        File dir = new File(parent, prefix + "-" + UUID.randomUUID());
        if (!dir.mkdirs()) throw new IOException("could not make " + dir);
        return dir;
    }
    static void zip(File dest, String... entries) throws IOException {
        dest.getParentFile().mkdirs();
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(dest), StandardCharsets.UTF_8)) {
            for (int i = 0; i < entries.length; i += 2) {
                ZipEntry e = new ZipEntry(entries[i]);
                out.putNextEntry(e);
                out.write(entries[i + 1].getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
    }

    public static void main(String[] args) throws Exception {
        File tmp = Files.createTempDirectory("agentlab-skills-test").toFile();
        try {
            validation(tmp);
            reviewPreviews(tmp);
            zips(tmp);
            addByHandAndProfiles(tmp);
            versionsAndApproval(tmp);
            rejectionsAndCollisions(tmp);
            removalAndQuarantine(tmp);
            failedSelection(tmp);
        sessionCopies(tempDir(tmp, "copies"));
        staleAndColliding(tempDir(tmp, "stale"));
        } finally {
            Quarantine.deleteTree(tmp);
        }
        System.out.println("SkillsTest: " + checks + " checks passed.");
    }

    static void validation(File tmp) throws Exception {
        File root = tempDir(tmp, "valid");
        write(new File(root, "SKILL.md"), "---\nname: pdf-tools\ndescription: >-\n  Extract text from PDFs.\n  Use for reading PDFs.\n---\n\nBody\n");
        Skills.Source src = Skills.prepareSource(root, "ignored");
        equal("pdf-tools", src.name, "frontmatter name");
        equal("Extract text from PDFs. Use for reading PDFs.", src.description, "folded block description");

        File quoted = tempDir(tmp, "quoted");
        write(new File(quoted, "SKILL.md"), "---\nname: \"quoted-skill\"\ndescription: 'It''s quoted: yes # not a comment'\n---\n");
        equal("quoted-skill", Skills.prepareSource(quoted, "x").name, "double quoted name");
        equal("It's quoted: yes # not a comment", Skills.prepareSource(quoted, "x").description, "single quoted description");

        File noName = tempDir(tmp, "fallback");
        write(new File(noName, "SKILL.md"), "---\ndescription: Something useful\n---\n");
        equal("my-skill", Skills.prepareSource(noName, "My Skill!").name, "fallback name sanitized");
        equal("my-skill", Skills.sanitizeName("  My  Skill -- "), "sanitize name");

        File wrapper = new File(tempDir(tmp, "wrapped"), "wrapper-skill");
        write(new File(wrapper, "SKILL.md"), "---\nname: wrapper-skill\ndescription: Wrapped skill\n---\n");
        write(new File(new File(wrapper, "scripts"), "run.sh"), "echo ok\n");
        File outer = wrapper.getParentFile();
        write(new File(outer, ".DS_Store"), "junk");
        new File(outer, "__MACOSX").mkdirs();
        equal("wrapper-skill", Skills.prepareSource(outer, "zip-name").name, "single wrapper folder found");

        File missing = tempDir(tmp, "missing");
        check(refused(() -> Skills.prepareSource(missing, "x"), "missing SKILL.md refused").contains("SKILL.md"), "missing message");
        File noDesc = tempDir(tmp, "nodesc");
        write(new File(noDesc, "SKILL.md"), "---\nname: ok-name\n---\n");
        check(refused(() -> Skills.prepareSource(noDesc, "x"), "missing description refused").contains("description"), "description message");
        File badName = tempDir(tmp, "badname");
        write(new File(badName, "SKILL.md"), "---\nname: Bad_Name\ndescription: nope\n---\n");
        check(refused(() -> Skills.prepareSource(badName, "x"), "bad name refused").contains("lowercase"), "name message");
        File longDesc = tempDir(tmp, "longdesc");
        write(new File(longDesc, "SKILL.md"), "---\nname: ok-name\ndescription: " + new String(new char[1025]).replace('\0', 'x') + "\n---\n");
        check(refused(() -> Skills.prepareSource(longDesc, "x"), "too long description refused").contains("1024"), "description limit");
        File unclosed = tempDir(tmp, "unclosed");
        write(new File(unclosed, "SKILL.md"), "---\nname: ok-name\ndescription: \"unclosed\n---\n");
        check(refused(() -> Skills.prepareSource(unclosed, "x"), "unclosed quote refused").contains("quote"), "quote message");
    }

    static void reviewPreviews(File tmp) throws Exception {
        File oldRoot = tempDir(tmp, "preview-old"), newRoot = tempDir(tmp, "preview-new");
        write(new File(oldRoot, "changed.txt"), "old line\nsecond\n");
        write(new File(newRoot, "changed.txt"), "new line\nsecond\n");
        write(new File(oldRoot, "removed.txt"), "gone text\n");
        write(new File(newRoot, "added.txt"), "fresh text\n");
        write(new File(oldRoot, "same.txt"), "same\n");
        write(new File(newRoot, "same.txt"), "same\n");
        writeBytes(new File(oldRoot, "binary.bin"), new byte[]{1, 0, 2, 3});
        writeBytes(new File(newRoot, "binary.bin"), new byte[]{1, 0, 2, 4});
        byte[] big = new byte[Skills.PREVIEW_LIMIT + 10];
        java.util.Arrays.fill(big, (byte) 'x');
        writeBytes(new File(oldRoot, "big.txt"), big);
        writeBytes(new File(newRoot, "big.txt"), big);
        write(new File(oldRoot, "big2.txt"), "small");
        writeBytes(new File(newRoot, "big2.txt"), big);
        write(new File(newRoot, "bad-utf8.txt"), "x");
        writeBytes(new File(newRoot, "bad-utf8.txt"), new byte[]{(byte) 0xff, (byte) 0xfe});
        writeBytes(new File(oldRoot, "bad-utf8.txt"), new byte[]{'o', 'l', 'd'});
        List<Skills.FilePreview> previews = Skills.reviewChanges(oldRoot, newRoot);
        HashMap<String,Skills.FilePreview> byPath = new HashMap<>();
        for (Skills.FilePreview p : previews) byPath.put(p.path, p);
        check(!byPath.containsKey("same.txt"), "unchanged file is not a preview change");
        Skills.FilePreview changed = byPath.get("changed.txt");
        check(changed != null && "changed".equals(changed.type), "changed file listed");
        check(changed.oldText.shown && "old line\nsecond\n".equals(changed.oldText.text), "old text shown in full");
        check(changed.newText.shown && "new line\nsecond\n".equals(changed.newText.text), "new text shown in full");
        Skills.FilePreview added = byPath.get("added.txt");
        check(added != null && "added".equals(added.type) && !added.oldText.present, "added file has no old side");
        check(added.newText.shown && "fresh text\n".equals(added.newText.text), "added file text shown");
        Skills.FilePreview removed = byPath.get("removed.txt");
        check(removed != null && "removed".equals(removed.type) && !removed.newText.present, "removed file has no new side");
        check(removed.oldText.shown && "gone text\n".equals(removed.oldText.text), "removed file text shown");
        Skills.FilePreview binary = byPath.get("binary.bin");
        check(binary != null && binary.newText.binary && !binary.newText.shown, "binary file is marked and not shown");
        check(binary.newText.note().contains("Binary"), "binary note says binary");
        check(!byPath.containsKey("big.txt"), "unchanged oversize file is not a preview change");
        Skills.FilePreview badUtf8 = byPath.get("bad-utf8.txt");
        check(badUtf8 != null && badUtf8.newText.binary && !badUtf8.newText.shown, "invalid UTF-8 is treated as binary");
        check(badUtf8.oldText.shown && "old".equals(badUtf8.oldText.text), "valid old side of changed binary is shown");
        Skills.FilePreview grown = byPath.get("big2.txt");
        check(grown.newText.oversize && !grown.newText.shown, "file grown over the preview limit is marked oversize");
        check(grown.newText.note().contains("Oversize"), "oversize note says oversize");
        check(grown.oldText.shown && "small".equals(grown.oldText.text), "old side of grown file is still shown");
        check(Skills.previewFile(new File(tmp, "missing")).present == false, "missing preview side is absent");
    }

    static void zips(File tmp) throws Exception {
        File zipFile = new File(tmp, "skill.zip");
        zip(zipFile, "my-skill/", "", "./my-skill/SKILL.md", skillMd("zip-skill", "From a zip", "Do it"),
            "my-skill/scripts/a.sh", "echo a\n", "__MACOSX/my-skill/._SKILL.md", "junk");
        File dest = tempDir(tmp, "zipout");
        try (InputStream in = new FileInputStream(zipFile)) { Skills.extractZip(in, dest); }
        Skills.Source src = Skills.prepareSource(dest, "fallback");
        equal("zip-skill", src.name, "zip skill name");
        check(new File(src.root, "scripts/a.sh").isFile(), "zip script extracted");
        check(!new File(dest, "__MACOSX").exists(), "macOS metadata skipped");

        File badZip = new File(tmp, "bad.zip");
        zip(badZip, "../escape.txt", "x");
        File out2 = tempDir(tmp, "zipout2");
        check(refused(() -> Skills.extractZip(new FileInputStream(badZip), out2), "zip traversal refused").contains("unsafe"), "zip traversal message");

        File empty = new File(tmp, "empty.zip");
        writeBytes(empty, new byte[0]);
        File out4 = tempDir(tmp, "zipout4");
        check(refused(() -> Skills.extractZip(new FileInputStream(empty), out4), "empty zip refused").contains("empty"), "empty zip message");
    }

    static void addByHandAndProfiles(File tmp) throws Exception {
        Bytes bytes = new Bytes();
        Store store = load(bytes);
        Store.Provider provider = store.addProvider("Custom", "https://api.example.com/v1", "k");
        Store.Profile profile = store.addProfile("P", "", provider.id, "m", "medium", null);
        File root = tempDir(tmp, "store");
        SkillLibrary library = new SkillLibrary(store, root);

        File source = skill(tempDir(tmp, "src"), "my-skill", "my-skill", "Does one thing", "Use it.");
        writeBytes(new File(new File(source, "scripts"), "tool.bin"), new byte[]{0, 1, 2, (byte) 255});
        write(new File(new File(source, "references"), "guide.md"), "Guide\n");
        Store.Skill added = library.addByHand(source, "My Skill");
        equal("my-skill", added.name, "added skill name");
        equal("Does one thing", added.description, "added description");
        equal("v1", added.currentVersion, "first version");
        equal("", added.previousVersion, "no previous version yet");
        equal(1, library.approved().size(), "one approved skill");
        File stored = library.approvedDir(added.id);
        check(stored.isFile() == false && stored.isDirectory(), "stored skill directory exists");
        check(Arrays.equals(new byte[]{0, 1, 2, (byte) 255}, readBytes(new File(stored, "scripts/tool.bin"))), "binary file copied exactly");
        equal("Guide\n", new String(readBytes(new File(stored, "references/guide.md")), StandardCharsets.UTF_8), "text file copied exactly");
        equal(Collections.singletonList("my-skill"), Collections.singletonList(stored.getName()), "stored folder keeps skill name");

        equal(0, profile.skills.size(), "adding a skill grants nothing");
        store.setProfileSkills(profile.id, Arrays.asList(added.id));
        equal(1, profile.skills.size(), "profile picks the skill");
        Store reloaded = load(bytes);
        equal(1, reloaded.findProfile(profile.id).skills.size(), "profile pick survives reload");
        check(reloaded.findSkill(added.id).approved(), "skill record survives reload");

        SkillLibrary library2 = new SkillLibrary(reloaded, root);
        SkillLibrary.Selection sel = library2.selection(reloaded.findProfile(profile.id));
        equal(1, sel.paths.size(), "selection includes picked skill");
        equal(stored.getAbsolutePath(), sel.paths.get(0), "selection points at approved snapshot");
        equal(0, sel.notices.size(), "no notice for a good skill");
        equal(1, sel.ids.size(), "selection reports skill id");

        store.setProfileSkills(profile.id, new ArrayList<String>());
        equal(0, profile.skills.size(), "profile can drop the skill");
        equal(0, library.selection(profile).paths.size(), "dropped skill not loaded");
    }

    static void versionsAndApproval(File tmp) throws Exception {
        Bytes bytes = new Bytes();
        Store store = load(bytes);
        File root = tempDir(tmp, "store");
        SkillLibrary library = new SkillLibrary(store, root);
        Store.Profile profile = store.addProfile("P", "", store.addProvider("Custom", "https://api.example.com/v1", "k").id, "m", "medium", null);

        File v1 = skill(tempDir(tmp, "v1"), "writer", "writer", "Writes things", "Body one");
        write(new File(new File(v1, "refs"), "old.md"), "old");
        Store.Skill s = library.addByHand(v1, "writer");
        store.setProfileSkills(profile.id, Arrays.asList(s.id));
        File firstDir = library.approvedDir(s.id);

        File v2 = skill(tempDir(tmp, "v2"), "writer", "writer", "Writes things better", "Body two");
        write(new File(new File(v2, "refs"), "new.md"), "new");
        write(new File(new File(v2, "refs"), "old.md"), "still old");
        Store.Skill updated = library.addByHand(v2, "writer");
        equal(s.id, updated.id, "same skill id on update");
        equal("v2", updated.currentVersion, "new current version");
        equal("v1", updated.previousVersion, "old version kept as previous");
        equal("Writes things better", updated.description, "description updated");
        equal(1, library.approved().size(), "no duplicate skill");
        check(firstDir.isDirectory(), "old snapshot kept for going back");
        check(new File(library.approvedDir(s.id), "refs/new.md").isFile(), "new snapshot active");

        // Pending update leaves the old version active until approved.
        File v3 = skill(tempDir(tmp, "v3"), "writer", "writer", "Third description", "Body three");
        write(new File(new File(v3, "refs"), "new.md"), "newer");
        write(new File(new File(v3, "refs"), "removed.md"), "temp");
        SkillLibrary.Staged staged = library.stage(v3, "writer");
        Store.Skill pending = library.submitPending(s.id, staged, "Better instructions");
        equal("v3", pending.pendingVersion, "pending version stored");
        equal("Better instructions", pending.pendingReason, "pending reason stored");
        equal("v2", pending.currentVersion, "current version unchanged while pending");
        equal("Writes things better", pending.description, "current description unchanged while pending");
        List<Skills.Change> changes = library.pendingChanges(s.id);
        check(hasChange(changes, "changed", "SKILL.md"), "diff sees changed SKILL.md");
        check(hasChange(changes, "added", "refs/removed.md"), "diff sees added file");
        check(hasChange(changes, "removed", "refs/old.md"), "diff sees removed file");
        check(new File(library.approvedDir(s.id), "refs/new.md").isFile(), "approvedDir still old version");

        Store.Skill approved = library.approvePending(s.id, store.findSkill(s.id).pendingVersion);
        equal("v3", approved.currentVersion, "approved version active");
        equal("v2", approved.previousVersion, "previous version kept");
        equal("", approved.pendingVersion, "pending cleared");
        equal("writer", approved.name, "name from pending version");
        equal("Third description", approved.description, "description from pending version");
        equal(1, profile.skills.size(), "approving grants nothing and removes nothing");
        equal("newer", new String(readBytes(new File(library.approvedDir(s.id), "refs/new.md")), StandardCharsets.UTF_8), "new files active");
        check(!new File(library.approvedDir(s.id), "refs/old.md").exists(), "old files gone from new version");
        equal(0, library.pendingChanges(s.id).size(), "no changes once approved");
        check(refused(() -> library.approvePending(s.id, store.findSkill(s.id).pendingVersion), "approve without pending refused").contains("pending"), "approve error");

        Store.Skill back = library.goBack(s.id);
        equal("v2", back.currentVersion, "go back restores previous version");
        equal("v3", back.previousVersion, "forward version kept");
        equal("Writes things better", back.description, "go back restores description");
        equal("new", new String(readBytes(new File(library.approvedDir(s.id), "refs/new.md")), StandardCharsets.UTF_8), "go back restores old files");

        // Symlinks cannot enter the store.
        File sym = skill(tempDir(tmp, "sym"), "sym-skill", "sym-skill", "Symlink test", "Body");
        try {
            Files.createSymbolicLink(new File(sym, "link").toPath(), new File(sym, "SKILL.md").toPath());
            check(refused(() -> library.addByHand(sym, "sym"), "symlink refused").contains("symlink"), "symlink message");
        } catch (UnsupportedOperationException ignored) {
            // Not supported on this host; the test host supports it in CI.
        }
    }

    static boolean hasChange(List<Skills.Change> changes, String type, String path) {
        for (Skills.Change c : changes) if (c.type.equals(type) && c.path.equals(path)) return true;
        return false;
    }

    static void rejectionsAndCollisions(File tmp) throws Exception {
        Bytes bytes = new Bytes();
        Store store = load(bytes);
        File root = tempDir(tmp, "store");
        SkillLibrary library = new SkillLibrary(store, root);
        Store.Skill alpha = library.addByHand(skill(tempDir(tmp, "s1"), "alpha", "alpha", "Alpha skill", "a"), "alpha");

        File beta = skill(tempDir(tmp, "s2"), "beta", "beta", "Beta skill", "b");
        Store.Skill pendingNew = library.submitPending("", beta, "beta", "Please add beta");
        equal("", pendingNew.name, "new pending has no approved name yet");
        equal("beta", library.pendingInfo(pendingNew.id).name, "pending version has its name");
        equal(0, pendingNew.currentVersion.length(), "new pending not approved");
        equal(1, library.approved().size(), "pending new skill not in approved list");
        check(!library.approved().contains(pendingNew), "pending record not listed as approved");
        check(refused(() -> library.submitPending(pendingNew.id, library.stage(beta, "beta"), "again"), "second pending refused").contains("pending"), "one pending at a time");

        Store.Skill rejected = library.rejectPending(pendingNew.id, "Needs more detail");
        equal("", rejected.pendingVersion, "pending cleared on reject");
        equal("beta", rejected.rejectedName, "rejected name remembered");
        equal("Please add beta", rejected.rejectedReason, "builder reason kept");
        equal("Needs more detail", rejected.rejectionNote, "rejection note kept");
        equal(1, library.rejected().size(), "rejected list has the submission");
        check(!library.versionDir(pendingNew.id, "v1").exists(), "rejected snapshot is gone");

        // The same name can be submitted again after rejection.
        Store.Skill resubmitted = library.submitPending("", skill(tempDir(tmp, "s2b"), "beta", "beta", "Beta better", "b"), "beta", "Try again");
        equal("", resubmitted.rejectionNote, "new submission clears the old note");
        library.rejectPending(resubmitted.id, "still no");

        // A pending name cannot be duplicated by another new skill.
        Store.Skill gamma = library.submitPending("", skill(tempDir(tmp, "s3"), "gamma", "gamma", "Gamma", "g"), "gamma", "add gamma");
        check(refused(() -> library.submitPending("", skill(tempDir(tmp, "s3b"), "gamma", "gamma", "Gamma 2", "g"), "gamma", "dup"), "duplicate pending name refused").contains("already"), "pending name collision");
        library.rejectPending(gamma.id, "no");

        // Updating an approved skill with no pending works; an approved name is not duplicated.
        Store.Skill upd = library.submitPending("", skill(tempDir(tmp, "s4"), "alpha", "alpha", "Alpha updated", "a2"), "alpha", "update alpha");
        equal(alpha.id, upd.id, "submitting by approved name targets that skill");
        library.rejectPending(alpha.id, "later");

        check(refused(() -> library.approvePending("no-such-skill", "v1"), "approve unknown skill refused").contains("not found"), "unknown skill");
    }

    static void removalAndQuarantine(File tmp) throws Exception {
        Bytes bytes = new Bytes();
        Store store = load(bytes);
        File root = tempDir(tmp, "store");
        File qroot = tempDir(tmp, "quarantine");
        Quarantine quarantine = new Quarantine(qroot);
        SkillLibrary library = new SkillLibrary(store, root);
        Store.Provider provider = store.addProvider("Custom", "https://api.example.com/v1", "k");
        Store.Profile first = store.addProfile("First", "", provider.id, "m", "medium", null);
        Store.Profile second = store.addProfile("Second", "", provider.id, "m", "medium", null);
        Store.Skill s = library.addByHand(skill(tempDir(tmp, "s"), "shared", "shared", "Shared skill", "body"), "shared");
        store.setProfileSkills(first.id, Arrays.asList(s.id));
        store.setProfileSkills(second.id, Arrays.asList(s.id));
        equal(2, store.profilesUsingSkill(s.id).size(), "two profiles use the skill");

        Store.Skill removed = library.remove(s.id, quarantine);
        equal("shared", removed.name, "removed record returned");
        check(store.findSkill(s.id) == null, "skill record gone");
        check(first.skills.isEmpty() && second.skills.isEmpty(), "skill picks removed from every profile");
        check(!library.skillDir(s.id).exists(), "skill files moved out of the store");
        List<Quarantine.Item> items = quarantine.list();
        equal(1, items.size(), "one quarantine item");
        equal(Quarantine.KIND_SKILL, items.get(0).kind, "quarantined as a skill");
        equal("shared", items.get(0).label, "quarantine label");
        equal(0, library.approved().size(), "no approved skills after removal");

        Store.Skill restored = library.restore(items.get(0), quarantine);
        equal(s.id, restored.id, "restore keeps skill id");
        equal("shared", restored.name, "restore keeps name");
        check(library.approvedDir(s.id).isDirectory(), "restore puts files back");
        check(first.skills.isEmpty(), "restoring a skill grants nothing");

        // Deleting a profile keeps its pick until the profile is restored; a removed skill is not picked again.
        store.setProfileSkills(first.id, Arrays.asList(s.id));
        store.removeProfile(first.id);
        library.remove(s.id, quarantine);
        Store.Profile back = store.restoreProfile(first.id, "First", "", provider.id, "m", "medium");
        equal(0, back.skills.size(), "a removed skill does not come back with a restored profile");
    }

    static void failedSelection(File tmp) throws Exception {
        Bytes bytes = new Bytes();
        Store store = load(bytes);
        File root = tempDir(tmp, "store");
        SkillLibrary library = new SkillLibrary(store, root);
        Store.Provider provider = store.addProvider("Custom", "https://api.example.com/v1", "k");
        Store.Profile profile = store.addProfile("P", "", provider.id, "m", "medium", null);
        Store.Skill good = library.addByHand(skill(tempDir(tmp, "good"), "good-skill", "good-skill", "Good skill", "ok"), "good");
        Store.Skill bad = library.addByHand(skill(tempDir(tmp, "bad"), "bad-skill", "bad-skill", "Bad skill", "no"), "bad");
        store.setProfileSkills(profile.id, Arrays.asList(good.id, bad.id));
        // Break the stored copy of the second skill after approval.
        File badDir = library.approvedDir(bad.id);
        Files.delete(new File(badDir, "SKILL.md").toPath());
        SkillLibrary.Selection sel = library.selection(profile);
        equal(1, sel.paths.size(), "good skill still loads");
        equal(library.approvedDir(good.id).getAbsolutePath(), sel.paths.get(0), "good path returned");
        equal(1, sel.ids.size(), "only the good id reported for restart");
        equal(1, sel.notices.size(), "one notice for the failed skill");
        check(sel.notices.get(0).contains("bad-skill"), "notice names the skill");
        check(sel.notices.get(0).contains("failed to load"), "notice says it failed");
        check(sel.notices.get(0).contains("starts without it"), "notice says it is omitted");
        check(sel.notices.get(0).contains("SKILL.md"), "notice gives the reason");
    }

    // The files the session reads: a per-session copy, read-only for the file tools.
    static void sessionCopies(File tmp) throws Exception {
        File source = skill(tempDir(tmp, "src"), "copied", "copied", "Copied skill", "body");
        write(new File(source, "scripts/run.sh"), "echo hi\n");
        File workspace = tempDir(tmp, "workspace");
        SkillCopies copies = SkillCopies.make(Arrays.asList(source.getAbsolutePath(), new File(tmp, "gone").getAbsolutePath()),
            Collections.<String,SkillCopies.Origin>emptyMap(), new File(tempDir(tmp, "session"), "copy"));
        equal(1, copies.paths.size(), "the readable skill is copied");
        equal(1, copies.notices.size(), "the missing one gets a notice");
        check(copies.notices.get(0).contains("gone"), "notice names it");
        String copy = copies.paths.get(0);
        equal("echo hi\n", new String(readBytes(new File(copy, "scripts/run.sh")), StandardCharsets.UTF_8), "scripts copied");

        equal(0, copies.missing(new HashSet<>(Arrays.asList("skill:copied"))).size(), "loaded skill has no notice");
        List<String> missing = copies.missing(new HashSet<String>());
        equal(1, missing.size(), "a skill the engine did not load is reported");
        check(missing.get(0).contains("copied") && missing.get(0).contains("starts without it"), "engine notice wording");

        String md = Grants.canonicalArgs(Collections.singletonMap("path", copy + "/SKILL.md")).get("path");
        for (String tool : new String[]{"read", "grep", "find", "ls"}) {
            Map<String,String> args = Collections.singletonMap("path", md);
            check(Workspace.check(tool, args, workspace.getPath(), null, copies.paths) == null, tool + " may read the copy");
            check(Workspace.check(tool, args, workspace.getPath(), null) != null, tool + " is refused without the skill");
        }
        for (String tool : new String[]{"write", "edit"})
            check(Workspace.check(tool, Collections.singletonMap("path", md), workspace.getPath(), null, copies.paths) != null,
                tool + " stays in the workspace");
        check(Workspace.check("read", Collections.singletonMap("path", Grants.canonicalArgs(Collections.singletonMap("path", copy + "/../other")).get("path")),
            workspace.getPath(), null, copies.paths) != null, "no walking out of the copy");

        copies.delete();
        check(!copies.dir.exists(), "copies removed with the session");
        check(source.isDirectory(), "source untouched");
    }

    static void staleAndColliding(File tmp) throws Exception {
        Bytes bytes = new Bytes();
        Store store = load(bytes);
        SkillLibrary library = new SkillLibrary(store, tempDir(tmp, "store"));
        Quarantine quarantine = new Quarantine(tempDir(tmp, "quarantine"));

        // A save planned before the list changed is not committed, and leaves nothing behind.
        File source = skill(tempDir(tmp, "a"), "alpha", "alpha", "Alpha", "1");
        SkillLibrary.Save first = library.plan(library.stage(source, "alpha"));
        SkillLibrary.Save second = library.plan(library.stage(source, "alpha"));
        first.place();
        second.place();
        Store.Skill alpha = first.commit();
        first.cleanUp();
        check(refused(second::commit, "stale save refused").contains("changed"), "stale save message");
        second.cleanUp();
        check(!library.skillDir(second.desired.id).exists(), "uncommitted files removed");
        equal(1, library.approved().size(), "one alpha");
        SkillLibrary.Save update = library.plan(library.stage(source, "alpha"));
        library.addByHand(source, "alpha");
        update.place();
        check(refused(update::commit, "stale update refused").contains("changed"), "stale update message");
        update.cleanUp();
        check(library.approvedDir(alpha.id).isDirectory(), "the committed version survives a stale update");

        SkillLibrary.Save gone = library.plan(library.stage(source, "alpha"));
        gone.place();
        library.remove(alpha.id, quarantine);
        check(refused(gone::commit, "update of a removed skill refused").contains("changed"), "removed message");
        gone.cleanUp();
        library.restore(quarantine.list().get(0), quarantine);

        // Only the version that was shown is approved.
        library.submitPending(alpha.id, skill(tempDir(tmp, "b"), "alpha", "alpha", "Alpha two", "2"), "alpha", "why");
        String shown = store.findSkill(alpha.id).pendingVersion;
        library.rejectPending(alpha.id, "");
        library.submitPending(alpha.id, skill(tempDir(tmp, "c"), "alpha", "alpha", "Alpha three", "3"), "alpha", "why");
        check(refused(() -> library.approvePending(alpha.id, shown), "unseen version refused").contains("changed"), "unseen message");
        library.rejectPending(alpha.id, "");

        // A removed skill cannot be restored over one that has taken its name.
        library.remove(alpha.id, quarantine);
        library.addByHand(source, "alpha");
        Quarantine.Item item = quarantine.list().get(0);
        check(refused(() -> library.restore(item, quarantine), "duplicate name on restore refused").contains("already"), "restore message");
        equal(1, quarantine.list().size(), "it stays in quarantine");

        // Going back cannot take a name another skill now has.
        Store.Skill renamed = library.addByHand(skill(tempDir(tmp, "d"), "old-name", "old-name", "Old", "o"), "old-name");
        String id = renamed.id;
        library.submitPending(id, skill(tempDir(tmp, "e"), "new-name", "new-name", "New", "n"), "new-name", "rename");
        library.approvePending(id, store.findSkill(id).pendingVersion);
        library.addByHand(skill(tempDir(tmp, "f"), "old-name", "old-name", "Other", "x"), "old-name");
        check(refused(() -> library.goBack(id), "duplicate name on go back refused").contains("already"), "go back message");
    }
}
