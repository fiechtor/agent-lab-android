package nl.fiechtor.agent;

import android.app.AlertDialog;
import android.view.View;
import android.widget.*;
import java.util.*;

// The Routing category in Settings: the app-wide decision and extraction models and a Test action.
// A test calls the provider off the UI thread and reports only its outcome.
final class RoutingUi {
    private final MainActivity app;
    private int decisionTest, extractionTest;

    RoutingUi(MainActivity app) { this.app = app; }

    private SettingsUi ui() { return app.settingsUi; }

    void screen(LinearLayout form) {
        ui().note(form, "Simple commands can skip the LLM.",
            "App-wide decision and extraction models on the provider's /decisions endpoint. Spoken and short typed commands use them when a profile turns routing on.");
        SettingsDraft.Part part = ui().draft().part("routing", "");
        String ha = part.sync("ha", app.store.homeAssistantServerId);
        // A server picked here and then deleted is no longer picked.
        if (!ha.isEmpty() && app.store.findServer(ha) == null) part.reset("ha");
        part.sync("decisionProvider", app.store.decisionProviderId);
        part.sync("decisionModel", app.store.decisionModel);
        part.sync("extractionProvider", app.store.extractionProviderId);
        part.sync("extractionModel", app.store.extractionModel);
        part.saver = new Saver();

        ui().section(form, "Home Assistant");
        String[] ids = new String[app.store.mcpServers.size() + 1], names = new String[ids.length];
        ids[0] = "";
        names[0] = "None";
        for (int i = 1; i < ids.length; i++) {
            ids[i] = app.store.mcpServers.get(i - 1).id;
            names[i] = app.store.mcpServers.get(i - 1).name;
        }
        ui().choice(form, "Server", ids, names, part, "ha", null);
        ui().note(form, "The MCP server that is Home Assistant.",
            "A profile must also pick it and grant each tool a routed command uses; reading device names uses no grant.");
        if (app.store.mcpServers.isEmpty()) ui().warn(form, "Add an MCP server first.", app.MUTED);

        model(form, part, true);
        model(form, part, false);
        ui().section(form, "Timed commands");
        timedCard(form);
        ui().section(form, "Router log");
        ui().note(form, "What the router did and why.",
            "Each message the router looked at: its outcome, the reason, timings and the models' answers. Also shown under the message in chat. Stored on this phone only.");
        form.addView(app.button("Show router log", false, this::showLog));
    }

    private void showLog() {
        java.io.File profiles = new java.io.File(app.getFilesDir(), "profiles");
        String report = RouteTrace.report(RouteTrace.recent(profiles, 50));
        TextView text = app.text(report.isEmpty() ? "Nothing routed yet." : report, 13, app.FG, false);
        text.setTextIsSelectable(true);
        app.pad(text, 20, 12);
        android.widget.ScrollView scroll = new android.widget.ScrollView(app);
        scroll.addView(text);
        app.sheet(new android.app.AlertDialog.Builder(app).setTitle("Router log").setView(scroll)
            .setPositiveButton("Close", null)
            .setNeutralButton("Copy", (dialog, which) -> {
                ((android.content.ClipboardManager) app.getSystemService(android.content.Context.CLIPBOARD_SERVICE))
                    .setPrimaryClip(android.content.ClipData.newPlainText("Router log", report));
                app.toast("Copied");
            })
            .setNegativeButton("Clear", (dialog, which) -> RouteTrace.clear(profiles)));
    }

    private final class Saver extends SettingsDraft.Saver {
        @Override String screen(SettingsDraft.Part part) { return "category:routing"; }
        @Override SettingsDraft.Problem check(SettingsDraft.Part part) {
            for (String kind : new String[]{"decision", "extraction"}) {
                String model = part.get(kind + "Model").trim();
                if (model.isEmpty()) continue;
                try {
                    Store.Provider p = app.store.findProvider(part.get(kind + "Provider"));
                    if (p == null) throw new IllegalArgumentException("Choose a provider for the " + kind + " model.");
                    if (!p.decisionAllowed()) throw new IllegalArgumentException("That provider cannot be used for decision models.");
                    Store.checkModel(model);
                } catch (Exception ex) { return new SettingsDraft.Problem(kind, ex.getMessage()); }
            }
            return null;
        }
        @Override SettingsDraft.Step save(SettingsDraft.Part part) {
            app.store.setHomeAssistantServer(part.get("ha"));
            app.store.setDecisionModel(part.get("decisionProvider"), part.get("decisionModel"));
            app.store.setExtractionModel(part.get("extractionProvider"), part.get("extractionModel"));
            return null;
        }
    }

    private void timedCard(LinearLayout form) {
        app.sessions.ensureTimed(app);
        List<TimedCommands.Entry> entries = app.sessions.timed == null
            ? new ArrayList<TimedCommands.Entry>() : app.sessions.timed.entries();
        entries.sort(Comparator.comparingLong(e -> e.dueAt));
        boolean exact = TimedAlarm.canScheduleExact(app);
        ui().note(form, "One-off delays and clock times.",
            "One-off delays and clock times for routed spoken commands. Alarms & reminders access is needed to schedule them.");
        LinearLayout access = app.card();
        access.setClickable(false);
        access.addView(app.text("Alarms & reminders", 15, app.FG, true));
        app.space(access, 4);
        access.addView(app.text(exact ? "Allowed. Timed commands run at their time."
            : "Off. Timed commands cannot be scheduled or armed until it is allowed.", 12, exact ? app.GREEN : app.AMBER, false));
        if (!exact) {
            app.space(access, 8);
            access.addView(app.button("Allow Alarms & reminders", false, app::requestExactAlarmAccess));
        }
        form.addView(access);
        app.space(form, 8);
        if (entries.isEmpty()) {
            form.addView(app.text("Nothing scheduled.", 13, app.MUTED, false));
            return;
        }
        for (TimedCommands.Entry e : entries) {
            LinearLayout r = app.column();
            app.pad(r, 14, 11);
            r.setBackground(app.shape(app.PANEL, app.LINE, 10));
            String said = e.utterance == null ? "" : e.utterance.trim();
            String action = Routing.actionPhrase(new Router.Call(e.tool, e.args, 0, null));
            r.addView(app.text(said.isEmpty() ? action : said, 15, app.FG, true));
            app.space(r, 3);
            String profile = e.profileName == null || e.profileName.isEmpty() ? "Profile" : e.profileName;
            String due = TimedCommands.isTomorrow(e.dueAt)
                ? "Tomorrow at " + TimedCommands.clock(e.dueAt) : app.date(e.dueAt);
            r.addView(app.text(due + " · " + profile + (e.inFlight ? " · running now" : ""), 12,
                e.inFlight ? app.AMBER : app.GREEN, false));
            if (!said.isEmpty()) {
                app.space(r, 3);
                r.addView(app.text(action, 12, app.MUTED, false));
            }
            if (!e.inFlight) {
                app.space(r, 8);
                final String id = e.id;
                r.addView(app.button("Cancel", false, () -> {
                    if (app.sessions.cancelTimed(id)) ui().refresh();
                    else app.toast("The command could not be cancelled");
                }));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = app.dp(8);
            form.addView(r, lp);
        }
    }

    private static final class Result {
        final String of, text;
        final int color;
        final boolean running;
        Result(String of, String text, int color, boolean running) { this.of = of; this.text = text; this.color = color; this.running = running; }
    }
    private final HashMap<String,Result> results = new HashMap<>();

    private void model(LinearLayout form, SettingsDraft.Part part, final boolean decision) {
        String title = decision ? "Decision model" : "Extraction model";
        String kind = decision ? "decision" : "extraction";
        String suggested = decision ? Store.SUGGESTED_DECISION_MODEL : Store.SUGGESTED_EXTRACTION_MODEL;
        ui().section(form, title);
        ui().note(form, decision ? "Sorts a spoken command." : "Reads values from a spoken command.",
            (decision ? "Sorts a spoken command: act at once, read a value first, or hand it to the LLM."
                : "Reads the brightness, temperature, duration and clock time from a spoken command.")
            + "\n\nThe engine's provider list gives chat models only; type the model ID. Suggested: " + suggested + ".");
        Store.Provider provider = app.store.findProvider(part.get(kind + "Provider"));
        ui().link(form, title + " provider", provider == null ? "Choose" : provider.label(),
            () -> pickProvider(title + " provider", part, kind + "Provider"));
        String model = part.get(kind + "Model");
        ui().link(form, title + " ID", model.isEmpty() ? "Type an ID" : model, () ->
            app.showModelSelector(title, app.store.findProvider(part.get(kind + "Provider")), part.get(kind + "Model"), true,
                (picked, levels) -> {
                    part.set(kind + "Model", picked == null ? "" : picked);
                    ui().refresh();
                }));

        // The last test of this model. It lives here because the screen may be redrawn while it runs.
        final String tested = part.get(kind + "Provider") + "\n" + part.get(kind + "Model");
        Result last = results.get(kind);
        if (last != null && !last.of.equals(tested)) last = null;
        final TextView status = app.text(last == null ? "" : last.text, 12, last == null ? app.MUTED : last.color, false);
        status.setLineSpacing(app.dp(2), 1f);
        TextView test = app.button("Test " + kind + " model", false, () -> {});
        if (last != null && last.running) { test.setEnabled(false); test.setAlpha(.6f); }
        test.setOnClickListener(v -> {
            Store.Provider p = app.store.findProvider(part.get(kind + "Provider"));
            String modelId = part.get(kind + "Model").trim();
            if (p == null) { status.setTextColor(app.RED); status.setText("Choose a provider."); return; }
            if (!p.decisionAllowed()) { status.setTextColor(app.RED); status.setText("That provider cannot be used for decision models."); return; }
            if (p.needsSignIn()) { status.setTextColor(app.RED); status.setText("Provider needs sign-in. Sign in in Settings first."); return; }
            if (p.keyError) { status.setTextColor(app.RED); status.setText("Stored key unavailable. Update the provider first."); return; }
            String base = p.decisionBase();
            if (base == null || base.isEmpty()) { status.setTextColor(app.RED); status.setText("That provider has no decision endpoint."); return; }
            if (modelId.isEmpty()) { status.setTextColor(app.RED); status.setText("Enter a model ID."); return; }
            String savedProviderId = decision ? app.store.decisionProviderId : app.store.extractionProviderId;
            String savedModelId = decision ? app.store.decisionModel : app.store.extractionModel;
            if (!p.id.equals(savedProviderId) || !modelId.equals(savedModelId)) {
                status.setTextColor(app.AMBER);
                status.setText("Save first; Test uses the saved model.");
                return;
            }
            final int request = decision ? ++decisionTest : ++extractionTest;
            final Store.Provider target = p;
            results.put(kind, new Result(tested, "Testing " + p.label() + " · " + modelId + "…", app.MUTED, true));
            ui().refresh();
            new Thread(() -> {
                DecisionsClient.Reply reply;
                String failure;
                String key = "";
                try {
                    String urlBase = base;
                    if (target.isOAuth()) {
                        if (app.sessions.auth == null) throw new AuthManager.AuthError(AuthManager.KIND_SIGN_IN, AuthManager.SIGN_IN_AGAIN);
                        key = app.sessions.auth.accessToken(target.id);
                        urlBase = target.decisionBaseFor(key);
                        if (urlBase == null || urlBase.isEmpty()) throw new IllegalArgumentException("That provider has no decision endpoint.");
                    } else {
                        key = target.key == null ? "" : target.key;
                    }
                    LinkedHashMap<String,Object> questions = new LinkedHashMap<>();
                    LinkedHashMap<String,Object> criteria = new LinkedHashMap<>();
                    criteria.put("yes", "Yes");
                    criteria.put("no", "No");
                    LinkedHashMap<String,Object> question = new LinkedHashMap<>();
                    question.put("type", "choice");
                    question.put("instructions", "Does this provider answer the decisions endpoint?");
                    question.put("criteria", criteria);
                    questions.put("ok", question);
                    reply = new DecisionsClient(urlBase, key).ask(modelId, "Provider test", questions);
                    failure = null;
                } catch (AuthManager.AuthError ex) {
                    reply = null;
                    failure = ex.getMessage();
                } catch (Exception ex) {
                    reply = null;
                    failure = ex.getMessage() == null ? "Could not test the provider." : ex.getMessage();
                    if (!key.isEmpty()) failure = McpServers.redact(failure, Collections.singletonList(key));
                }
                final DecisionsClient.Reply result = reply;
                final String thrown = failure;
                SessionManager.INSTANCE.main.post(() -> {
                    if (app.isDestroyed()) return;
                    if (request != (decision ? decisionTest : extractionTest)) return;
                    if (thrown != null) results.put(kind, new Result(tested, "Failed: " + thrown, app.RED, false));
                    else if (result.ok()) results.put(kind, new Result(tested, "Provider answered.", app.GREEN, false));
                    else results.put(kind, new Result(tested, "Failed: " + result.error, app.RED, false));
                    if (ui().at("category:routing")) ui().refresh();
                });
            }, "routing-test").start();
        });
        ui().add(form, test);
        form.addView(status);
    }

    private void pickProvider(String title, SettingsDraft.Part part, String field) {
        final List<Store.Provider> list = new ArrayList<>();
        for (Store.Provider p : app.store.providers) if (p.decisionAllowed()) list.add(p);
        if (list.isEmpty()) { app.toast("Add a provider allowed for decision models first"); return; }
        String[] labels = new String[list.size()];
        int selected = -1;
        for (int i = 0; i < list.size(); i++) {
            Store.Provider p = list.get(i);
            labels[i] = p.label() + (p.keyError ? " · Key unavailable" : (p.needsSignIn() ? " · Needs sign-in" : ""));
            if (p.id.equals(part.get(field))) selected = i;
        }
        ui().pick(title, labels, selected, which -> {
            part.set(field, list.get(which).id);
            ui().refresh();
        });
    }
}
