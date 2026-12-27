package nl.fiechtor.agent;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.View;
import android.widget.*;

import java.io.*;
import java.util.*;

// The Skills screens: the shared list in Settings, adding a folder or zip by hand, and the
// per-profile skill picks in the profile editor. File work runs off the UI thread.
final class SkillsUi {
    static final int REQ_SKILL_FOLDER = 45, REQ_SKILL_ZIP = 46;
    private final MainActivity app;
    private boolean importing;

    SkillsUi(MainActivity app) { this.app = app; }

    private static String versionLabel(String version) {
        if (version == null || version.length() < 2 || version.charAt(0) != 'v') return version == null ? "" : version;
        return version.substring(1);
    }

    private static String message(Throwable e) {
        String m = e == null ? null : e.getMessage();
        return m == null || m.trim().isEmpty() ? "The skill could not be added." : m;
    }

    // Where an imported skill came from, on its card.
    private void origin(LinearLayout box, Store.Skill skill) {
        if (!skill.imported()) return;
        boolean there = app.store.findServer(skill.serverId) != null;
        box.addView(app.text("From " + app.store.skillServer(skill) + (there ? "" : " · server deleted, no updates"), 12, app.MUTED, false));
    }

    // ---- Settings: shared list ----

    void settingsSection(LinearLayout form) {
        form.addView(app.heading("Skills"));
        SkillLibrary library = app.sessions == null ? null : app.sessions.skills;
        List<Store.Skill> list = library == null ? Collections.<Store.Skill>emptyList() : library.approved();
        if (list.isEmpty()) {
            form.addView(app.text("No skills yet. A skill is a folder with a SKILL.md. Add one by picking a folder or zip.",
                14, app.MUTED, false));
            app.space(form, 10);
        }
        for (Store.Skill skill : list) {
            LinearLayout c = app.card();
            c.setClickable(false);
            c.addView(app.text(skill.name, 16, app.WHITE, true));
            app.space(c, 4);
            TextView desc = app.text(McpServers.clean(skill.description), 12, app.MUTED, false);
            desc.setMaxLines(3);
            desc.setEllipsize(TextUtils.TruncateAt.END);
            c.addView(desc);
            origin(c, skill);
            app.space(c, 4);
            String info = "Version " + versionLabel(skill.currentVersion)
                + (skill.previousVersion.isEmpty() ? "" : " · previous version kept")
                + (skill.pending() ? " · update waiting for approval" : "");
            c.addView(app.text(info, 12, app.GREEN, false));
            app.space(c, 8);
            LinearLayout actions = app.row();
            if (!skill.previousVersion.isEmpty()) {
                actions.addView(app.button("Go back", false, () -> goBack(skill)));
                app.marginLeft(actions, app.button("Remove", false, () -> remove(skill)), 6);
            } else {
                TextView remove = app.button("Remove", false, () -> remove(skill));
                remove.setTextColor(app.RED);
                actions.addView(remove);
            }
            c.addView(actions);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = app.dp(8);
            form.addView(c, lp);
        }
        List<Store.Skill> pending = library == null ? Collections.<Store.Skill>emptyList() : library.pending();
        if (!pending.isEmpty()) {
            app.space(form, 8);
            form.addView(app.heading("Waiting for approval"));
            for (Store.Skill skill : pending) {
                LinearLayout c = app.card();
                String title = skill.name == null || skill.name.isEmpty() ? "New skill" : skill.name + " update";
                c.addView(app.text(title, 16, app.WHITE, true));
                app.space(c, 4);
                String reason = skill.imported() ? skill.uri : skill.pendingReason == null || skill.pendingReason.isEmpty()
                    ? "No reason given." : McpServers.clean(skill.pendingReason);
                TextView why = app.text(reason, 12, app.MUTED, false);
                why.setMaxLines(3);
                why.setEllipsize(TextUtils.TruncateAt.END);
                c.addView(why);
                app.space(c, 4);
                c.addView(app.text((skill.imported() ? "From " + app.store.skillServer(skill) : "Submitted by the Builder")
                    + " · waiting for your approval", 12, app.AMBER, false));
                app.space(c, 8);
                c.addView(app.button("Review", false, () -> app.approvalsUi.showSkillApproval(skill.id)));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.bottomMargin = app.dp(8);
                form.addView(c, lp);
            }
            app.space(form, 8);
        }
        LinearLayout add = app.row();
        TextView folder = app.button("Add from folder", false, this::pickFolder);
        TextView zip = app.button("Add from zip", false, this::pickZip);
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, -2, 1);
        add.addView(folder, p1);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, -2, 1);
        p2.leftMargin = app.dp(6);
        add.addView(zip, p2);
        form.addView(add);
        app.space(form, 8);
        form.addView(app.text("Pick a folder or zip that contains a SKILL.md. Each skill is kept in the app's own store and can be picked per profile.",
            12, app.MUTED, false));
    }

    private void remove(Store.Skill skill) {
        if (app.deleting) { app.toast("Wait for the change to finish"); return; }
        app.confirm("Remove skill?", "\"" + skill.name + "\" is removed from every profile and moved to quarantine.", () ->
            app.removeSkillAndQuarantine(skill.id, app::showSettings));
    }

    private void goBack(Store.Skill skill) {
        if (app.deleting) { app.toast("Wait for the change to finish"); return; }
        try {
            Store.Skill changed = app.sessions.skills.goBack(skill.id);
            app.toast("Now using the previous version of " + changed.name);
            app.showSettings();
        } catch (Exception ex) {
            app.alert("Skill error", message(ex));
        }
    }

    // ---- profile editor ----

    // servers holds the MCP servers picked in the same editor.
    void profileSection(LinearLayout form, LinkedHashSet<String> picked, Set<String> servers, Store.Profile existing) {
        form.addView(app.text("Skills", 14, app.WHITE, true));
        app.space(form, 4);
        form.addView(app.text("Pick the shared skills this profile may use. Removing a picked skill stops a running reply for this profile.",
            13, app.MUTED, false));
        app.space(form, 10);
        SkillLibrary library = app.sessions == null ? null : app.sessions.skills;
        List<Store.Skill> list = library == null ? Collections.<Store.Skill>emptyList() : library.approved();
        if (list.isEmpty()) {
            form.addView(app.text("No skills yet. Add one in Settings.", 13, app.MUTED, false));
            app.space(form, 18);
            return;
        }
        LinearLayout box = app.column();
        form.addView(box);
        app.space(form, 18);
        renderProfile(box, picked, servers);
    }

    private void renderProfile(LinearLayout box, LinkedHashSet<String> picked, Set<String> servers) {
        box.removeAllViews();
        SkillLibrary library = app.sessions == null ? null : app.sessions.skills;
        if (library == null) return;
        for (Store.Skill skill : library.approved()) {
            LinearLayout card = app.column();
            app.pad(card, 15, 12);
            card.setBackground(app.shape(app.PANEL, app.LINE, 12));
            LinearLayout head = app.row();
            LinearLayout text = app.column();
            text.addView(app.text(skill.name, 15, app.WHITE, true));
            TextView desc = app.text(McpServers.clean(skill.description), 12, app.MUTED, false);
            desc.setMaxLines(2);
            desc.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(desc);
            origin(text, skill);
            if (skill.imported() && app.store.findServer(skill.serverId) != null) {
                TextView missing = app.text("That server is not picked in this profile, so its tools are missing here.", 12, app.AMBER, false);
                text.addView(missing);
                // The server switches are higher up in the same editor.
                missing.setVisibility(servers.contains(skill.serverId) ? View.GONE : View.VISIBLE);
                final android.view.ViewTreeObserver.OnPreDrawListener follow = () -> {
                    int wanted = servers.contains(skill.serverId) ? View.GONE : View.VISIBLE;
                    if (missing.getVisibility() != wanted) missing.setVisibility(wanted);
                    return true;
                };
                // Only while this card is on screen: the section is rebuilt on every switch.
                head.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                    public void onViewAttachedToWindow(View v) { v.getViewTreeObserver().addOnPreDrawListener(follow); }
                    public void onViewDetachedFromWindow(View v) { v.getViewTreeObserver().removeOnPreDrawListener(follow); }
                });
            }
            app.expand(head, text);
            Switch pick = new Switch(app);
            pick.setChecked(picked.contains(skill.id));
            pick.setContentDescription("Use " + skill.name);
            pick.setOnCheckedChangeListener((v, checked) -> {
                if (checked) picked.add(skill.id); else picked.remove(skill.id);
                renderProfile(box, picked, servers);
            });
            head.addView(pick);
            card.addView(head);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = app.dp(8);
            box.addView(card, lp);
        }
    }

    // ---- adding by hand ----

    private void pickFolder() {
        if (app.deleting || importing) { app.toast(app.deleting ? "Wait for the change to finish" : "Already adding a skill"); return; }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { app.startActivityForResult(intent, REQ_SKILL_FOLDER); }
        catch (Exception e) { app.toast("No folder picker is available"); }
    }

    private void pickZip() {
        if (app.deleting || importing) { app.toast(app.deleting ? "Wait for the change to finish" : "Already adding a skill"); return; }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/x-zip-compressed", "application/octet-stream"});
        try { app.startActivityForResult(intent, REQ_SKILL_ZIP); }
        catch (Exception e) { app.toast("No file picker is available"); }
    }

    boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_SKILL_FOLDER && requestCode != REQ_SKILL_ZIP) return false;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return true;
        Uri uri = data.getData();
        if (requestCode == REQ_SKILL_FOLDER) importFolder(uri); else importZip(uri);
        return true;
    }

    private void importFolder(final Uri treeUri) {
        if (importing || app.deleting) { app.toast("Already adding a skill"); return; }
        importing = true;
        app.toast("Adding skill…");
        final SkillLibrary library = app.sessions.skills;
        final File temp = new File(app.getCacheDir(), "skill-import-" + UUID.randomUUID());
        new Thread(() -> {
            SkillLibrary.Staged staged = null;
            String error = null;
            try {
                copyTreeFromTree(treeUri, temp);
                staged = library.stage(temp, treeDisplayName(treeUri));
            } catch (Exception e) {
                error = message(e);
            } finally {
                try { Quarantine.deleteTree(temp); } catch (IOException ignored) {}
            }
            final SkillLibrary.Staged result = staged;
            final String failure = error;
            SessionManager.INSTANCE.main.post(() -> finishImport(result, failure));
        }, "skill-folder").start();
    }

    private void importZip(final Uri uri) {
        if (importing || app.deleting) { app.toast("Already adding a skill"); return; }
        importing = true;
        app.toast("Adding skill…");
        final SkillLibrary library = app.sessions.skills;
        final File temp = new File(app.getCacheDir(), "skill-import-" + UUID.randomUUID());
        final String fallback = zipFallbackName(uri);
        new Thread(() -> {
            SkillLibrary.Staged staged = null;
            String error = null;
            try {
                InputStream in = app.getContentResolver().openInputStream(uri);
                if (in == null) throw new IOException("Could not open the zip file.");
                try (InputStream stream = in) { Skills.extractZip(stream, temp); }
                staged = library.stage(temp, fallback);
            } catch (Exception e) {
                error = message(e);
            } finally {
                try { Quarantine.deleteTree(temp); } catch (IOException ignored) {}
            }
            final SkillLibrary.Staged result = staged;
            final String failure = error;
            SessionManager.INSTANCE.main.post(() -> finishImport(result, failure));
        }, "skill-zip").start();
    }

    // Runs on the UI thread for the records; the files are moved and deleted on a worker.
    private void finishImport(SkillLibrary.Staged staged, String error) {
        try {
            if (error != null) throw new IllegalArgumentException(error);
            if (staged == null) throw new IllegalArgumentException("Nothing was added.");
            final SkillLibrary.Save save = app.sessions.skills.plan(staged);
            new Thread(() -> {
                String failed = null;
                try { save.place(); }
                catch (Exception e) { failed = message(e); }
                final String failure = failed;
                SessionManager.INSTANCE.main.post(() -> commit(save, failure));
            }, "skill-save").start();
        } catch (Exception ex) {
            if (staged != null) new Thread(staged::discard, "skill-discard").start();
            notAdded(message(ex));
        }
    }

    private void commit(SkillLibrary.Save save, String error) {
        Store.Skill saved = null;
        if (error == null) try { saved = save.commit(); }
        catch (Exception ex) { error = message(ex); }
        new Thread(save::cleanUp, "skill-clean").start();
        if (saved == null) { notAdded(error); return; }
        importing = false;
        if (app.isDestroyed()) return;
        app.showSettings();
        app.toast("Added skill " + saved.name);
    }

    private void notAdded(String error) {
        importing = false;
        if (!app.isDestroyed()) app.alert("Skill not added", error);
    }

    // ---- importing from an MCP server ----

    // Downloads one listed skill, checks it, and opens it for approval.
    void importFromServer(final McpServers.Server server, final McpSkills.Entry entry, final boolean modern) {
        if (importing || app.deleting) { app.toast(app.deleting ? "Wait for the change to finish" : "Already adding a skill"); return; }
        final SkillLibrary library = app.sessions.skills;
        try { library.checkImport(server.id, entry); }
        catch (Exception ex) { notImported(message(ex)); return; }
        importing = true;
        app.toast("Downloading " + entry.name + "…");
        final String url = server.url;
        final LinkedHashMap<String,String> headers = new LinkedHashMap<>(server.headers);
        final File temp = new File(app.getCacheDir(), "skill-import-" + UUID.randomUUID());
        final View screen = app.frame;
        new Thread(() -> {
            SkillLibrary.Staged staged = null;
            String error = null;
            try {
                if (!temp.mkdirs()) throw new IOException("Could not create a temporary folder for the skill.");
                McpClient.readSkill(url, headers, entry, modern, temp, McpUi.TIMEOUT_MS);
                staged = library.stageImport(temp, entry);
            } catch (Exception e) {
                error = e instanceof java.net.SocketTimeoutException ? "The server did not answer in time."
                    : McpServers.redact(message(e), headers.values());
            } finally {
                try { Quarantine.deleteTree(temp); } catch (IOException ignored) {}
            }
            final SkillLibrary.Staged result = staged;
            final String failure = error;
            SessionManager.INSTANCE.main.post(() -> saveImport(library, server.id, url, entry, result, failure, screen));
        }, "skill-download").start();
    }

    private void saveImport(SkillLibrary library, String serverId, String url, McpSkills.Entry entry,
            SkillLibrary.Staged staged, String error, View screen) {
        final SkillLibrary.PendingSave save;
        try {
            if (error != null) throw new IllegalArgumentException(error);
            McpServers.Server now = library.store.findServer(serverId);
            if (now == null || !now.url.equals(url)) throw new IllegalArgumentException("The server was changed meanwhile.");
            save = library.planImport(serverId, entry, staged);
        } catch (Exception ex) {
            if (staged != null) new Thread(staged::discard, "skill-discard").start();
            notImported(message(ex));
            return;
        }
        new Thread(() -> {
            String failed = null;
            try { save.place(); }
            catch (Exception e) { failed = message(e); }
            final String failure = failed;
            SessionManager.INSTANCE.main.post(() -> {
                Store.Skill saved = null;
                String problem = failure;
                if (problem == null) try { saved = save.commit(); }
                catch (Exception ex) { problem = message(ex); }
                new Thread(save::cleanUp, "skill-clean").start();
                if (saved == null) { notImported(problem); return; }
                importing = false;
                if (!app.isDestroyed() && app.frame == screen) app.approvalsUi.showSkillApproval(saved.id);
                else SessionManager.INSTANCE.syncApprovals();
            });
        }, "skill-save").start();
    }

    private void notImported(String error) {
        importing = false;
        if (!app.isDestroyed()) app.alert("Skill not imported", error);
    }

    // ---- Android content URIs for folders ----

    private void copyTreeFromTree(Uri treeUri, File dest) throws IOException {
        if (!dest.mkdirs() && !dest.isDirectory())
            throw new IOException("Could not create a temporary folder for the skill.");
        String rootId = DocumentsContract.getTreeDocumentId(treeUri);
        copyDocChildren(treeUri, rootId, dest, new HashSet<String>());
    }

    private void copyDocChildren(Uri treeUri, String docId, File dest, Set<String> seen) throws IOException {
        if (!seen.add(docId)) throw new IOException("The chosen folder contains a loop.");
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId);
        Cursor cursor = null;
        try {
            cursor = app.getContentResolver().query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null);
            if (cursor == null) throw new IOException("Could not read the chosen folder.");
            int idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            int nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            int mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
            if (idCol < 0 || nameCol < 0 || mimeCol < 0)
                throw new IOException("Could not read the chosen folder.");
            while (cursor.moveToNext()) {
                String id = cursor.getString(idCol);
                String name = cursor.getString(nameCol);
                String mime = cursor.getString(mimeCol);
                if (name == null) throw new IOException("A file in the chosen folder has no name.");
                String safe = Skills.safeSegment(name);
                File target = new File(dest, safe);
                if (target.exists()) throw new IOException("The folder lists " + safe + " twice.");
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    if (!target.mkdirs() && !target.isDirectory())
                        throw new IOException("Could not create a folder for the skill.");
                    copyDocChildren(treeUri, id, target, seen);
                } else {
                    Uri fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id);
                    InputStream in = app.getContentResolver().openInputStream(fileUri);
                    if (in == null) throw new IOException("Could not read " + safe + ".");
                    try (InputStream source = in; FileOutputStream out = new FileOutputStream(target)) {
                        byte[] buf = new byte[32768];
                        int n;
                        while ((n = source.read(buf)) != -1) out.write(buf, 0, n);
                    }
                }
            }
        } finally {
            if (cursor != null) cursor.close();
        }
    }

    private String treeDisplayName(Uri treeUri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
            String name = displayName(docUri);
            if (name != null && !name.trim().isEmpty()) return name;
        } catch (Exception ignored) {}
        return "skill";
    }

    private String zipFallbackName(Uri uri) {
        String name = displayName(uri);
        if (name == null || name.trim().isEmpty()) return "skill";
        if (name.toLowerCase(Locale.ROOT).endsWith(".zip")) name = name.substring(0, name.length() - 4);
        return name.trim().isEmpty() ? "skill" : name;
    }

    private String displayName(Uri uri) {
        String name = null;
        Cursor cursor = null;
        try {
            cursor = app.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) name = cursor.getString(index);
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        if (name == null || name.trim().isEmpty()) name = uri.getLastPathSegment();
        return name == null ? "" : name;
    }
}
