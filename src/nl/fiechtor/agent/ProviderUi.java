package nl.fiechtor.agent;

import android.view.View;
import android.widget.*;
import java.util.*;
import org.json.JSONObject;

// The Providers category: the list, adding a provider and the provider form with sign-in and
// the authentication test. The form's values are a draft until the shell's save.
final class ProviderUi {
    private final MainActivity app;
    private final HashMap<String,String> testModels = new HashMap<>();
    private String search = "";

    ProviderUi(MainActivity app) { this.app = app; }

    private SettingsUi ui() { return app.settingsUi; }

    // ---- list ----

    void list(LinearLayout form) {
        ui().note(form, "Model providers that profiles choose from.",
            "Built-in providers from the bundled engine, or a Custom HTTPS endpoint. Keys stay in the Android Keystore; profiles choose a provider and model.");
        if (app.store.providers.isEmpty()) ui().warn(form, "No providers yet.", app.MUTED);
        SettingsDraft draft = ui().draft(SettingsSearch.PROVIDERS);
        for (Store.Provider p : app.store.providers) {
            SettingsDraft.Part part = draft.find("provider", p.id);
            String status = SettingsSearch.providerStatus(p) + (part != null && part.changes() > 0 ? " · unsaved changes" : "");
            ui().link(form, p.label(), status, p.keyError || p.needsSignIn() ? app.RED : app.MUTED, () -> ui().open("provider:" + p.id));
        }
        for (SettingsDraft.Part part : draft.parts("provider"))
            if (part.id.startsWith("new:") && part.changes() > 0)
                ui().link(form, title("provider:" + part.id), "Not saved yet", app.AMBER, () -> ui().open("provider:" + part.id));
        ui().button(form, "Add provider", () -> ui().open("providers:add"));
    }

    String title(String key) {
        String id = key.substring("provider:".length());
        if (!id.startsWith("new:")) {
            Store.Provider p = app.store.findProvider(id);
            return p == null ? "Provider" : p.label();
        }
        ModelCatalog.Provider info = app.engineProviderInfo(id.substring(4));
        return info == null ? "Custom provider" : info.name;
    }

    // ---- adding ----

    void add(LinearLayout form) {
        ui().note(form, "Pick a built-in provider, or Custom for your own endpoint.", "Custom is any HTTPS OpenAI-compatible endpoint.");
        EditText box = new EditText(app);
        box.setSingleLine(true);
        box.setTextSize(15);
        box.setTextColor(app.WHITE);
        box.setHintTextColor(app.MUTED);
        box.setHint("Search providers");
        box.setText(search);
        box.setBackground(app.shape(app.PANEL, app.LINE, 10));
        app.pad(box, 13, 12);
        ui().add(form, box);
        final TextView status = app.text("", 13, app.MUTED, false);
        form.addView(status);
        app.space(form, 8);
        final LinearLayout list = app.column();
        form.addView(list);
        final View screen = app.frame;
        final Runnable render = () -> {
            list.removeAllViews();
            List<ModelCatalog.Provider> engine = app.engineProviders();
            String q = search.trim();
            int count = 0;
            if (ModelCatalog.matches("Custom", q)) {
                count++;
                ui().link(list, "Custom", "HTTPS OpenAI-compatible endpoint", () -> ui().open("provider:new:custom"));
            }
            if (engine != null) for (ModelCatalog.Provider info : engine) {
                if (app.store.findProvider(info.id) != null || !ModelCatalog.matches(info.name + " " + info.id, q)) continue;
                count++;
                String methods = (info.hasApiKey ? "API key" : "") + (info.hasApiKey && info.hasOAuth ? " · " : "")
                    + (info.hasOAuth ? "sign in (untested)" : "");
                ui().link(list, info.name, info.id + (methods.isEmpty() ? "" : " · " + methods),
                    () -> ui().open("provider:new:" + info.id));
            }
            status.setTextColor(app.MUTED);
            status.setText(engine == null ? "Loading providers…" : count == 0 ? "No matching providers." : "");
        };
        box.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(android.text.Editable s) { search = s.toString(); render.run(); }
        });
        render.run();
        if (app.engineProviders() == null) app.loadEngineProviders(() -> {
            if (app.isDestroyed() || !ui().showing(screen)) return;
            render.run();
            if (app.providerLoadError() != null) { status.setTextColor(app.RED); status.setText(app.providerLoadError()); }
        });
    }

    // ---- the form ----

    // One draft of the form's values, with what is needed to check and save them.
    private final class Form extends SettingsDraft.Saver {
        final SettingsDraft.Part part;
        final boolean custom;
        final String engineId;
        final ModelCatalog.Provider info;

        Form(SettingsDraft.Part part, boolean custom, String engineId, ModelCatalog.Provider info) {
            this.part = part; this.custom = custom; this.engineId = engineId; this.info = info;
        }
        Store.Provider existing() { return part.id.startsWith("new:") ? null : app.store.findProvider(part.id); }
        private Map<String,String> extras() {
            Map<String,String> input = new LinkedHashMap<>();
            for (ModelCatalog.Field extra : ModelCatalog.fieldsFor(engineId)) input.put(extra.key, part.get("extra." + extra.key));
            return input;
        }
        Map<String,String> extraFields() {
            return custom ? Collections.<String,String>emptyMap() : ModelCatalog.normalizeFields(engineId, extras());
        }
        String base() { return custom ? Store.normalizeBase(part.get("base")) : ""; }
        String key(Map<String,String> fields, String base) {
            return Store.keyForEdit(existing(), custom, part.get("key"), base, fields, part.on("removeKey"));
        }

        @Override String screen(SettingsDraft.Part p) { return "provider:" + p.id; }
        @Override SettingsDraft.Problem check(SettingsDraft.Part p) {
            String at = "base";
            try {
                if (!p.id.startsWith("new:") && existing() == null) throw new IllegalArgumentException("Provider not found.");
                String base = base();
                at = "name";
                if (custom) Store.checkCustomName(p.get("name"));
                at = "extra";
                Map<String,String> fields = extraFields();
                at = "key";
                String k = key(fields, base);
                if (p.id.startsWith("new:") && !custom && k.trim().isEmpty())
                    throw new IllegalArgumentException("Enter an API key.");
                return null;
            } catch (Exception ex) {
                if (ex instanceof ModelCatalog.FieldException) at = "extra." + ((ModelCatalog.FieldException)ex).key;
                return new SettingsDraft.Problem(at, ex.getMessage());
            }
        }
        @Override boolean gone(SettingsDraft.Part p) { return !p.id.startsWith("new:") && existing() == null; }
        @Override String question(SettingsDraft.Part p) {
            try {
                Map<String,String> fields = extraFields();
                String base = base();
                if (!Store.dropsSavedKey(existing(), custom, base, fields, key(fields, base), p.on("removeKey"))) return null;
                return custom && !p.on("removeKey")
                    ? "Saving the changed URL with no key removes the old key from the Android Keystore."
                    : "Removing the saved key makes this a keyless Custom endpoint.";
            } catch (Exception ex) { return null; }
        }
        @Override SettingsDraft.Step save(SettingsDraft.Part p) throws Exception {
            Store.Provider existing = existing();
            Map<String,String> fields = extraFields();
            String base = base(), k = key(fields, base), id;
            if (custom) {
                if (existing == null) id = app.store.addCustomProvider(p.get("name"), base, k).id;
                else {
                    app.store.updateProvider(existing.id, p.get("name"), base, k, Collections.<String,String>emptyMap());
                    id = existing.id;
                }
            } else {
                if (existing == null) id = app.store.addBuiltInProvider(engineId, info == null ? engineId : info.name, k, fields).id;
                else {
                    app.store.updateProvider(existing.id, existing.name, existing.base, k, fields);
                    id = existing.id;
                }
            }
            if (existing == null) {
                String old = p.id;
                p.id = id;
                ui().renamed("provider:" + old, "provider:" + id);
                ui().drop("providers:add");
            }
            app.modelCache.remove(id);
            return done -> app.applyProviderChange(id, done);
        }
    }

    void form(LinearLayout form, String key) {
        String id = key.substring("provider:".length());
        SettingsDraft draft = ui().draft(SettingsSearch.PROVIDERS);
        // A sign-in saves a new built-in provider by itself.
        if (id.startsWith("new:") && !id.equals("new:custom") && app.store.findProvider(id.substring(4)) != null) {
            draft.remove("provider", id);
            ui().renamed(key, "provider:" + id.substring(4));
            ui().drop("providers:add");
            id = id.substring(4);
        }
        final Store.Provider existing = id.startsWith("new:") ? null : app.store.findProvider(id);
        if (!id.startsWith("new:") && existing == null) { ui().warn(form, "That provider no longer exists.", app.MUTED); return; }
        final ModelCatalog.Provider info = existing == null && !id.equals("new:custom")
            ? app.engineProviderInfo(id.substring(4)) : null;
        final boolean custom = existing != null ? existing.custom() : id.equals("new:custom");
        final String engineId = existing != null ? existing.engineId() : custom ? "" : id.substring(4);
        final String storedName = existing != null ? existing.name : info != null ? info.name : engineId;
        final String displayName = existing != null ? existing.label() : info != null ? info.name : "Custom";
        final View screen = app.frame;

        final SettingsDraft.Part part = draft.part("provider", id);
        if (custom) {
            part.sync("name", existing != null && existing.named() ? existing.name : "");
            part.sync("base", existing == null ? "" : existing.base);
        }
        part.sync("key", "");
        part.sync("removeKey", "");
        for (ModelCatalog.Field extra : ModelCatalog.fieldsFor(engineId))
            part.sync("extra." + extra.key, existing == null ? "" : existing.fields.get(extra.key));
        final Form saver = new Form(part, custom, engineId, info);
        part.saver = saver;

        ui().note(form, "Keys stay in the Android Keystore.",
            "Keys and sign-ins stay in the Android Keystore. They are never written to a project file or shown again after saving.");
        final LinearLayout signInBox = app.column();
        form.addView(signInBox);
        final LinearLayout keyBox = app.column();
        form.addView(keyBox);
        boolean showKey = custom || (info != null ? info.hasApiKey : existing != null && !existing.isOAuth());
        keyBox.setVisibility(showKey ? View.VISIBLE : View.GONE);
        if (existing != null && existing.hasLogin()) ui().warn(keyBox, Store.keyReplacesLoginNote(), app.MUTED);
        if (custom) {
            ui().field(keyBox, "Name (optional)", "Shown instead of the host", part, "name", false);
            ui().field(keyBox, "Base URL", "https://api.example.com/v1", part, "base", false);
        }
        String keyHint, keyHelp = "";
        if (existing == null) {
            if (custom) { keyHint = "Optional"; keyHelp = "Leave blank for a keyless endpoint."; }
            else keyHint = info != null ? info.apiKeyLabel : "Paste your provider key";
        } else if (existing.keyError) keyHint = "Enter the key again";
        else if (existing.hasLogin()) { keyHint = "Optional"; keyHelp = "Enter a new API key to replace the saved sign-in."; }
        else if (existing.key != null && !existing.key.isEmpty()) {
            keyHint = "Leave blank to keep";
            if (custom) keyHelp = "A changed base URL needs the key entered again.";
        } else {
            keyHint = existing.isOAuth() ? "Enter an API key" : "Optional";
            if (custom) keyHelp = "Leave blank for a keyless endpoint.";
        }
        final EditText keyInput = ui().field(keyBox, "API key", keyHint, part, "key", true);
        if (!keyHelp.isEmpty()) ui().warn(keyBox, keyHelp, app.MUTED);
        if (existing != null && existing.keyError)
            ui().warn(keyBox, "Stored key is unavailable. Enter it again to repair the provider.", app.RED);
        if (existing != null && custom) {
            CheckBox remove = new CheckBox(app);
            remove.setText("Remove saved key (keyless endpoint)");
            remove.setTextColor(app.MUTED);
            remove.setTextSize(13);
            remove.setChecked(part.on("removeKey"));
            keyInput.setEnabled(!part.on("removeKey"));
            remove.setOnCheckedChangeListener((v, on) -> {
                if (on) keyInput.setText("");
                keyInput.setEnabled(!on);
                keyInput.setAlpha(on ? .5f : 1f);
                part.set("removeKey", on ? "1" : "");
                ui().changed();
            });
            keyBox.addView(remove);
        }
        for (ModelCatalog.Field extra : ModelCatalog.fieldsFor(engineId))
            ui().field(keyBox, extra.label, extra.hint, part, "extra." + extra.key, false);

        ui().section(keyBox, "Test");
        final String testKey = part.id;
        String chosen = testModels.get(testKey);
        ui().link(keyBox, "Test model", chosen == null ? "Auto (tap to choose)" : chosen, () -> {
            Store.Provider p = existing;
            if (p == null) {
                String draftBase = "";
                try { draftBase = saver.base(); } catch (Exception ignored) {}
                p = new Store.Provider(custom ? "_custom_test" : engineId, custom ? "Custom" : engineId, draftBase, part.get("key").trim());
                if (!custom) try { p.fields.putAll(saver.extraFields()); } catch (Exception ignored) {}
            }
            app.showModelSelector("Test model", p, testModels.containsKey(testKey) ? testModels.get(testKey) : "", custom, (picked, levels) -> {
                if (picked == null || picked.isEmpty()) return;
                testModels.put(testKey, picked);
                ui().refresh();
            });
        });
        TextView authStatus = app.text(existing != null && existing.isOAuth()
            ? "Tests the saved sign-in when the key field is blank, or the typed API key, without saving. Makes one small inference request."
            : "Tests the current fields without saving them. Makes one small inference request.", 13, app.MUTED, false);
        TextView[] testButton = new TextView[1];
        testButton[0] = app.button("Test authentication", false, () -> {
            if (running != null) { app.toast("Authentication test already running"); return; }
            running = testKey;
            markRunning();
            report(testKey, "Checking…", app.MUTED);
            test(saver, testKey, displayName);
        });
        ui().add(keyBox, testButton[0]);
        keyBox.addView(authStatus);
        // A test outlives a redraw of the form: show where it stands.
        shownKey = testKey;
        shownStatus = authStatus;
        shownButton = testButton[0];
        TestState state = states.get(testKey);
        if (state != null) { authStatus.setText(state.text); authStatus.setTextColor(state.color); }
        if (testKey.equals(running)) markRunning();
        if (existing == null) ui().danger(form, "Discard", () -> {
            draft.remove("provider", part.id);
            ui().close("provider:" + part.id);
        });
        app.authUi.renderProviderSignIn(signInBox, existing, engineId, storedName, displayName, custom, info, screen);
        if (!custom && info == null) app.loadEngineProviders(() -> {
            if (app.isDestroyed() || !ui().showing(screen)) return;
            ModelCatalog.Provider loaded = app.engineProviderInfo(engineId);
            if (loaded == null) return;
            if (existing == null) ui().refresh();
            else keyBox.setVisibility(loaded.hasApiKey ? View.VISIBLE : View.GONE);
        });
    }

    private static final class TestState {
        final String text;
        final int color;
        TestState(String text, int color) { this.text = text; this.color = color; }
    }
    private final HashMap<String,TestState> states = new HashMap<>();
    private String running, shownKey;
    private TextView shownStatus, shownButton;

    private void markRunning() {
        shownButton.setEnabled(false);
        shownButton.setText("Testing…");
        shownButton.setAlpha(.6f);
    }
    private void report(String testKey, String text, int color) {
        states.put(testKey, new TestState(text, color));
        if (testKey.equals(shownKey)) { shownStatus.setText(text); shownStatus.setTextColor(color); }
    }
    private void resetTest() {
        running = null;
        if (shownButton == null) return;
        shownButton.setEnabled(true);
        shownButton.setText("Test authentication");
        shownButton.setAlpha(1f);
    }

    private void test(Form form, String testKey, String displayName) {
        try {
            Store.Provider existing = form.existing();
            boolean custom = form.custom;
            Map<String,String> fields = form.extraFields();
            String base = form.base();
            boolean removeKey = form.part.on("removeKey");
            String typedKey = form.part.get("key").trim();
            String k = form.key(fields, base);
            String model = testModels.get(testKey);
            if (model == null || model.isEmpty()) {
                model = app.testModelForProvider(existing == null ? null : existing.id, custom ? null : form.engineId, custom);
                if (model == null && !custom && app.engineProviders() == null) {
                    report(testKey, "Loading models…", app.MUTED);
                    app.loadEngineProviders(() -> {
                        if (app.isDestroyed()) return;
                        if (app.engineProviderInfo(form.engineId) == null) {
                            resetTest();
                            report(testKey, app.providerLoadError() == null ? "Could not load providers." : app.providerLoadError(), app.RED);
                            return;
                        }
                        test(form, testKey, displayName);
                    });
                    return;
                }
                if (model == null) throw new IllegalArgumentException("No chat models are listed for this provider.");
                testModels.put(testKey, model);
            }
            String given = custom ? form.part.get("name").trim() : "";
            if (custom && given.isEmpty()) given = new Store.Provider("_custom_test", "Custom", base, "").host();
            final String testedName = custom ? given + " · " + base
                : "azure".equals(form.engineId) && fields.containsKey("endpoint") ? displayName + " · " + fields.get("endpoint") : displayName;
            final String testModel = model;
            final Engine.Config draft = new Engine.Config("", "", custom ? "Custom" : form.engineId, base, testModel, k, "", Store.DEFAULT_THINKING);
            if (!custom) draft.providerFields.putAll(fields);
            final Runnable run = () -> {
                report(testKey, "Checking " + testedName + " · " + testModel + (draft.oauth ? " with the saved sign-in" : "") + "…", app.MUTED);
                Engine engine = new Engine(app, new Engine.Listener() {
                    public void event(JSONObject e) {}
                    public void status(String msg) {}
                    public void failure(String msg) {}
                    public void skills(SkillCopies copies) {}
                    public void extensions(ExtensionCopies copies) {}
                });
                engine.testAuth(draft, (message, finished, passed) -> app.runOnUiThread(() -> {
                    if (finished) resetTest();
                    if (app.isDestroyed()) return;
                    report(testKey, testedName + " · " + testModel + "\n" + message, finished ? (passed ? app.GREEN : app.RED) : app.MUTED);
                }));
            };
            if (existing != null && existing.isOAuth() && !removeKey && typedKey.isEmpty()) {
                if (!existing.hasLogin()) {
                    resetTest();
                    report(testKey, "Sign in first, then test the saved sign-in.", app.RED);
                    return;
                }
                report(testKey, "Checking the saved sign-in…", app.MUTED);
                new Thread(() -> {
                    String token = null, failure = null;
                    try {
                        AuthManager auth = SessionManager.INSTANCE.auth;
                        token = auth == null ? null : auth.accessToken(existing.id);
                        if (token == null || token.isEmpty())
                            throw new AuthManager.AuthError(AuthManager.KIND_SIGN_IN, AuthManager.SIGN_IN_AGAIN);
                    } catch (AuthManager.AuthError ex) { failure = ex.getMessage(); }
                    catch (Exception ex) { failure = "Could not use the saved sign-in. Try again."; }
                    final String got = token, problem = failure;
                    app.runOnUiThread(() -> {
                        if (app.isDestroyed()) { resetTest(); return; }
                        if (problem != null) {
                            resetTest();
                            report(testKey, problem, app.RED);
                            return;
                        }
                        draft.oauth = true;
                        draft.oauthTestToken = got;
                        run.run();
                    });
                }, "pi-auth-token").start();
                return;
            }
            run.run();
        } catch (Exception e) {
            resetTest();
            report(testKey, e.getMessage(), app.RED);
        }
    }
}
