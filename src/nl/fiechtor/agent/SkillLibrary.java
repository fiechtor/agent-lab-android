package nl.fiechtor.agent;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;

// Pure-Java store of approved and pending skill versions. Metadata lives in Store; exact file
// copies live under the app's own root, outside every workspace. The owner adds skills by hand or
// imports them from an MCP server (#83); imports and the Builder's submissions wait for approval.
final class SkillLibrary {
    static final String STAGING = ".staging";
    final Store store;
    final File root;

    SkillLibrary(Store store, File root) {
        this.store = store;
        this.root = root;
    }

    static final class Staged {
        final File dir;
        final Skills.VersionInfo info;
        boolean claimed;
        Staged(File dir, Skills.VersionInfo info) { this.dir = dir; this.info = info; }
        void discard() { if (!claimed) { try { Quarantine.deleteTree(dir); } catch (IOException ignored) {} } }
    }

    static final class Selection {
        final ArrayList<String> paths = new ArrayList<>();
        final ArrayList<String> ids = new ArrayList<>();
        final ArrayList<String> notices = new ArrayList<>();
        // Where the imported ones came from, by path.
        final HashMap<String,SkillCopies.Origin> origins = new HashMap<>();
    }

    List<Store.Skill> approved() {
        ArrayList<Store.Skill> out = new ArrayList<>();
        for (Store.Skill s : store.skills) if (s.approved()) out.add(s);
        return out;
    }

    List<Store.Skill> pending() {
        ArrayList<Store.Skill> out = new ArrayList<>();
        for (Store.Skill s : store.skills) if (s.pending()) out.add(s);
        return out;
    }

    List<Store.Skill> rejected() {
        ArrayList<Store.Skill> out = new ArrayList<>();
        for (Store.Skill s : store.skills) if (s.rejectedTime > 0) out.add(s);
        return out;
    }

    Store.Skill approvedByName(String name) {
        if (name == null) return null;
        for (Store.Skill s : store.skills)
            if (s.approved() && name.equals(s.name)) return s;
        return null;
    }

    private boolean nameInUse(String name, String exceptId) { return nameHolder(name, exceptId) != null; }

    private Store.Skill nameHolder(String name, String exceptId) {
        for (Store.Skill s : store.skills) {
            if (exceptId != null && s.id.equals(exceptId)) continue;
            if (s.approved() && name.equals(s.name)) return s;
            if (s.pending()) {
                try {
                    Skills.VersionInfo info = Skills.readVersionInfo(versionDir(s.id, s.pendingVersion));
                    if (name.equals(info.name)) return s;
                } catch (IOException ignored) {}
            }
        }
        return null;
    }

    // An imported skill and any other skill never replace each other.
    private void refuseClash(String name, String exceptId) {
        Store.Skill holder = nameHolder(name, exceptId);
        if (holder != null) throw new IllegalArgumentException("There is already a skill called " + name
            + (holder.imported() ? ", from the MCP server " + store.skillServer(holder) : "") + ". Remove that one first.");
    }

    // ---- exact store locations ----

    private static String checkPart(String value, String what) {
        if (value == null || value.isEmpty() || value.equals(".") || value.equals("..")
            || !value.matches("[A-Za-z0-9._-]+"))
            throw new IllegalArgumentException("Invalid " + what + ".");
        return value;
    }

    File skillDir(String skillId) { return new File(root, checkPart(skillId, "skill id")); }
    File versionDir(String skillId, String versionId) {
        return new File(skillDir(skillId), checkPart(versionId, "skill version"));
    }
    private File stagingParent() {
        File dir = new File(root, STAGING);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("Could not create the skill staging folder.");
        return dir;
    }

    // Copies and validates a source folder into the app's staging area. Does not touch Store, so
    // it can run off the UI thread; hand the result to addByHand or submitPending on the UI thread.
    Staged stage(File sourceDir, String fallbackBaseName) throws IOException {
        Skills.Source source = Skills.prepareSource(sourceDir, fallbackBaseName);
        File stagedDir = new File(stagingParent(), UUID.randomUUID().toString());
        try {
            Skills.VersionInfo info = Skills.buildVersionDir(source, stagedDir);
            return new Staged(stagedDir, info);
        } catch (IOException | RuntimeException e) {
            try { Quarantine.deleteTree(stagedDir); } catch (IOException ignored) {}
            throw e instanceof IOException ? (IOException) e : new IOException(e.getMessage(), e);
        }
    }

    // A checked download, with the fingerprint of what the server listed.
    Staged stageImport(File dir, McpSkills.Entry entry) throws IOException {
        Staged staged = stage(dir, entry.name);
        try {
            if (!staged.info.name.equals(entry.name)) throw new IOException("Its name is not what the server listed.");
            Skills.VersionInfo info = new Skills.VersionInfo(staged.info.name, staged.info.description, staged.info.dirName, entry.manifest());
            Skills.writeVersionInfo(staged.dir, info);
            return new Staged(staged.dir, info);
        } catch (IOException e) {
            staged.discard();
            throw e;
        }
    }

    private void moveStaged(Staged staged, File target) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs())
            throw new IOException("Could not create the skill store folder.");
        if (target.exists()) throw new IOException("That skill version already exists.");
        try {
            Files.move(staged.dir.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(staged.dir.toPath(), target.toPath());
        }
        staged.claimed = true;
    }

    // The next number without a folder: a save that never finished can leave one behind.
    private int freeVersion(String skillId, int from) {
        int n = from;
        while (versionDir(skillId, "v" + n).exists()) n++;
        return n;
    }

    private void deleteVersion(String skillId, String versionId) {
        if (versionId == null || versionId.isEmpty()) return;
        try { Quarantine.deleteTree(versionDir(skillId, versionId)); } catch (IOException ignored) {}
    }

    // ---- adding by hand (owner) ----

    Store.Skill addByHand(File sourceDir, String fallbackBaseName) throws IOException {
        Staged staged = stage(sourceDir, fallbackBaseName);
        try {
            return addByHand(staged);
        } finally {
            staged.discard();
        }
    }

    // One by-hand save, in steps so that the file work stays off the UI thread: plan and commit
    // read and write Store, place and cleanUp only move and delete files.
    final class Save {
        final Staged staged;
        final Store.Skill desired;
        final boolean add;
        private final String basedOn;
        private final int basedOnNext;
        private final String obsolete;
        private boolean placed, committed;

        private Save(Staged staged, Store.Skill existing) {
            this.staged = staged;
            add = existing == null;
            desired = add ? new Store.Skill(UUID.randomUUID().toString()) : existing.copy();
            basedOn = desired.currentVersion;
            basedOnNext = desired.nextVersion;
            obsolete = desired.previousVersion;
            desired.name = staged.info.name;
            desired.description = staged.info.description;
            desired.previousVersion = desired.currentVersion;
        }

        void place() throws IOException {
            int n = freeVersion(desired.id, basedOnNext);
            desired.currentVersion = "v" + n;
            desired.nextVersion = n + 1;
            moveStaged(staged, versionDir(desired.id, desired.currentVersion));
            placed = true;
        }

        Store.Skill commit() {
            if (!placed) throw new IllegalStateException("The skill files are not in place.");
            Store.Skill live = store.findSkill(desired.id);
            if (add ? nameInUse(desired.name, null)
                    : live == null || !live.currentVersion.equals(basedOn) || live.nextVersion != basedOnNext)
                throw new IllegalArgumentException("The skill list changed while " + desired.name + " was added. Add it again.");
            Store.Skill saved = store.saveSkill(desired, add);
            committed = true;
            return saved;
        }

        // Removes what the save replaced, or what it left behind when it was not committed.
        void cleanUp() {
            if (committed) { if (!add) deleteVersion(desired.id, obsolete); }
            else if (placed) {
                if (!add) deleteVersion(desired.id, desired.currentVersion);
                else try { Quarantine.deleteTree(skillDir(desired.id)); } catch (IOException ignored) {}
            }
            staged.discard();
        }
    }

    // A second skill with the same name replaces the current version and keeps the old one as the
    // previous version.
    Save plan(Staged staged) {
        if (staged == null || staged.claimed) throw new IllegalStateException("The staged skill has already been used.");
        String name = staged.info.name;
        Store.Skill existing = approvedByName(name);
        if (existing != null && existing.imported()) refuseClash(name, null);
        if (existing == null && nameInUse(name, null))
            throw new IllegalArgumentException("There is already a skill called " + name + ".");
        return new Save(staged, existing);
    }

    Store.Skill addByHand(Staged staged) throws IOException {
        Save save = plan(staged);
        try {
            save.place();
            return save.commit();
        } finally {
            save.cleanUp();
        }
    }

    // ---- Builder submissions and approval (#53 uses these) ----

    Store.Skill submitPending(String skillId, File sourceDir, String fallbackBaseName, String reason) throws IOException {
        Staged staged = stage(sourceDir, fallbackBaseName);
        try {
            return submitPending(skillId, staged, reason);
        } finally {
            staged.discard();
        }
    }

    // Stores an exact copy as a pending version. It does not become active and does not touch any
    // profile. Pass an empty skillId for a new skill; an existing approved skill with the same
    // name is treated as the target of an update.
    Store.Skill submitPending(String skillId, Staged staged, String reason) throws IOException {
        checkSubmission(staged);
        PendingSave save = planPending(skillId, staged, reason);
        try {
            save.place();
            return save.commit();
        } finally {
            save.cleanUp();
        }
    }

    // One Builder submission, split so the file work (stage, place, clean up) stays off the UI
    // thread while the record commit runs there like every other save.
    final class PendingSave {
        final Staged staged;
        final Store.Skill desired;
        final boolean add;
        final String rejectionNotice;
        private final String name, version, basedOnCurrent;
        private final int basedOnNext;
        private boolean placed, committed;

        private PendingSave(Staged staged, Store.Skill existing, String reason) {
            this.staged = staged;
            this.add = existing == null;
            this.desired = add ? new Store.Skill(UUID.randomUUID().toString()) : existing.copy();
            this.name = staged.info.name;
            this.basedOnCurrent = existing == null ? "" : String.valueOf(existing.currentVersion);
            this.basedOnNext = existing == null ? 1 : existing.nextVersion;
            this.rejectionNotice = rejectionNotice(name);
            int number;
            try {
                number = freeVersion(desired.id, desired.nextVersion);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("Invalid skill folder.");
            }
            this.version = "v" + number;
            desired.pendingVersion = version;
            desired.pendingReason = reason == null ? "" : reason;
            desired.pendingTime = System.currentTimeMillis();
            desired.nextVersion = number + 1;
            desired.rejectedName = "";
            desired.rejectedReason = "";
            desired.rejectionNote = "";
            desired.rejectedTime = 0;
        }

        void place() throws IOException {
            if (placed) return;
            moveStaged(staged, versionDir(desired.id, version));
            placed = true;
        }

        Store.Skill commit() {
            if (!placed) throw new IllegalStateException("The skill files are not in place.");
            Store.Skill live = add ? null : store.findSkill(desired.id);
            boolean changed;
            if (add) {
                changed = approvedByName(name) != null || nameInUse(name, null);
            } else {
                changed = live == null || !desired.id.equals(live.id) || live.pending()
                    || !live.approved() || live.nextVersion != basedOnNext
                    || !basedOnCurrent.equals(String.valueOf(live.currentVersion))
                    || nameInUse(name, live.id);
            }
            if (changed)
                throw new IllegalArgumentException("The skill list changed while " + name + " was submitted. Submit it again.");
            Store.Skill saved = store.saveSkill(desired, add);
            committed = true;
            if (!desired.imported()) try { store.clearRejections(name, desired.id); }
            catch (RuntimeException ignored) { /* the submission is saved; the note can be delivered again */ }
            return saved;
        }

        void cleanUp() {
            if (committed) return;
            if (placed) {
                if (add) try { Quarantine.deleteTree(skillDir(desired.id)); } catch (IOException ignored) {}
                else deleteVersion(desired.id, version);
            }
            staged.discard();
        }
    }

    private String rejectionNotice(String name) {
        Store.Skill rejected = null;
        for (Store.Skill s : store.skills) {
            if (s.rejectedTime <= 0 || !name.equals(s.rejectedName)) continue;
            if (rejected == null || s.rejectedTime > rejected.rejectedTime) rejected = s;
        }
        if (rejected == null) return "";
        StringBuilder b = new StringBuilder("The previous submission of ").append(name).append(" was rejected.");
        if (rejected.rejectedReason != null && !rejected.rejectedReason.isEmpty())
            b.append(" Its builder reason was: ").append(rejected.rejectedReason);
        if (rejected.rejectionNote != null && !rejected.rejectionNote.isEmpty())
            b.append(" Note from the owner: ").append(rejected.rejectionNote);
        return b.toString();
    }

    // Builder submissions must be readable on the review screen; call off the UI thread.
    void checkSubmission(Staged staged) {
        if (staged == null || staged.claimed) throw new IllegalStateException("The staged skill has already been used.");
        String readable = Skills.submissionProblem(new File(staged.dir, staged.info.dirName));
        if (readable != null) throw new IllegalArgumentException(readable);
    }

    // Plans a pending submission from a staged copy. Validation uses the current list; commit
    // re-checks so a concurrent change cannot be overwritten.
    PendingSave planPending(String skillId, Staged staged, String reason) {
        if (staged == null || staged.claimed) throw new IllegalStateException("The staged skill has already been used.");
        String name = staged.info.name;
        Store.Skill existing = null;
        if (skillId != null && !skillId.isEmpty()) {
            existing = store.findSkill(skillId);
            if (existing == null) throw new IllegalArgumentException("Skill not found.");
            if (existing.imported()) throw new IllegalArgumentException("Skill " + existing.name + " comes from the MCP server "
                + store.skillServer(existing) + "; only an import changes it.");
            if (existing.pending())
                throw new IllegalArgumentException("There is already a pending version of " + existing.name + ".");
        } else {
            existing = approvedByName(name);
            if (existing != null && existing.imported()) refuseClash(name, null);
            if (existing != null && existing.pending())
                throw new IllegalArgumentException("There is already a pending version of " + existing.name + ".");
        }
        if (nameInUse(name, existing == null ? null : existing.id))
            throw new IllegalArgumentException("There is already a skill called " + name + ".");
        return new PendingSave(staged, existing, reason);
    }

    // ---- imports from an MCP server ----

    static final String NEW = "new", PENDING = "pending", CURRENT = "current", UPDATE = "update";

    // What the app has of a listed skill: nothing, a version waiting for approval, the listed
    // version, or another one.
    String importState(String serverId, McpSkills.Entry entry) {
        Store.Skill s = store.findImported(serverId, entry.uri);
        if (s == null) return NEW;
        if (s.pending()) return PENDING;
        // An entry that cannot be imported is not the approved one, whatever part of it was read.
        if (entry.problem != null) return UPDATE;
        try {
            return Skills.readVersionInfo(versionDir(s.id, s.currentVersion)).manifest.equals(entry.manifest()) ? CURRENT : UPDATE;
        } catch (IOException e) { return UPDATE; }
    }

    // Refuses an import that cannot be saved; also worth asking before the download.
    void checkImport(String serverId, McpSkills.Entry entry) {
        if (entry.problem != null) throw new IllegalArgumentException(entry.problem);
        Store.Skill existing = store.findImported(serverId, entry.uri);
        if (existing != null && existing.pending())
            throw new IllegalArgumentException("A version of " + entry.name + " is already waiting for your approval.");
        refuseClash(entry.name, existing == null ? null : existing.id);
    }

    // A new or changed skill from a server, as a pending version. The approved one stays in use.
    PendingSave planImport(String serverId, McpSkills.Entry entry, Staged staged) {
        if (staged == null || staged.claimed) throw new IllegalStateException("The staged skill has already been used.");
        McpServers.Server server = store.findServer(serverId);
        if (server == null) throw new IllegalArgumentException("The server was deleted.");
        checkImport(serverId, entry);
        PendingSave save = new PendingSave(staged, store.findImported(serverId, entry.uri), "");
        save.desired.serverId = serverId;
        save.desired.serverName = server.name;
        save.desired.uri = entry.uri;
        return save;
    }

    // versionId is the version the owner was shown: nothing else is ever approved.
    Store.Skill approvePending(String skillId, String versionId) throws IOException {
        Store.Skill s = requireSkill(skillId);
        if (!s.pending()) throw new IllegalArgumentException("There is no pending version to approve.");
        if (!s.pendingVersion.equals(versionId))
            throw new IllegalArgumentException("The pending version changed. Look at it again.");
        String pending = s.pendingVersion;
        File pendingDir = versionDir(s.id, pending);
        Skills.skillDirOf(pendingDir);
        Skills.VersionInfo info = Skills.readVersionInfo(pendingDir);
        if (nameInUse(info.name, s.id))
            throw new IllegalArgumentException("There is already a skill called " + info.name + ".");
        Store.Skill desired = s.copy();
        String oldPrevious = s.previousVersion;
        desired.previousVersion = s.currentVersion;
        desired.currentVersion = pending;
        desired.name = info.name;
        desired.description = info.description;
        desired.pendingVersion = "";
        desired.pendingReason = "";
        desired.pendingTime = 0;
        Store.Skill live = store.saveSkill(desired, false);
        deleteVersion(s.id, oldPrevious);
        return live;
    }

    Store.Skill rejectPending(String skillId, String note) throws IOException {
        Store.Skill s = requireSkill(skillId);
        if (!s.pending()) throw new IllegalArgumentException("There is no pending version to reject.");
        String pending = s.pendingVersion;
        if (s.imported()) return rejectImport(s, pending);
        String rejectedName = s.name;
        try {
            rejectedName = Skills.readVersionInfo(versionDir(s.id, pending)).name;
        } catch (IOException ignored) {}
        Store.Skill desired = s.copy();
        desired.pendingVersion = "";
        desired.pendingReason = "";
        desired.pendingTime = 0;
        desired.rejectedName = rejectedName;
        desired.rejectedReason = s.pendingReason;
        desired.rejectionNote = note == null ? "" : note;
        desired.rejectedTime = System.currentTimeMillis();
        Store.Skill live = store.saveSkill(desired, false);
        deleteVersion(s.id, pending);
        return live;
    }

    // There is no Builder to tell. A skill that was never approved goes altogether.
    private Store.Skill rejectImport(Store.Skill s, String pending) {
        if (!s.approved()) {
            store.removeSkill(s.id);
            try { Quarantine.deleteTree(skillDir(s.id)); } catch (IOException ignored) {}
            return s;
        }
        Store.Skill desired = s.copy();
        desired.pendingVersion = "";
        desired.pendingTime = 0;
        Store.Skill live = store.saveSkill(desired, false);
        deleteVersion(s.id, pending);
        return live;
    }

    Store.Skill goBack(String skillId) throws IOException {
        Store.Skill s = requireSkill(skillId);
        if (s.currentVersion.isEmpty() || s.previousVersion.isEmpty())
            throw new IllegalArgumentException("There is no previous version to go back to.");
        Skills.VersionInfo info = Skills.readVersionInfo(versionDir(s.id, s.previousVersion));
        Skills.skillDirOf(versionDir(s.id, s.previousVersion));
        if (nameInUse(info.name, s.id))
            throw new IllegalArgumentException("There is already a skill called " + info.name + ".");
        Store.Skill desired = s.copy();
        String oldCurrent = desired.currentVersion;
        desired.currentVersion = desired.previousVersion;
        desired.previousVersion = oldCurrent;
        desired.name = info.name;
        desired.description = info.description;
        return store.saveSkill(desired, false);
    }

    // ---- files for the approval screen and sessions ----

    File approvedDir(String skillId) throws IOException {
        Store.Skill s = requireSkill(skillId);
        if (!s.approved()) return null;
        return Skills.skillDirOf(versionDir(s.id, s.currentVersion));
    }

    File pendingDir(String skillId) throws IOException {
        Store.Skill s = requireSkill(skillId);
        if (!s.pending()) return null;
        return Skills.skillDirOf(versionDir(s.id, s.pendingVersion));
    }

    Skills.VersionInfo pendingInfo(String skillId) throws IOException {
        Store.Skill s = requireSkill(skillId);
        if (!s.pending()) return null;
        return Skills.readVersionInfo(versionDir(s.id, s.pendingVersion));
    }

    List<Skills.Change> pendingChanges(String skillId) throws IOException {
        Store.Skill s = requireSkill(skillId);
        if (!s.pending()) return new ArrayList<>();
        File before = s.approved() ? approvedDir(skillId) : null;
        return Skills.diff(before, pendingDir(skillId));
    }

    List<String> filesForVersion(String skillId, String versionId) {
        try {
            File vd = versionDir(skillId, versionId);
            Skills.VersionInfo info = Skills.readVersionInfo(vd);
            return Skills.listFiles(new File(vd, info.dirName));
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    // Skills a session should load: only approved versions picked by the profile. A skill whose
    // files are missing or no longer valid is skipped with a notice for the chat.
    Selection selection(Store.Profile profile) {
        Selection out = new Selection();
        if (profile == null) return out;
        for (String id : profile.skills) {
            Store.Skill s = store.findSkill(id);
            if (s == null || !s.approved()) continue;
            String label = s.name.isEmpty() ? "(unnamed)" : s.name;
            try {
                // One saved before the prefix was reserved would clash with a built-in one.
                BuiltinSkills.checkNotReserved(s.name);
                File dir = Skills.skillDirOf(versionDir(s.id, s.currentVersion));
                out.paths.add(dir.getAbsolutePath());
                out.ids.add(s.id);
                if (s.imported()) out.origins.put(dir.getAbsolutePath(), new SkillCopies.Origin(store.skillServer(s), s.uri));
            } catch (Exception e) {
                String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                out.notices.add("Skill " + McpServers.clean(label)
                    + " failed to load, so this session starts without it: " + McpServers.clean(reason));
            }
        }
        return out;
    }

    // ---- removal and quarantine ----

    private Store.Skill requireSkill(String skillId) {
        Store.Skill s = store.findSkill(skillId);
        if (s == null) throw new IllegalArgumentException("Skill not found.");
        return s;
    }

    private Map<String,String> extras(Store.Skill s) {
        LinkedHashMap<String,String> m = new LinkedHashMap<>();
        m.put("skillId", s.id);
        m.put("name", s.name == null ? "" : s.name);
        m.put("description", s.description == null ? "" : s.description);
        m.put("currentVersion", s.currentVersion == null ? "" : s.currentVersion);
        m.put("previousVersion", s.previousVersion == null ? "" : s.previousVersion);
        m.put("pendingVersion", s.pendingVersion == null ? "" : s.pendingVersion);
        m.put("pendingReason", s.pendingReason == null ? "" : s.pendingReason);
        m.put("pendingTime", String.valueOf(s.pendingTime));
        m.put("nextVersion", String.valueOf(s.nextVersion));
        m.put("rejectedName", s.rejectedName == null ? "" : s.rejectedName);
        m.put("rejectedReason", s.rejectedReason == null ? "" : s.rejectedReason);
        m.put("rejectionNote", s.rejectionNote == null ? "" : s.rejectionNote);
        m.put("rejectedTime", String.valueOf(s.rejectedTime));
        if (s.imported()) {
            m.put("serverId", s.serverId);
            m.put("serverName", store.skillServer(s));
            m.put("uri", s.uri);
        }
        return m;
    }

    private static Store.Skill skillFromExtras(Quarantine.Item item) {
        String id = item.extra("skillId");
        if (id == null || id.isEmpty()) throw new IllegalArgumentException("The quarantined skill record is incomplete.");
        Store.Skill s = new Store.Skill(id);
        s.name = item.extra("name");
        s.description = item.extra("description");
        s.currentVersion = item.extra("currentVersion");
        s.previousVersion = item.extra("previousVersion");
        s.pendingVersion = item.extra("pendingVersion");
        s.pendingReason = item.extra("pendingReason");
        s.pendingTime = parseLong(item.extra("pendingTime"));
        int next = 1;
        try { next = Integer.parseInt(item.extra("nextVersion")); } catch (NumberFormatException ignored) {}
        s.nextVersion = Math.max(1, next);
        s.rejectedName = item.extra("rejectedName");
        s.rejectedReason = item.extra("rejectedReason");
        s.rejectionNote = item.extra("rejectionNote");
        s.rejectedTime = parseLong(item.extra("rejectedTime"));
        if (item.extra("uri") != null) {
            s.serverId = String.valueOf(item.extra("serverId"));
            s.serverName = String.valueOf(item.extra("serverName"));
            s.uri = item.extra("uri");
        }
        return s;
    }
    private static long parseLong(String value) {
        try { return Long.parseLong(value); } catch (Exception e) { return 0; }
    }

    // Moves the skill's own folder to quarantine, then removes the record and every profile pick.
    Store.Skill remove(String skillId, Quarantine quarantine) throws IOException {
        Store.Skill s = requireSkill(skillId);
        File dir = skillDir(s.id);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("Could not open the skill folder.");
        Quarantine.Item item = quarantine.put(dir, Quarantine.KIND_SKILL, s.name, extras(s));
        try {
            return store.removeSkill(skillId);
        } catch (RuntimeException e) {
            try { quarantine.restore(item); } catch (IOException ignored) {}
            throw e;
        }
    }

    // Restores a quarantined skill to the shared list. Profile picks are not restored.
    Store.Skill restore(Quarantine.Item item, Quarantine quarantine) throws IOException {
        if (item == null || !Quarantine.KIND_SKILL.equals(item.kind))
            throw new IllegalArgumentException("Not a quarantined skill.");
        Store.Skill s = skillFromExtras(item);
        if (store.findSkill(s.id) != null) throw new IllegalArgumentException("That skill record still exists.");
        if (nameInUse(s.name, s.id))
            throw new IllegalArgumentException("There is already a skill called " + s.name + ". Remove it first.");
        quarantine.restore(item);
        try {
            return store.restoreSkill(s);
        } catch (RuntimeException e) {
            try {
                quarantine.put(new File(item.originalPath), Quarantine.KIND_SKILL, item.label, item.extras());
            } catch (IOException ignored) {}
            throw e;
        }
    }
}
