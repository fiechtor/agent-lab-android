package nl.fiechtor.agent;

import android.graphics.Typeface;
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

    private SettingsUi ui() { return app.settingsUi; }

    private static String message(Throwable e) {
        String m = e == null ? null : e.getMessage();
        return m == null || m.trim().isEmpty() ? "The change could not be made." : m;
    }

    // ---- pending proposals in Settings ----

    void pending(LinearLayout form) {
        for (Proposals.Proposal p : new ArrayList<>(app.store.proposals))
            ui().link(form, "Builder proposal · " + SettingsSearch.count(p.changes.size(), "change"), McpServers.clean(p.reason),
                () -> showProposal(p.id));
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
        ui().open(new SettingsUi.Screen("tools:approve-skill:" + skillId, "Approve skill", form -> loadSkillApproval(form, skillId)));
    }

    private void loadSkillApproval(final LinearLayout form, final String skillId) {
        final Store.Skill live = app.store.findSkill(skillId);
        if (live == null || !live.pending()) {
            form.addView(app.text("That skill is no longer waiting for approval.", 14, app.MUTED, false));
            return;
        }
        final String shownVersion = live.pendingVersion;
        final String currentVersion = live.currentVersion == null ? "" : live.currentVersion;
        form.addView(app.text("Loading the submission…", 14, app.MUTED, false));
        final View screen = app.frame;
        final SkillLibrary library = app.sessions.skills;
        new Thread(() -> {
            String error = null;
            Skills.VersionInfo info = null;
            List<Skills.FilePreview> previews = null;
            try {
                File versionDir = library.versionDir(skillId, shownVersion);
                info = Skills.readVersionInfo(versionDir);
                File pendingDir = Skills.skillDirOf(versionDir);
                File before = currentVersion.isEmpty() ? null
                    : Skills.skillDirOf(library.versionDir(skillId, currentVersion));
                previews = Skills.reviewChanges(before, pendingDir);
            } catch (Exception ex) {
                error = message(ex);
            }
            final String failure = error;
            final Skills.VersionInfo loadedInfo = info;
            final List<Skills.FilePreview> loadedPreviews = previews;
            SessionManager.INSTANCE.main.post(() -> {
                if (app.isDestroyed() || !ui().showing(screen)) return;
                if (!stillPending(skillId, shownVersion)) {
                    app.toast("That skill changed. Open it again.");
                    ui().close("tools:approve-skill:");
                    return;
                }
                if (failure != null) {
                    app.alert("Skill error", failure);
                    ui().close("tools:approve-skill:");
                    return;
                }
                buildSkillApproval(form, skillId, shownVersion, loadedInfo, loadedPreviews, library);
            });
        }, "skill-review").start();
    }

    private boolean stillPending(String skillId, String version) {
        Store.Skill s = app.store == null ? null : app.store.findSkill(skillId);
        return s != null && s.pending() && version.equals(s.pendingVersion);
    }

    private void buildSkillApproval(LinearLayout form, final String skillId, final String shownVersion,
            Skills.VersionInfo info, List<Skills.FilePreview> previews, final SkillLibrary library) {
        Store.Skill live = app.store.findSkill(skillId);
        if (live == null || info == null) { ui().close("tools:approve-skill:"); return; }
        form.removeAllViews();
        form.addView(app.text("Skill", 11, app.MUTED, true));
        form.addView(app.text(Proposals.visibleText(info.name), 19, app.WHITE, true));
        app.space(form, 4);
        form.addView(app.text(Proposals.visibleText(info.description), 14, app.MUTED, false));
        app.space(form, 14);
        final boolean imported = live.imported();
        if (imported) {
            form.addView(app.heading("From an MCP server"));
            form.addView(app.text(app.store.skillServer(live), 15, app.WHITE, false));
            form.addView(app.text(Proposals.visibleText(live.uri), 12, app.MUTED, false));
        } else {
            form.addView(app.heading("Builder's reason"));
            form.addView(app.text(Proposals.visibleText(live.pendingReason), 15, app.WHITE, false));
        }
        app.space(form, 14);
        form.addView(app.heading("Tools added"));
        form.addView(app.text("None. A skill adds instructions and scripts, not tools.", 14, app.MUTED, false));
        app.space(form, 14);
        form.addView(app.heading("Files"));
        if (previews == null || previews.isEmpty()) {
            form.addView(app.text("No file changes.", 14, app.MUTED, false));
            app.space(form, 8);
        } else {
            for (Skills.FilePreview preview : previews) {
                String verb = "added".equals(preview.type) ? "Added" : "removed".equals(preview.type) ? "Removed" : "Changed";
                int color = "added".equals(preview.type) ? app.GREEN : "removed".equals(preview.type) ? app.RED : app.WHITE;
                form.addView(app.text(verb + " · " + Proposals.visibleText(preview.path), 13, color, true));
                app.space(form, 4);
                if ("removed".equals(preview.type)) {
                    addFileSide(form, "Old", preview.oldText);
                } else if ("added".equals(preview.type)) {
                    addFileSide(form, "New", preview.newText);
                } else {
                    addFileSide(form, "Old", preview.oldText);
                    addFileSide(form, "New", preview.newText);
                }
                app.space(form, 10);
            }
        }
        form.addView(app.heading("Last test run"));
        form.addView(app.text("Skills get no test run. Read the files above before approving.", 14, app.MUTED, false));
        app.space(form, 14);
        TextView warning = app.text(imported
            ? "The server wrote this, and the agent will follow it. In a profile with the shell, its commands and scripts run like any other shell command and can reach the provider key and all app data. An allowed-tools line in it grants nothing."
            : "Approved code is fully trusted: it runs inside the engine process, like the shell, and can reach the provider key and all app data.",
            13, app.RED, true);
        warning.setLineSpacing(app.dp(2), 1f);
        form.addView(warning);
        app.space(form, 16);
        final boolean[] busy = {false};
        form.addView(app.button("Approve skill", true, () -> {
            if (busy[0] || app.deleting) return;
            if (!stillPending(skillId, shownVersion)) {
                app.toast("That skill changed. Open it again.");
                ui().close("tools:approve-skill:");
                return;
            }
            busy[0] = true;
            try {
                Store.Skill saved = library.approvePending(skillId, shownVersion);
                app.sessions.syncApprovals();
                app.toast("Approved " + saved.name + ". Pick it in a profile to use it.");
                ui().close("tools:approve-skill:");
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
        if (!imported) {
            form.addView(note);
            app.space(form, 8);
        }
        TextView reject = app.button("Reject skill", false, () -> {
            if (busy[0] || app.deleting) return;
            if (!stillPending(skillId, shownVersion)) {
                app.toast("That skill changed. Open it again.");
                ui().close("tools:approve-skill:");
                return;
            }
            busy[0] = true;
            app.hideKeyboard(note);
            try {
                Store.Skill saved = library.rejectPending(skillId, note.getText().toString().trim());
                app.sessions.syncApprovals();
                app.toast("Rejected " + (saved.rejectedName.isEmpty() ? imported ? info.name : "the skill" : saved.rejectedName));
                ui().close("tools:approve-skill:");
            } catch (Exception ex) {
                busy[0] = false;
                app.alert("Skill error", message(ex));
            }
        });
        reject.setTextColor(app.RED);
        form.addView(reject);
    }

    private void addFileSide(LinearLayout form, String label, Skills.PreviewText side) {
        if (side == null || !side.present) return;
        form.addView(app.text(label, 11, app.MUTED, true));
        app.space(form, 3);
        if (!side.shown) {
            TextView note = app.text(side.note(), 13, app.AMBER, false);
            note.setLineSpacing(app.dp(1), 1f);
            form.addView(note);
            app.space(form, 8);
            return;
        }
        String shown = Proposals.visibleText(side.text);
        if (shown.isEmpty()) shown = "(empty file)";
        TextView content = app.text(shown, 12, app.WHITE, false);
        content.setTypeface(Typeface.MONOSPACE);
        content.setTextIsSelectable(true);
        content.setLineSpacing(app.dp(1), 1f);
        content.setBackground(app.shape(app.BG, app.LINE, 8));
        app.pad(content, 10, 8);
        form.addView(content);
        app.space(form, 8);
    }

    private void addDetail(LinearLayout card, String label, String value) {
        card.addView(app.text(label, 11, app.MUTED, true));
        app.space(card, 3);
        TextView detail = app.text(value == null || value.isEmpty() ? "(empty)" : value, 12, app.WHITE, false);
        detail.setTypeface(Typeface.MONOSPACE);
        detail.setTextIsSelectable(true);
        detail.setLineSpacing(app.dp(1), 1f);
        detail.setBackground(app.shape(app.BG, app.LINE, 8));
        app.pad(detail, 8, 6);
        card.addView(detail);
        app.space(card, 6);
    }

    private String providerText(Store store, String providerId) {
        Store.Provider p = store == null ? null : store.findProvider(providerId);
        return Proposals.visibleText(p == null ? String.valueOf(providerId) : p.label() + " (" + p.id + ")");
    }

    private String ruleArgsText(Proposals.Change c) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String,String> entry : c.args.entrySet()) {
            if (b.length() > 0) b.append('\n');
            b.append(entry.getKey()).append(" = ").append(Proposals.ruleValueText(entry.getValue()));
        }
        return b.toString();
    }

    private void addChangeDetails(LinearLayout card, Proposals.Change c) {
        Store store = app.store;
        if (Proposals.CREATE_PROFILE.equals(c.type)) {
            addDetail(card, "Profile settings", providerText(store, c.provider) + " · model "
                + Proposals.visibleText(c.model) + " · thinking " + Proposals.visibleText(c.thinking));
            addDetail(card, "System prompt", Proposals.visibleText(c.systemPrompt));
            addDetail(card, "Initial grants (ordinary defaults)", Proposals.defaultGrantsText());
        } else if (Proposals.EDIT_PROFILE.equals(c.type)) {
            Store.Profile current = store == null ? null : store.findProfile(c.profile);
            if (current != null) {
                if (c.has("name")) {
                    addDetail(card, "Old name", Proposals.visibleText(current.name));
                    addDetail(card, "New name", Proposals.visibleText(c.name));
                }
                if (c.has("systemPrompt")) {
                    addDetail(card, "Old system prompt", Proposals.visibleText(current.systemPrompt));
                    addDetail(card, "New system prompt", Proposals.visibleText(c.systemPrompt));
                }
                if (c.has("provider")) {
                    addDetail(card, "Old provider", providerText(store, current.providerId));
                    addDetail(card, "New provider", providerText(store, c.provider));
                }
                if (c.has("model")) {
                    addDetail(card, "Old model", Proposals.visibleText(current.model));
                    addDetail(card, "New model", Proposals.visibleText(c.model));
                }
                if (c.has("thinking")) {
                    addDetail(card, "Old thinking", Proposals.visibleText(current.thinking));
                    addDetail(card, "New thinking", Proposals.visibleText(c.thinking));
                }
            } else if (c.has("systemPrompt")) {
                addDetail(card, "New system prompt", Proposals.visibleText(c.systemPrompt));
            }
        } else if (Proposals.ADD_RULE.equals(c.type) || Proposals.DELETE_RULE.equals(c.type)) {
            addDetail(card, "Full rule arguments", ruleArgsText(c));
        }
    }

    // ---- proposal checklist screen ----

    void showProposal(final String id) {
        if (app.deleting) { app.toast("Wait for the change to finish"); return; }
        Proposals.Proposal p = app.store == null ? null : app.store.findProposal(id);
        if (p == null) {
            app.toast("That proposal is no longer waiting.");
            // A cold start from the notification has nothing drawn yet.
            if (app.inSettings()) ui().refresh();
            else {
                if (app.runtime == null) app.openCurrentSelection();
                app.showChat();
            }
            return;
        }
        ui().open(new SettingsUi.Screen("tools:proposal:" + id, "Proposal", form -> drawProposal(form, id)));
    }

    private void drawProposal(LinearLayout form, String id) {
        Proposals.Proposal p = app.store.findProposal(id);
        if (p == null) {
            form.addView(app.text("That proposal is no longer waiting.", 14, app.MUTED, false));
            return;
        }
        form.addView(app.text("Builder's proposal", 22, app.WHITE, true));
        app.space(form, 4);
        form.addView(app.text("Tap-only review. Unticking a change drops anything that depends on it. Nothing is applied until you tap Apply.",
            13, app.MUTED, false));
        app.space(form, 14);
        form.addView(app.heading("Builder's reason"));
        TextView reason = app.text(Proposals.visibleText(p.reason), 15, app.WHITE, false);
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
                addChangeDetails(card, c);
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
                ui().close("tools:proposal:" + proposal.id);
            });
        }

        void rejectAll() {
            if (busy || app.deleting) return;
            busy = true;
            try {
                app.store.removeProposal(proposal.id);
                app.sessions.syncApprovals();
                app.toast("Proposal rejected");
                ui().close("tools:proposal:" + proposal.id);
            } catch (Exception ex) {
                busy = false;
                app.alert("Proposal error", message(ex));
            }
        }
    }
}
