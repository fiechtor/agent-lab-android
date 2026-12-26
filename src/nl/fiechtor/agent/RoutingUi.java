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

        final String[] providerChoice = {savedProvider != null ? savedProvider.id
            : (app.store.providers.isEmpty() ? null : app.store.providers.get(0).id)};
        final TextView[] providerButton = new TextView[1];
        final Runnable updateProvider = () -> {
            Store.Provider p = providerChoice[0] == null ? null : app.store.findProvider(providerChoice[0]);
            providerButton[0].setText("Provider · " + (p == null ? "Choose" : p.preset));
        };
        providerButton[0] = app.button("", false, () -> pickProvider(title + " provider", providerChoice, updateProvider));
        updateProvider.run();
        card.addView(providerButton[0]);
        app.space(card, 8);
        EditText model = app.field(card, "Model ID", "Suggested: " + suggested, savedModel, false);
        app.space(card, 2);

        final TextView status = app.text("", 12, app.MUTED, false);
        status.setLineSpacing(app.dp(2), 1f);
        LinearLayout buttons = app.row();
        buttons.addView(app.button("Save", true, () -> {
            Store.Provider p = providerChoice[0] == null ? null : app.store.findProvider(providerChoice[0]);
            try {
                app.hideKeyboard(model);
                if (decision) app.store.setDecisionModel(p == null ? "" : p.id, model.getText().toString());
                else app.store.setExtractionModel(p == null ? "" : p.id, model.getText().toString());
                boolean cleared = decision ? app.store.decisionModel.isEmpty() : app.store.extractionModel.isEmpty();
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
            String modelId = model.getText().toString().trim();
            if (p == null) { status.setTextColor(app.RED); status.setText("Choose a provider."); return; }
            if (p.keyError) { status.setTextColor(app.RED); status.setText("Stored key unavailable. Update the provider first."); return; }
            if (modelId.isEmpty()) { status.setTextColor(app.RED); status.setText("Enter a model ID."); return; }
            final int request = decision ? ++decisionTest : ++extractionTest;
            final View screen = app.frame;
            final String base = p.base, key = p.key;
            app.hideKeyboard(model);
            status.setTextColor(app.MUTED);
            status.setText("Testing " + p.preset + " · " + modelId + "…");
            test.setEnabled(false);
            test.setAlpha(.6f);
            new Thread(() -> {
                DecisionsClient.Reply reply;
                String failure;
                try {
                    LinkedHashMap<String,Object> questions = new LinkedHashMap<>();
                    LinkedHashMap<String,Object> criteria = new LinkedHashMap<>();
                    criteria.put("yes", "Yes");
                    criteria.put("no", "No");
                    LinkedHashMap<String,Object> question = new LinkedHashMap<>();
                    question.put("type", "choice");
                    question.put("instructions", "Does this provider answer the decisions endpoint?");
                    question.put("criteria", criteria);
                    questions.put("ok", question);
                    reply = new DecisionsClient(base, key).ask(modelId, "Provider test", questions);
                    failure = null;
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
        if (app.store.providers.isEmpty()) { app.toast("Add a provider first"); return; }
        final List<Store.Provider> list = new ArrayList<>(app.store.providers);
        String[] labels = new String[list.size()];
        int selected = 0;
        for (int i = 0; i < list.size(); i++) {
            Store.Provider p = list.get(i);
            labels[i] = p.preset + " · " + p.base + (p.keyError ? " · Key unavailable" : "");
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
