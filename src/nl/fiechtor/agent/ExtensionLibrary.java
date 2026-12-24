package nl.fiechtor.agent;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.util.*;

// Pure-Java store of approved and pending extension versions. Metadata lives in Store; exact
// file copies live under the app's own root, outside every workspace. Extensions are only
// submitted by the Builder; the owner reviews and approves them.
final class ExtensionLibrary {
    static final String STAGING = ".staging";
    final Store store;
    final File root;

    ExtensionLibrary(Store store, File root) {
        this.store = store;
        this.root = root;
    }

    List<Store.Extension> approved() {
        ArrayList<Store.Extension> out = new ArrayList<>();
        for (Store.Extension e : store.extensions) if (e.approved()) out.add(e);
        return out;
    }

    List<Store.Extension> pending() {
        ArrayList<Store.Extension> out = new ArrayList<>();
        for (Store.Extension e : store.extensions) if (e.pending()) out.add(e);
        return out;
    }

    List<Store.Extension> rejected() {
        ArrayList<Store.Extension> out = new ArrayList<>();
        for (Store.Extension e : store.extensions) if (e.rejectedTime > 0) out.add(e);
        return out;
    }

    Store.Extension approvedByName(String name) {
        if (name == null) return null;
        for (Store.Extension e : store.extensions)
            if (e.approved() && name.equals(e.name)) return e;
        return null;
    }

    // ---- exact store locations ----

    private static String checkPart(String value, String what) {
        if (value == null || value.isEmpty() || value.equals(".") || value.equals("..")
            || !value.matches("[A-Za-z0-9._-]+"))
            throw new IllegalArgumentException("Invalid " + what + ".");
        return value;
    }

    File extensionDir(String extensionId) { return new File(root, checkPart(extensionId, "extension id")); }
    File versionDir(String extensionId, String versionId) {
        return new File(extensionDir(extensionId), checkPart(versionId, "extension version"));
    }
    private File stagingParent() {
        File dir = new File(root, STAGING);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("Could not create the extension staging folder.");
        return dir;
    }

    // Copies and validates a source folder into the app's staging area. Does not touch Store,
    // so it can run off the UI thread.
    Staged stage(File sourceDir) throws IOException {
        Extensions.Manifest manifest = Extensions.inspect(sourceDir);
        File stagedDir = new File(stagingParent(), UUID.randomUUID().toString());
        try {
            Skills.copyTree(sourceDir, stagedDir);
            Extensions.Manifest copied = Extensions.inspect(stagedDir);
            if (!copied.name.equals(manifest.name))
                throw new IOException("The extension changed while it was being copied.");
            return new Staged(stagedDir, copied);
        } catch (IOException | RuntimeException e) {
            try { Quarantine.deleteTree(stagedDir); } catch (IOException ignored) {}
            throw e instanceof IOException ? (IOException) e : new IOException(e.getMessage(), e);
        }
    }

    // Convenience for tests and callers that supply a fallback name (extensions have their own manifest name).
    Staged stage(File sourceDir, String ignored) throws IOException { return stage(sourceDir); }

    private void moveStaged(Staged staged, File target) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs())
            throw new IOException("Could not create the extension store folder.");
        if (target.exists()) throw new IOException("That extension version already exists.");
        try {
            Files.move(staged.dir.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(staged.dir.toPath(), target.toPath());
        }
        staged.claimed = true;
    }

    private int freeVersion(String extensionId, int from) {
        int n = from;
        while (versionDir(extensionId, "v" + n).exists()) n++;
        return n;
    }

    private void deleteVersion(String extensionId, String versionId) {
        if (versionId == null || versionId.isEmpty()) return;
        try { Quarantine.deleteTree(versionDir(extensionId, versionId)); } catch (IOException ignored) {}
    }

    static final class Staged {
        final File dir;
        final Extensions.Manifest manifest;
        boolean claimed;
        Staged(File dir, Extensions.Manifest manifest) { this.dir = dir; this.manifest = manifest; }
        void discard() { if (!claimed) { try { Quarantine.deleteTree(dir); } catch (IOException ignored) {} } }
    }

    // Builder submissions must be readable on the review screen; call off the UI thread.
    void checkSubmission(Staged staged) {
        if (staged == null || staged.claimed) throw new IllegalStateException("The staged extension has already been used.");
        String readable = Extensions.submissionProblem(staged.dir);
        if (readable != null) throw new IllegalArgumentException(readable);
    }

    // Plans a pending submission from a staged copy. Validation uses the current list; commit
    // re-checks so a concurrent change cannot be overwritten.
    PendingSave planPending(String extensionId, Staged staged, String reason) {
        if (staged == null || staged.claimed) throw new IllegalStateException("The staged extension has already been used.");
        Extensions.Manifest manifest = staged.manifest;
        Store.Extension existing = null;
        if (extensionId != null && !extensionId.isEmpty()) {
            existing = store.findExtension(extensionId);
            if (existing == null) throw new IllegalArgumentException("Extension not found.");
            if (!manifest.name.equals(existing.name))
                throw new IllegalArgumentException("Extension name cannot be changed to " + manifest.name + ".");
        } else {
            existing = approvedByName(manifest.name);
        }
        if (existing != null && existing.pending())
            throw new IllegalArgumentException("There is already a pending version of " + existing.name + ".");
        if (nameInUse(manifest.name, existing == null ? null : existing.id))
            throw new IllegalArgumentException("There is already an extension called " + manifest.name + ".");
        String clash = toolConflict(manifest, existing == null ? null : existing.id);
        if (clash != null) throw new IllegalArgumentException(clash);
        return new PendingSave(staged, existing, reason);
    }

    final class PendingSave {
        final Staged staged;
        final Extensions.Manifest manifest;
        final Store.Extension desired;
        final boolean add;
        final String rejectionNotice;
        private final String name, version, basedOnCurrent;
        private final int basedOnNext;
        private boolean placed, committed;

        private PendingSave(Staged staged, Store.Extension existing, String reason) {
            this.staged = staged;
            this.manifest = staged.manifest;
            this.add = existing == null;
            this.desired = add ? new Store.Extension(UUID.randomUUID().toString()) : existing.copy();
            this.name = staged.manifest.name;
            this.basedOnCurrent = existing == null ? "" : String.valueOf(existing.currentVersion);
            this.basedOnNext = existing == null ? 1 : existing.nextVersion;
            this.rejectionNotice = rejectionNotice(name);
            int number;
            try { number = freeVersion(desired.id, desired.nextVersion); }
            catch (RuntimeException e) { throw new IllegalArgumentException("Invalid extension folder."); }
            this.version = "v" + number;
            desired.pendingVersion = version;
            desired.pendingName = manifest.name;
            desired.pendingDescription = manifest.description;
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

        Store.Extension commit() {
            if (!placed) throw new IllegalStateException("The extension files are not in place.");
            Store.Extension live = add ? null : store.findExtension(desired.id);
            boolean changed;
            if (add) {
                changed = approvedByName(name) != null || nameInUse(name, null)
                    || toolConflict(manifest, null) != null;
            } else {
                changed = live == null || !desired.id.equals(live.id) || live.pending()
                    || !live.approved() || live.nextVersion != basedOnNext
                    || !basedOnCurrent.equals(String.valueOf(live.currentVersion))
                    || !name.equals(live.name) || nameInUse(name, live.id)
                    || toolConflict(manifest, live.id) != null;
            }
            if (changed)
                throw new IllegalArgumentException("The extension list changed while " + name + " was submitted. Submit it again.");
            Store.Extension saved = store.saveExtension(desired, add);
            committed = true;
            try { store.clearExtensionRejections(name, desired.id); }
            catch (RuntimeException ignored) { /* saved; the note can be delivered again */ }
            return saved;
        }

        void cleanUp() {
            if (committed) return;
            if (placed) {
                if (add) try { Quarantine.deleteTree(extensionDir(desired.id)); } catch (IOException ignored) {}
                else deleteVersion(desired.id, version);
            }
            staged.discard();
        }
    }

    private String rejectionNotice(String name) {
        Store.Extension rejected = null;
        for (Store.Extension e : store.extensions) {
            if (e.rejectedTime <= 0 || !name.equals(e.rejectedName)) continue;
            if (rejected == null || e.rejectedTime > rejected.rejectedTime) rejected = e;
        }
        if (rejected == null) return "";
        StringBuilder b = new StringBuilder("The previous submission of ").append(name).append(" was rejected.");
        if (rejected.rejectedReason != null && !rejected.rejectedReason.isEmpty())
            b.append(" Its builder reason was: ").append(rejected.rejectedReason);
        if (rejected.rejectionNote != null && !rejected.rejectionNote.isEmpty())
            b.append(" Note from the owner: ").append(rejected.rejectionNote);
        return b.toString();
    }

    private String pendingNameOf(Store.Extension e) {
        if (e.pendingName != null && !e.pendingName.isEmpty()) return e.pendingName;
        try { return Extensions.read(versionDir(e.id, e.pendingVersion)).name; }
        catch (IOException ex) { return ""; }
    }

    private boolean nameInUse(String name, String exceptId) {
        if (name == null) return false;
        for (Store.Extension e : store.extensions) {
            if (exceptId != null && e.id.equals(exceptId)) continue;
            if (e.approved() && name.equals(e.name)) return true;
            if (e.pending() && name.equals(pendingNameOf(e))) return true;
        }
        return false;
    }

    private String toolConflict(Extensions.Manifest manifest, String exceptId) {
        for (Store.Extension e : store.extensions) {
            if (exceptId != null && e.id.equals(exceptId)) continue;
            if (e.approved()) {
                for (Extensions.Tool tool : manifest.tools)
                    if (e.tools.contains(tool.name))
                        return "The tool " + tool.name + " is already provided by the extension " + e.name + ".";
            }
            if (e.pending()) {
                try {
                    Extensions.Manifest other = Extensions.read(versionDir(e.id, e.pendingVersion));
                    for (Extensions.Tool tool : manifest.tools)
                        if (other.tool(tool.name) != null)
                            return "The tool " + tool.name + " is already provided by the extension " + other.name + ".";
                } catch (IOException ignored) {}
            }
        }
        return null;
    }

    Store.Extension submitPending(File sourceDir, String reason) throws IOException {
        Staged staged = stage(sourceDir);
        try { return submitPending("", staged, reason); }
        finally { staged.discard(); }
    }

    Store.Extension submitPending(String extensionId, Staged staged, String reason) throws IOException {
        checkSubmission(staged);
        PendingSave save = planPending(extensionId, staged, reason);
        try {
            save.place();
            return save.commit();
        } finally {
            save.cleanUp();
        }
    }

    Store.Extension approvePending(String extensionId, String versionId) throws IOException {
        Store.Extension live;
        try { live = approvePending(extensionId, versionId, null); }
        catch (IOException e) { throw e; }
        catch (RuntimeException e) { throw e; }
        catch (Exception e) { throw new IOException(e.getMessage(), e); }
        store.clearExtensionTest(live.name);
        return live;
    }

    // rawValues null keeps the live shared settings unchanged; otherwise the submitted values
    // are merged over the live set after validation and saved atomically with the approval.
    Store.Extension approvePending(String extensionId, String versionId, Map<String,String> rawValues)
            throws Exception {
        Store.Extension s = requireExtension(extensionId);
        if (!s.pending()) throw new IllegalArgumentException("There is no pending version to approve.");
        if (!s.pendingVersion.equals(versionId))
            throw new IllegalArgumentException("The pending version changed. Look at it again.");
        File pendingDir = versionDir(s.id, s.pendingVersion);
        Extensions.Manifest manifest = Extensions.inspect(pendingDir);
        if (nameInUse(manifest.name, s.id))
            throw new IllegalArgumentException("There is already an extension called " + manifest.name + ".");
        String clash = toolConflict(manifest, s.id);
        if (clash != null) throw new IllegalArgumentException(clash);
        LinkedHashMap<String,String> merged = null;
        if (rawValues != null) {
            LinkedHashMap<String,String> normalized = Extensions.normalizeValues(manifest, rawValues);
            merged = new LinkedHashMap<>();
            if (s.approved()) merged.putAll(store.extensionSettings(manifest.name));
            for (Extensions.Setting setting : manifest.settings) merged.remove(setting.key);
            merged.putAll(normalized);
        }
        Store.Extension desired = s.copy();
        LinkedHashSet<String> oldTools = new LinkedHashSet<>(s.tools);
        String oldPrevious = s.previousVersion;
        desired.previousVersion = s.currentVersion;
        desired.previousDigest = s.approved() ? s.digest : "";
        desired.currentVersion = s.pendingVersion;
        desired.digest = Extensions.treeDigest(pendingDir);
        desired.name = manifest.name;
        desired.description = manifest.description;
        desired.tools.clear();
        for (Extensions.Tool tool : manifest.tools) desired.tools.add(tool.name);
        desired.pendingVersion = "";
        desired.pendingName = "";
        desired.pendingDescription = "";
        desired.pendingReason = "";
        desired.pendingTime = 0;
        Store.Extension live = merged == null
            ? store.saveExtension(desired, false)
            : store.saveApprovedExtension(desired, manifest.name, merged, true);
        HashSet<String> removed = new HashSet<>(oldTools);
        removed.removeAll(desired.tools);
        store.pruneExtensionTools(removed);
        deleteVersion(s.id, oldPrevious);
        return live;
    }

    Store.Extension rejectPending(String extensionId, String note) throws IOException {
        Store.Extension s = requireExtension(extensionId);
        if (!s.pending()) throw new IllegalArgumentException("There is no pending version to reject.");
        Extensions.Manifest manifest = Extensions.read(versionDir(s.id, s.pendingVersion));
        Store.Extension desired = s.copy();
        desired.pendingVersion = "";
        desired.pendingName = "";
        desired.pendingDescription = "";
        desired.pendingReason = "";
        desired.pendingTime = 0;
        desired.rejectedName = manifest.name;
        desired.rejectedReason = s.pendingReason;
        desired.rejectionNote = note == null ? "" : note;
        desired.rejectedTime = System.currentTimeMillis();
        Store.Extension live = store.saveExtension(desired, false);
        deleteVersion(s.id, s.pendingVersion);
        store.clearExtensionTest(manifest.name);
        return live;
    }

    Store.Extension goBack(String extensionId) throws IOException {
        Store.Extension s = requireExtension(extensionId);
        if (s.currentVersion.isEmpty() || s.previousVersion.isEmpty())
            throw new IllegalArgumentException("There is no previous version to go back to.");
        Extensions.Manifest manifest = Extensions.inspect(versionDir(s.id, s.previousVersion));
        if (nameInUse(manifest.name, s.id))
            throw new IllegalArgumentException("There is already an extension called " + manifest.name + ".");
        String clash = toolConflict(manifest, s.id);
        if (clash != null) throw new IllegalArgumentException(clash);
        Store.Extension desired = s.copy();
        LinkedHashSet<String> oldTools = new LinkedHashSet<>(s.tools);
        String oldCurrent = desired.currentVersion;
        String oldDigest = desired.digest;
        desired.currentVersion = desired.previousVersion;
        desired.digest = desired.previousDigest;
        desired.previousVersion = oldCurrent;
        desired.previousDigest = oldDigest;
        desired.name = manifest.name;
        desired.description = manifest.description;
        desired.tools.clear();
        for (Extensions.Tool tool : manifest.tools) desired.tools.add(tool.name);
        Store.Extension live = store.saveExtension(desired, false);
        HashSet<String> removed = new HashSet<>(oldTools);
        removed.removeAll(desired.tools);
        store.pruneExtensionTools(removed);
        return live;
    }

    Store.Extension requireExtension(String extensionId) {
        Store.Extension e = store.findExtension(extensionId);
        if (e == null) throw new IllegalArgumentException("Extension not found.");
        return e;
    }

    Extensions.Manifest approvedManifest(Store.Extension e) throws IOException {
        if (e == null || !e.approved()) throw new IOException("Extension not approved.");
        return Extensions.inspect(versionDir(e.id, e.currentVersion));
    }

    private static void verifyApproved(Store.Extension e, File dir) throws IOException {
        if (e.digest == null || e.digest.isEmpty())
            throw new IOException("Its approved files have no recorded integrity hash.");
        if (!e.digest.equals(Extensions.treeDigest(dir)))
            throw new IOException("Its approved files changed on disk.");
    }

    Extensions.Manifest pendingManifest(Store.Extension e) throws IOException {
        if (e == null || !e.pending()) throw new IOException("No pending extension version.");
        return Extensions.read(versionDir(e.id, e.pendingVersion));
    }

    File approvedDir(String extensionId) throws IOException {
        Store.Extension e = requireExtension(extensionId);
        if (!e.approved()) return null;
        return versionDir(e.id, e.currentVersion);
    }

    File pendingDir(String extensionId) throws IOException {
        Store.Extension e = requireExtension(extensionId);
        if (!e.pending()) return null;
        return versionDir(e.id, e.pendingVersion);
    }

    // ---- settings ----

    LinkedHashMap<String,String> settingsFor(String name) { return store.extensionSettings(name); }

    LinkedHashMap<String,String> saveSettings(String name, Extensions.Manifest manifest,
            Map<String,String> raw) throws Exception {
        LinkedHashMap<String,String> normalized = Extensions.normalizeValues(manifest, raw);
        LinkedHashMap<String,String> merged = new LinkedHashMap<>(store.extensionSettings(name));
        for (Extensions.Setting setting : manifest.settings) merged.remove(setting.key);
        merged.putAll(normalized);
        store.setExtensionSettings(name, merged);
        return normalized;
    }

    // ---- selection for a session ----

    static final class Runtime {
        final String id, name, digest;
        final File sourceDir;
        final Extensions.Manifest manifest;
        final String settingsJson;
        final ArrayList<String> tools;
        Runtime(String id, String name, String digest, File sourceDir, Extensions.Manifest manifest,
                String settingsJson, List<String> tools) {
            this.id = id; this.name = name; this.digest = digest; this.sourceDir = sourceDir;
            this.manifest = manifest; this.settingsJson = settingsJson; this.tools = new ArrayList<>(tools);
        }
    }

    static final class Selection {
        final ArrayList<Runtime> extensions = new ArrayList<>();
        final ArrayList<String> toolNames = new ArrayList<>();
        final ArrayList<String> notices = new ArrayList<>();
    }

    Selection selection(Store.Profile profile) {
        Selection out = new Selection();
        if (profile == null) return out;
        for (String id : profile.extensions) {
            Store.Extension e = store.findExtension(id);
            if (e == null || !e.approved()) continue;
            String label = e.name == null || e.name.isEmpty() ? e.id : e.name;
            try {
                File dir = versionDir(e.id, e.currentVersion);
                verifyApproved(e, dir);
                Extensions.Manifest manifest = Extensions.inspect(dir);
                if (!manifest.name.equals(e.name))
                    throw new IOException("Its manifest no longer matches the approved version.");
                ArrayList<String> granted = new ArrayList<>();
                for (Extensions.Tool tool : manifest.tools) {
                    String level = profile.grants.get(tool.name);
                    if (Store.GRANT_ASK.equals(level) || Store.GRANT_ALLOW.equals(level)) granted.add(tool.name);
                }
                if (granted.isEmpty()) continue;
                LinkedHashMap<String,String> stored = store.extensionSettings(manifest.name);
                ArrayList<String> missing = Extensions.missingRequired(manifest, stored);
                if (!missing.isEmpty()) {
                    StringBuilder names = new StringBuilder();
                    for (String key : missing) {
                        if (names.length() > 0) names.append(", ");
                        Extensions.Setting setting = manifest.setting(key);
                        names.append(setting == null || setting.label.isEmpty() ? key : "\"" + setting.label + "\"");
                    }
                    out.notices.add("Extension " + McpServers.clean(label)
                        + " needs the required setting " + names + ", so its tools are unavailable.");
                    continue;
                }
                String settingsJson = Extensions.settingsJson(manifest, stored);
                out.extensions.add(new Runtime(e.id, manifest.name, e.digest, dir, manifest, settingsJson, granted));
                out.toolNames.addAll(granted);
            } catch (Exception ex) {
                String reason = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                out.notices.add("Extension " + McpServers.clean(label)
                    + " failed to load, so this session starts without it: " + McpServers.clean(reason));
            }
        }
        return out;
    }

    // ---- removal and quarantine ----

    private static Map<String,String> extras(Store.Extension e) {
        LinkedHashMap<String,String> m = new LinkedHashMap<>();
        m.put("extensionId", e.id);
        m.put("name", e.name == null ? "" : e.name);
        m.put("description", e.description == null ? "" : e.description);
        m.put("currentVersion", e.currentVersion == null ? "" : e.currentVersion);
        m.put("previousVersion", e.previousVersion == null ? "" : e.previousVersion);
        m.put("digest", e.digest == null ? "" : e.digest);
        m.put("previousDigest", e.previousDigest == null ? "" : e.previousDigest);
        m.put("pendingVersion", e.pendingVersion == null ? "" : e.pendingVersion);
        m.put("pendingName", e.pendingName == null ? "" : e.pendingName);
        m.put("pendingDescription", e.pendingDescription == null ? "" : e.pendingDescription);
        m.put("pendingReason", e.pendingReason == null ? "" : e.pendingReason);
        m.put("pendingTime", String.valueOf(e.pendingTime));
        m.put("nextVersion", String.valueOf(e.nextVersion));
        m.put("rejectedName", e.rejectedName == null ? "" : e.rejectedName);
        m.put("rejectedReason", e.rejectedReason == null ? "" : e.rejectedReason);
        m.put("rejectionNote", e.rejectionNote == null ? "" : e.rejectionNote);
        m.put("rejectedTime", String.valueOf(e.rejectedTime));
        m.put("tools", String.join(",", e.tools));
        return m;
    }

    private static Store.Extension extensionFromExtras(Quarantine.Item item) {
        String id = item.extra("extensionId");
        if (id == null || id.isEmpty()) throw new IllegalArgumentException("The quarantined extension record is incomplete.");
        Store.Extension e = new Store.Extension(id);
        e.name = item.extra("name");
        e.description = item.extra("description");
        e.currentVersion = item.extra("currentVersion");
        e.previousVersion = item.extra("previousVersion");
        e.digest = item.extra("digest");
        e.previousDigest = item.extra("previousDigest");
        e.pendingVersion = item.extra("pendingVersion");
        e.pendingName = item.extra("pendingName");
        e.pendingDescription = item.extra("pendingDescription");
        e.pendingReason = item.extra("pendingReason");
        e.pendingTime = parseLong(item.extra("pendingTime"));
        int next = 1;
        try { next = Integer.parseInt(item.extra("nextVersion")); } catch (NumberFormatException ignored) {}
        e.nextVersion = Math.max(1, next);
        e.rejectedName = item.extra("rejectedName");
        e.rejectedReason = item.extra("rejectedReason");
        e.rejectionNote = item.extra("rejectionNote");
        e.rejectedTime = parseLong(item.extra("rejectedTime"));
        String tools = item.extra("tools");
        if (tools != null && !tools.isEmpty()) for (String t : tools.split(",")) if (!t.isEmpty()) e.tools.add(t);
        return e;
    }

    private static long parseLong(String value) {
        try { return Long.parseLong(value); } catch (Exception e) { return 0; }
    }

    Store.Extension remove(String extensionId, Quarantine quarantine) throws IOException {
        Store.Extension e = requireExtension(extensionId);
        File dir = extensionDir(e.id);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("Could not open the extension folder.");
        Quarantine.Item item = quarantine.put(dir, Quarantine.KIND_EXTENSION, e.displayName(), extras(e));
        try {
            return store.removeExtension(extensionId);
        } catch (RuntimeException ex) {
            try { quarantine.restore(item); } catch (IOException ignored) {}
            throw ex;
        }
    }

    Store.Extension restore(Quarantine.Item item, Quarantine quarantine) throws IOException {
        if (item == null || !Quarantine.KIND_EXTENSION.equals(item.kind))
            throw new IllegalArgumentException("Not a quarantined extension.");
        Store.Extension e = extensionFromExtras(item);
        if (store.findExtension(e.id) != null) throw new IllegalArgumentException("That extension record still exists.");
        if (e.approved() && nameInUse(e.name, e.id))
            throw new IllegalArgumentException("There is already an extension called " + e.name + ". Remove it first.");
        if (!e.tools.isEmpty()) {
            Extensions.Manifest fake = new Extensions.Manifest(e.name == null ? "" : e.name,
                e.description == null ? "" : e.description,
                toTools(e.tools), Collections.<Extensions.Setting>emptyList());
            String clash = toolConflict(fake, e.id);
            if (clash != null) throw new IllegalArgumentException(clash);
        }
        quarantine.restore(item);
        try {
            return store.restoreExtension(e);
        } catch (RuntimeException ex) {
            try {
                quarantine.put(new File(item.originalPath), Quarantine.KIND_EXTENSION, item.label, item.extras());
            } catch (IOException ignored) {}
            throw ex;
        }
    }

    private static ArrayList<Extensions.Tool> toTools(Collection<String> names) {
        ArrayList<Extensions.Tool> out = new ArrayList<>();
        for (String name : names) out.add(new Extensions.Tool(name, ""));
        return out;
    }
}
