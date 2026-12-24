package nl.fiechtor.agent;

import android.text.InputType;
import android.view.View;
import java.io.File;
import android.widget.*;

import java.util.*;

// Full-screen review of the Builder's submissions: pending skills with their files and
// warning, and proposal checklists where the owner ticks changes to apply.
final class ApprovalsUi {
    private final MainActivity app;

    ApprovalsUi(MainActivity app) { this.app = app; }

    private static String message(Throwable e) {
        String m = e == null ? null : e.getMessage();
        return m == null || m.trim().isEmpty() ? "The change could not be made." : m;
    }

    // ---- pending proposal list in Settings ----

    void proposalsSection(LinearLayout form) {
        if (app.store == null || app.store.proposals.isEmpty()) return;
        form.addView(app.heading("Proposals"));
        for (Proposals.Proposal p : new ArrayList<>(app.store.proposals)) {
            LinearLayout c = app.card();
            c.addView(app.text("Builder proposal · " + p.changes.size() + " change" + (p.changes.size() == 1 ? "" : "s"),
                16, app.WHITE, true));
            app.space(c, 4);
            TextView reason = app.text(McpServers.clean(p.reason), 13, app.MUTED, false);
            reason.setMaxLines(3);
            reason.setEllipsize(android.text.TextUtils.TruncateAt.END);
            c.addView(reason);
            app.space(c, 8);
            c.addView(app.button("Review", false, () -> showProposal(p.id)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = app.dp(8);
            form.addView(c, lp);
        }
        app.space(form, 18);
    }

    // ---- skill approval screen ----

    void showSkillApproval(final String skillId) {
        if (app.deleting) { app.toast("Wait for the change to finish"); return; }
        final Store.Skill live = app.store == null ? null : app.store.findSkill(skillId);
        if (live == null || !live.pending()) {
            app.toast("That skill is no longer waiting for approval.");
            app.showSettings();
            return;
        }
        final String shownVersion = live.pendingVersion;
        final String currentVersion = live.currentVersion == null ? "" : live.currentVersion;
        final LinearLayout form = app.page("Approve skill", app::showSettings);
        form.addView(app.text("Loading the submission…", 14, app.MUTED, false));
        final View screen = app.frame;
        final SkillLibrary library = app.sessions.skills;
        new Thread(() -> {
            String error = null;
            Skills.VersionInfo info = null;
            List<Skills.Change> changes = null;
            try {
                File versionDir = library.versionDir(skillId, shownVersion);
                info = Skills.readVersionInfo(versionDir);
                File pendingDir = Skills.skillDirOf(versionDir);
                File before = currentVersion.isEmpty() ? null
                    : Skills.skillDirOf(library.versionDir(skillId, currentVersion));
                changes = Skills.diff(before, pendingDir);
            } catch (Exception ex) {
                error = message(ex);
            }
            final String failure = error;
            final Skills.VersionInfo loadedInfo = info;
            final List<Skills.Change> loadedChanges = changes;
            SessionManager.INSTANCE.main.post(() -> {
                if (app.isDestroyed() || app.frame != screen) return;
                if (!stillPending(skillId, shownVersion)) {
                    app.toast("That skill changed. Open it again.");
                    app.showSettings();
                    return;
                }
                if (failure != null) {
                    app.alert("Skill error", failure);
                    app.showSettings();
                    return;
                }
                buildSkillApproval(form, skillId, shownVersion, loadedInfo, loadedChanges, library);
            });
        }, "skill-review").start();
    }

    private boolean stillPending(String skillId, String version) {
        Store.Skill s = app.store == null ? null : app.store.findSkill(skillId);
        return s != null && s.pending() && version.equals(s.pendingVersion);
    }

    private void buildSkillApproval(LinearLayout form, final String skillId, final String shownVersion,
            Skills.VersionInfo info, List<Skills.Change> changes, final SkillLibrary library) {
        Store.Skill live = app.store.findSkill(skillId);
        if (live == null || info == null) { app.showSettings(); return; }
        form.removeAllViews();
        form.addView(app.text("Approve skill", 22, app.WHITE, true));
        app.space(form, 6);
        form.addView(app.text("Skill", 11, app.MUTED, true));
        form.addView(app.text(info.name, 19, app.WHITE, true));
        app.space(form, 4);
        form.addView(app.text(McpServers.clean(info.description), 14, app.MUTED, false));
        app.space(form, 14);
        form.addView(app.heading("Builder's reason"));
        form.addView(app.text(McpServers.clean(live.pendingReason), 15, app.WHITE, false));
        app.space(form, 14);
        form.addView(app.heading("Tools added"));
        form.addView(app.text("None. A skill adds instructions and scripts, not tools.", 14, app.MUTED, false));
        app.space(form, 14);
        form.addView(app.heading("Files"));
        if (changes == null || changes.isEmpty()) {
            form.addView(app.text("No file changes.", 14, app.MUTED, false));
            app.space(form, 8);
        } else {
            for (Skills.Change change : changes) {
                String verb = "added".equals(change.type) ? "Added" : "removed".equals(change.type) ? "Removed" : "Changed";
                int color = "added".equals(change.type) ? app.GREEN : "removed".equals(change.type) ? app.RED : app.WHITE;
                form.addView(app.text(verb + " · " + McpServers.clean(change.path), 13, color, false));
                app.space(form, 4);
            }
            app.space(form, 8);
        }
        form.addView(app.heading("Last test run"));
        form.addView(app.text("Skills get no test run. Read the files above before approving.", 14, app.MUTED, false));
        app.space(form, 14);
        TextView warning = app.text("Approved code is fully trusted: it runs inside the engine process, like the shell, and can reach the provider key and all app data.",
            13, app.RED, true);
        warning.setLineSpacing(app.dp(2), 1f);
        form.addView(warning);
        app.space(form, 16);
        final boolean[] busy = {false};
        form.addView(app.button("Approve skill", true, () -> {
            if (busy[0] || app.deleting) return;
            if (!stillPending(skillId, shownVersion)) {
                app.toast("That skill changed. Open it again.");
                app.showSettings();
                return;
            }
            busy[0] = true;
            try {
                Store.Skill saved = library.approvePending(skillId, shownVersion);
                app.sessions.syncApprovals();
                app.toast("Approved " + saved.name + ". Pick it in a profile to use it.");
                app.showSettings();
            } catch (Exception ex) {
                busy[0] = false;
                app.alert("Skill error", message(ex));
            }
        }));
        app.space(form, 14);
        form.addView(app.text("Reject", 11, app.MUTED, true));
        app.space(form, 4);
        final EditText note = new EditText(app);
        note.setTextSize(15); note.setTextColor(app.WHITE); note.setHintTextColor(app.MUTED);
        note.setHint("Optional note to the Builder");
        note.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        note.setMinLines(2); note.setMaxLines(5);
        note.setBackground(app.shape(app.PANEL, app.LINE, 10));
        app.pad(note, 13, 12);
        form.addView(note);
        app.space(form, 8);
        TextView reject = app.button("Reject skill", false, () -> {
            if (busy[0] || app.deleting) return;
            if (!stillPending(skillId, shownVersion)) {
                app.toast("That skill changed. Open it again.");
                app.showSettings();
                return;
            }
            busy[0] = true;
            app.hideKeyboard(note);
            try {
                Store.Skill saved = library.rejectPending(skillId, note.getText().toString().trim());
                app.sessions.syncApprovals();
                app.toast("Rejected " + (saved.rejectedName.isEmpty() ? "the skill" : saved.rejectedName));
                app.showSettings();
            } catch (Exception ex) {
                busy[0] = false;
                app.alert("Skill error", message(ex));
            }
        });
        reject.setTextColor(app.RED);
        form.addView(reject);
    }

    // ---- proposal checklist screen ----

    void showProposal(final String id) {
        if (app.deleting) { app.toast("Wait for the change to finish"); return; }
        Proposals.Proposal p = app.store == null ? null : app.store.findProposal(id);
        if (p == null) {
            app.toast("That proposal is no longer waiting.");
            app.showSettings();
            return;
        }
        LinearLayout form = app.page("Proposal", app::showSettings);
        form.addView(app.text("Builder's proposal", 22, app.WHITE, true));
        app.space(form, 4);
        form.addView(app.text("Tap-only review. Unticking a change drops anything that depends on it. Nothing is applied until you tap Apply.",
            13, app.MUTED, false));
        app.space(form, 14);
        form.addView(app.heading("Builder's reason"));
        TextView reason = app.text(McpServers.clean(p.reason), 15, app.WHITE, false);
        reason.setLineSpacing(app.dp(2), 1f);
        form.addView(reason);
        app.space(form, 16);
        form.addView(app.heading("Changes"));
        new ProposalChecklist(p, form).build();
    }

    private final class ProposalChecklist {
        final Proposals.Proposal proposal;
        final LinearLayout form;
        final int total;
        final boolean[] selected;
        final CheckBox[] boxes;
        TextView apply;
        boolean updating, busy;

        ProposalChecklist(Proposals.Proposal proposal, LinearLayout form) {
            this.proposal = proposal;
            this.form = form;
            this.total = proposal.changes.size();
            this.selected = new boolean[total];
            Arrays.fill(selected, true);
            this.boxes = new CheckBox[total];
        }

        boolean dependenciesMet(int index) {
            for (int dep : proposal.changes.get(index).dependsOn)
                if (dep < 0 || dep >= total || !selected[dep]) return false;
            return true;
        }

        void normalize() {
            boolean changed = true;
            while (changed) {
                changed = false;
                for (int i = 0; i < total; i++) {
                    if (selected[i] && !dependenciesMet(i)) { selected[i] = false; changed = true; }
                }
            }
        }

        void build() {
            for (int i = 0; i < total; i++) {
                final int index = i;
                Proposals.Change c = proposal.changes.get(i);
                LinearLayout card = app.column();
                app.pad(card, 12, 10);
                card.setBackground(app.shape(app.PANEL, app.LINE, 10));
                CheckBox box = new CheckBox(app);
                box.setText(Proposals.describe(c, app.store));
                box.setTextSize(14);
                box.setTextColor(app.WHITE);
                box.setOnCheckedChangeListener((v, checked) -> {
                    if (updating) return;
                    selected[index] = checked;
                    normalize();
                    refresh();
                });
                boxes[i] = box;
                card.addView(box);
                String risk = Proposals.risk(c, app.store);
                if (risk != null) {
                    TextView riskText = app.text("Risky · " + risk, 12, app.RED, true);
                    riskText.setLineSpacing(app.dp(1), 1f);
                    card.addView(riskText);
                }
                if (!c.dependsOn.isEmpty()) {
                    card.addView(app.text("Depends on: " + Proposals.dependencyLabel(proposal, i), 12, app.MUTED, false));
                }
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.bottomMargin = app.dp(8);
                form.addView(card, lp);
            }
            apply = app.button("Apply " + total + " of " + total, true, this::applySelected);
            form.addView(apply);
            app.space(form, 8);
            TextView reject = app.button("Reject all", false, this::rejectAll);
            reject.setTextColor(app.RED);
            form.addView(reject);
            refresh();
        }

        void refresh() {
            updating = true;
            int count = 0;
            for (int i = 0; i < total; i++) {
                boxes[i].setChecked(selected[i]);
                boxes[i].setEnabled(dependenciesMet(i));
                if (selected[i]) count++;
            }
            updating = false;
            if (apply != null) {
                apply.setText("Apply " + count + " of " + total);
                apply.setEnabled(count > 0);
                apply.setAlpha(count > 0 ? 1f : .45f);
            }
        }

        void applySelected() {
            if (busy || app.deleting) return;
            LinkedHashSet<Integer> chosen = new LinkedHashSet<>();
            for (int i = 0; i < total; i++) if (selected[i]) chosen.add(i);
            if (chosen.isEmpty()) return;
            busy = true;
            apply.setEnabled(false);
            app.applyProposal(proposal, chosen, error -> {
                if (app.isDestroyed()) return;
                if (error != null) {
                    busy = false;
                    refresh();
                    app.alert("Proposal error", error);
                    return;
                }
                app.toast("Applied " + chosen.size() + " of " + total + " changes");
                app.showSettings();
            });
        }

        void rejectAll() {
            if (busy || app.deleting) return;
            busy = true;
            try {
                app.store.removeProposal(proposal.id);
                app.sessions.syncApprovals();
                app.toast("Proposal rejected");
                app.showSettings();
            } catch (Exception ex) {
                busy = false;
                app.alert("Proposal error", message(ex));
            }
        }
    }
}
