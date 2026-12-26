package nl.fiechtor.agent;

import android.app.AlertDialog;
import android.view.View;
import android.widget.*;
import java.util.*;

// The Routing section in Settings: the app-wide decision and extraction models and a Test action.
// A test calls the provider off the UI thread and reports only its outcome.
final class RoutingUi {
    private final MainActivity app;
    private int decisionTest, extractionTest;

    RoutingUi(MainActivity app) { this.app = app; }

    void settingsSection(LinearLayout form) {
        form.addView(app.text("Routing", 19, app.WHITE, true));
        app.space(form, 4);
        form.addView(app.text("App-wide decision and extraction models on the provider's /decisions endpoint. Spoken commands use them when a profile turns routing on.",
            13, app.MUTED, false));
        app.space(form, 10);
        homeAssistantCard(form);
        app.space(form, 8);
        modelCard(form, true);
        app.space(form, 8);
        modelCard(form, false);
        app.space(form, 8);
        timedCard(form);
    }

    private void timedCard(LinearLayout form) {
        app.sessions.ensureTimed(app);
        List<TimedCommands.Entry> entries = app.sessions.timed == null
            ? new ArrayList<TimedCommands.Entry>() : app.sessions.timed.entries();
        entries.sort(Comparator.comparingLong(e -> e.dueAt));
        boolean exact = TimedAlarm.canScheduleExact(app);
        form.addView(app.text("Timed commands", 15, app.WHITE, true));
        app.space(form, 4);
        form.addView(app.text("One-off delays and clock times for routed spoken commands. Alarms & reminders access is needed to schedule them.", 12, app.MUTED, false));
        app.space(form, 8);
        LinearLayout access = app.card();
        access.setClickable(false);
        access.addView(app.text("Alarms & reminders", 15, app.WHITE, true));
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
            r.addView(app.text(said.isEmpty() ? action : said, 15, app.WHITE, true));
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
                    if (app.sessions.cancelTimed(id)) app.showSettings();
                    else app.toast("The command could not be cancelled");
                }));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = app.dp(8);
            form.addView(r, lp);
        }
    }


    private void homeAssistantCard(LinearLayout form) {
        LinearLayout card = app.card();
        card.setClickable(false);
        card.addView(app.text("Home Assistant", 15, app.WHITE, true));
        app.space(card, 4);
        card.addView(app.text("The app-wide MCP server that is Home Assistant. A profile must also pick it and grant each tool a routed command uses; reading device names uses no grant.",
            12, app.MUTED, false));
        app.space(card, 8);
        final McpServers.Server current = app.store.homeAssistantServer();
        TextView pick = app.button("Server · " + (current == null ? "None" : current.name), false, this::pickHomeAssistant);
        card.addView(pick);
        if (app.store.mcpServers.isEmpty()) {
            app.space(card, 4);
            card.addView(app.text("Add an MCP server first.", 12, app.MUTED, false));
        }
        form.addView(card);
    }

    private void pickHomeAssistant() {
        if (app.store.mcpServers.isEmpty()) { app.toast("Add an MCP server first"); return; }
        final List<McpServers.Server> list = new ArrayList<>(app.store.mcpServers);
        String[] labels = new String[list.size() + 1];
        labels[0] = "None";
        int selected = 0;
        for (int i = 0; i < list.size(); i++) {
            McpServers.Server s = list.get(i);
            labels[i + 1] = s.name + (s.id.equals(app.store.homeAssistantServerId) ? " · selected" : "");
            if (s.id.equals(app.store.homeAssistantServerId)) selected = i + 1;
        }
        new AlertDialog.Builder(app).setTitle("Home Assistant server")
            .setSingleChoiceItems(labels, selected, (d, which) -> {
                d.dismiss();
                try {
                    app.store.setHomeAssistantServer(which == 0 ? "" : list.get(which - 1).id);
                } catch (Exception ex) {
                    app.alert("Routing error", ex.getMessage());
                    return;
                }
                app.showSettings();
            })
            .setNegativeButton("Cancel", null).show();
    }

    private void modelCard(LinearLayout form, final boolean decision) {
        String title = decision ? "Decision model" : "Extraction model";
        String description = decision
            ? "Sorts a spoken command: act at once, read a value first, or hand it to the LLM."
            : "Reads the brightness, temperature, duration and clock time from a spoken command.";
        String suggested = decision ? Store.SUGGESTED_DECISION_MODEL : Store.SUGGESTED_EXTRACTION_MODEL;
        String savedModel = decision ? app.store.decisionModel : app.store.extractionModel;
        Store.Provider savedProvider = decision ? app.store.decisionProvider() : app.store.extractionProvider();

        LinearLayout card = app.card();
        card.setClickable(false);
        card.addView(app.text(title, 15, app.WHITE, true));
        app.space(card, 4);
        card.addView(app.text(description, 12, app.MUTED, false));
        app.space(card, 8);

        final String[] providerChoice = {savedProvider != null && savedProvider.decisionAllowed() ? savedProvider.id : null};
        final String[] modelChoice = {savedModel == null ? "" : savedModel};
        final TextView[] providerButton = new TextView[1];
        final TextView[] modelButton = new TextView[1];
        final Runnable updateProvider = () -> {
            Store.Provider p = providerChoice[0] == null ? null : app.store.findProvider(providerChoice[0]);
            providerButton[0].setText("Provider · " + (p == null ? "Choose" : p.label()));
        };
        final Runnable updateModel = () -> modelButton[0].setText("Model · " + (modelChoice[0].isEmpty() ? "Type an ID" : modelChoice[0]));
        providerButton[0] = app.button("", false, () -> pickProvider(title + " provider", providerChoice, updateProvider));
        updateProvider.run();
        card.addView(providerButton[0]);
        app.space(card, 8);
        modelButton[0] = app.button("", false, () -> {
            Store.Provider p = providerChoice[0] == null ? null : app.store.findProvider(providerChoice[0]);
            app.showModelSelector(title, p, modelChoice[0], true, (picked, levels) -> {
                modelChoice[0] = picked == null ? "" : picked;
                updateModel.run();
            });
        });
        updateModel.run();
        card.addView(modelButton[0]);
        app.space(card, 4);
        card.addView(app.text("The engine's provider list gives chat models only; type the model ID here. Suggested: " + suggested + ".", 12, app.MUTED, false));
        app.space(card, 2);

        final TextView status = app.text("", 12, app.MUTED, false);
        status.setLineSpacing(app.dp(2), 1f);
        LinearLayout buttons = app.row();
        buttons.addView(app.button("Save", true, () -> {
            Store.Provider p = providerChoice[0] == null ? null : app.store.findProvider(providerChoice[0]);
            try {
                if (decision) app.store.setDecisionModel(p == null ? "" : p.id, modelChoice[0]);
                else app.store.setExtractionModel(p == null ? "" : p.id, modelChoice[0]);
                boolean cleared = decision ? app.store.decisionModel.isEmpty() : app.store.extractionModel.isEmpty();
                if (cleared) { modelChoice[0] = ""; updateModel.run(); }
                status.setTextColor(app.GREEN);
                status.setText(cleared ? "Cleared." : "Saved.");
            } catch (Exception ex) {
                status.setTextColor(app.RED);
                status.setText(ex.getMessage() == null ? "Could not save." : ex.getMessage());
            }
        }));
        TextView test = app.button("Test", false, () -> {});
        app.marginLeft(buttons, test, 6);
        test.setOnClickListener(v -> {
            Store.Provider p = providerChoice[0] == null ? null : app.store.findProvider(providerChoice[0]);
            String modelId = modelChoice[0] == null ? "" : modelChoice[0].trim();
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
            final View screen = app.frame;
            final Store.Provider target = p;
            status.setTextColor(app.MUTED);
            status.setText("Testing " + p.label() + " · " + modelId + "…");
            test.setEnabled(false);
            test.setAlpha(.6f);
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
                    if (app.isDestroyed() || app.frame != screen) return;
                    if (request != (decision ? decisionTest : extractionTest)) return;
                    test.setEnabled(true);
                    test.setAlpha(1f);
                    if (thrown != null) {
                        status.setTextColor(app.RED);
                        status.setText("Failed: " + thrown);
                    } else if (result.ok()) {
                        status.setTextColor(app.GREEN);
                        status.setText("Provider answered.");
                    } else {
                        status.setTextColor(app.RED);
                        status.setText("Failed: " + result.error);
                    }
                });
            }, "routing-test").start();
        });
        card.addView(buttons);
        app.space(card, 6);
        card.addView(status);
        form.addView(card);
    }

    private void pickProvider(String title, final String[] choice, final Runnable changed) {
        final List<Store.Provider> list = new ArrayList<>();
        for (Store.Provider p : app.store.providers) if (p.decisionAllowed()) list.add(p);
        if (list.isEmpty()) { app.toast("Add a provider allowed for decision models first"); return; }
        String[] labels = new String[list.size()];
        int selected = -1;
        for (int i = 0; i < list.size(); i++) {
            Store.Provider p = list.get(i);
            labels[i] = p.label() + (p.keyError ? " · Key unavailable" : (p.needsSignIn() ? " · Needs sign-in" : ""));
            if (p.id.equals(choice[0])) selected = i;
        }
        new AlertDialog.Builder(app).setTitle(title)
            .setSingleChoiceItems(labels, selected, (d, which) -> {
                choice[0] = list.get(which).id;
                if (changed != null) changed.run();
                d.dismiss();
            })
            .setNegativeButton("Cancel", null).show();
    }
}
