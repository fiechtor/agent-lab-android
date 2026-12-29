package nl.fiechtor.agent;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import java.util.*;

// Provider sign-in UI and the process-wide LoginFlow observer. The dialog can be rebuilt
// from LoginFlow's state after the Activity is recreated; the login process is not tied to
// this Activity. Manual-code prompts live inside the sheet so the browser button and a
// pasted code/redirect URL work together, and a loopback callback closes the sheet itself.
final class AuthUi {
    private final MainActivity app;
    private final LoginFlow.Observer observer = new LoginFlow.Observer() {
        public void changed() { render(); }
        public void finished(String providerId, String displayName, boolean signedIn, boolean credentialChanged, String message) {
            render();
            boolean failure = !signedIn && !credentialChanged && message != null && !message.isEmpty()
                && !AuthProtocol.isCancellation(message) && !"Sign-in cancelled.".equals(message);
            if (failure) showFailure(providerId, displayName, message);
            app.onAuthFinished(providerId, signedIn, credentialChanged, failure ? "" : message);
        }
    };
    private AlertDialog sheet, promptDialog, failureDialog;
    private String sheetProvider, promptRequestId, manualRequestId;
    private TextView sheetTitle, sheetStatus, sheetInfo, sheetCode, sheetUri;
    private TextView sheetAuthButton, sheetAuthCopy, sheetInfoLink, sheetAuthLink;
    private TextView sheetManualMessage, sheetManualContinue;
    private EditText sheetManualInput;
    private LinearLayout sheetDevice, sheetAuthRow, sheetManual;
    private boolean attaching;

    AuthUi(MainActivity app) { this.app = app; }

    void attach() {
        LoginFlow flow = SessionManager.INSTANCE.loginFlow;
        if (flow != null) flow.setObserver(observer);
        render();
    }

    void detach() {
        LoginFlow flow = SessionManager.INSTANCE.loginFlow;
        if (flow != null) flow.clearObserver(observer);
        dismissPrompt();
        dismissSheet();
        dismissFailure();
    }

    private void dismissSheet() {
        if (sheet != null) { try { sheet.dismiss(); } catch (Exception ignored) {} sheet = null; }
        sheetProvider = null; sheetTitle = null; sheetStatus = null; sheetInfo = null;
        sheetCode = null; sheetUri = null; sheetDevice = null; sheetAuthRow = null;
        sheetAuthButton = null; sheetAuthCopy = null; sheetInfoLink = null; sheetAuthLink = null;
        sheetManual = null; sheetManualMessage = null; sheetManualContinue = null; sheetManualInput = null;
        manualRequestId = null;
    }

    private void dismissPrompt() {
        if (promptDialog != null) { try { promptDialog.dismiss(); } catch (Exception ignored) {} promptDialog = null; }
        promptRequestId = null;
    }

    private void dismissFailure() {
        if (failureDialog != null) { try { failureDialog.dismiss(); } catch (Exception ignored) {} failureDialog = null; }
    }

    private String signInLabel(ModelCatalog.Provider info, String fallbackName) {
        String label = "";
        if (info != null) {
            if (info.oauthLoginLabel != null && !info.oauthLoginLabel.isEmpty()) label = info.oauthLoginLabel;
            else if (info.oauthName != null && !info.oauthName.isEmpty()) label = info.oauthName;
            else label = info.name;
        }
        if (label == null || label.isEmpty()) label = fallbackName == null ? "account" : fallbackName;
        if (!label.startsWith("Sign in")) label = "Sign in with " + label;
        return label + " (untested)";
    }

    private void copyText(String label, String value, String doneMessage) {
        if (value == null || value.isEmpty()) return;
        ClipboardManager clip = (ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clip != null) clip.setPrimaryClip(ClipData.newPlainText(label, value));
        app.toast(doneMessage);
    }

    // The sign-in block in the provider form. Loads the engine metadata asynchronously when
    // editing a provider without opening Add provider first.
    void renderProviderSignIn(final LinearLayout box, final Store.Provider existing, final String engineId,
            final String providerName, final String displayName, final boolean custom,
            final ModelCatalog.Provider info, final View screen) {
        if (box == null) return;
        box.removeAllViews();
        if (custom || engineId == null || engineId.isEmpty()) { box.setVisibility(View.GONE); return; }
        final LoginFlow flow = SessionManager.INSTANCE.loginFlow;
        if (existing != null && existing.hasLogin()) {
            box.setVisibility(View.VISIBLE);
            box.addView(app.text("Signed in.", 14, app.GREEN, true));
            app.space(box, 4);
            box.addView(app.text("The sign-in is stored encrypted with the Android Keystore. Signing in again replaces it only after sign-in succeeds.", 12, app.MUTED, false));
            app.space(box, 8);
            box.addView(app.button(signInLabel(info, displayName), true,
                () -> flow.startLogin(existing.id, engineId, existing.name, displayName)));
            app.space(box, 8);
            box.addView(app.button("Sign out", false, () -> {
                app.sheet(new AlertDialog.Builder(app).setTitle("Sign out?")
                    .setMessage("This removes the stored sign-in for " + displayName + ". The provider stays and its profiles will show needs sign-in.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Sign out", (d, w) -> {
                        try {
                            SessionManager.INSTANCE.auth.signOut(existing.id);
                            app.modelCache.remove(existing.id);
                            app.onAuthFinished(existing.id, false, true, "Signed out.");
                        } catch (Exception ex) { app.alert("Sign out error", ex.getMessage()); }
                    }));
            }));
            app.space(box, 13);
            return;
        }
        ModelCatalog.Provider effective = info;
        if (effective == null && existing != null && existing.isOAuth()) effective = app.engineProviderInfo(engineId);
        if (effective == null) {
            box.setVisibility(View.VISIBLE);
            box.addView(app.text("Loading sign-in options…", 13, app.MUTED, false));
            final Store.Provider current = existing;
            app.loadEngineProviders(() -> {
                if (app.isDestroyed() || app.frame != screen) return;
                Store.Provider now = current == null ? null : app.store.findProvider(current.id);
                ModelCatalog.Provider loaded = app.engineProviderInfo(engineId);
                if (loaded == null && app.providerLoadError() != null) {
                    box.removeAllViews();
                    box.addView(app.text("Could not load sign-in options: " + app.providerLoadError(), 12, app.RED, false));
                    return;
                }
                renderProviderSignIn(box, now, engineId, providerName, displayName, custom, loaded, screen);
            });
            return;
        }
        if (!effective.hasOAuth) { box.setVisibility(View.GONE); return; }
        box.setVisibility(View.VISIBLE);
        if (existing != null && existing.needsSignIn()) {
            box.addView(app.text("Needs sign-in.", 14, app.AMBER, true));
            app.space(box, 8);
        }
        if (flow != null && flow.active && engineId.equals(flow.providerId)) {
            box.addView(app.text("Signing in…", 13, app.MUTED, false));
            app.space(box, 8);
            box.addView(app.button("Show sign-in", false, this::render));
            app.space(box, 13);
            return;
        }
        final String providerId = existing != null ? existing.id : engineId;
        final String storedName = existing != null ? existing.name : (effective.name == null ? engineId : effective.name);
        box.addView(app.button(signInLabel(effective, displayName), true,
            () -> flow.startLogin(providerId, engineId, storedName, displayName)));
        if (existing != null && existing.key != null && !existing.key.isEmpty()) {
            app.space(box, 6);
            box.addView(app.text(Store.loginReplacesKeyNote(), 12, app.MUTED, false));
        }
        app.space(box, 13);
    }

    // Builds/updates the active sign-in sheet and prompt from LoginFlow's current state.
    void render() {
        if (attaching) return;
        LoginFlow flow = SessionManager.INSTANCE.loginFlow;
        if (flow == null || app.isDestroyed()) { dismissPrompt(); dismissSheet(); return; }
        if (!flow.active) { dismissPrompt(); dismissSheet(); return; }
        attaching = true;
        try {
            if (sheet == null || !Objects.equals(sheetProvider, flow.providerId)) {
                dismissSheet();
                buildSheet(flow);
            }
            if (sheet != null) {
                sheetTitle.setText("Sign in to " + flow.displayName + " (untested)");
                sheetStatus.setText(flow.status == null ? "" : flow.status);
                sheetInfo.setVisibility(flow.infoMessage.isEmpty() ? View.GONE : View.VISIBLE);
                sheetInfo.setText(flow.infoMessage);
                boolean hasLink = !flow.infoLinkUrl.isEmpty();
                sheetInfoLink.setVisibility(hasLink ? View.VISIBLE : View.GONE);
                if (hasLink) {
                    sheetInfoLink.setText(flow.infoLinkLabel.isEmpty() ? "More information" : flow.infoLinkLabel);
                    sheetInfoLink.setOnClickListener(v -> openUrl(flow.infoLinkUrl));
                }
                boolean hasAuth = !flow.authUrl.isEmpty();
                sheetAuthRow.setVisibility(hasAuth ? View.VISIBLE : View.GONE);
                sheetAuthLink.setVisibility(hasAuth ? View.VISIBLE : View.GONE);
                if (hasAuth) {
                    sheetAuthButton.setOnClickListener(v -> openUrl(flow.authUrl));
                    sheetAuthLink.setText(flow.authUrl);
                    sheetAuthCopy.setOnClickListener(v -> copyText("sign-in link", flow.authUrl, "Link copied"));
                }
                boolean device = !flow.userCode.isEmpty();
                sheetDevice.setVisibility(device ? View.VISIBLE : View.GONE);
                if (device) {
                    sheetCode.setText(flow.userCode);
                    sheetUri.setText(flow.verificationUri.isEmpty() ? "" : "Open " + flow.verificationUri + " and enter the code.");
                }
            }
            LoginFlow.Prompt p = flow.prompt;
            boolean manual = p != null && "manual_code".equals(p.type);
            if (manual) {
                dismissPrompt();
                showManualCode(flow, p);
            } else {
                hideManualCode();
                if (p == null) {
                    dismissPrompt();
                } else if (!Objects.equals(promptRequestId, p.requestId)) {
                    dismissPrompt();
                    showPrompt(flow, p);
                }
            }
        } finally { attaching = false; }
    }

    private void showManualCode(final LoginFlow flow, final LoginFlow.Prompt p) {
        if (sheetManual == null || sheetManualInput == null) return;
        sheetManual.setVisibility(View.VISIBLE);
        if (!Objects.equals(manualRequestId, p.requestId)) {
            manualRequestId = p.requestId;
            sheetManualInput.setText("");
            sheetManualInput.setHint(p.placeholder.isEmpty() ? "Paste the code or redirect URL" : p.placeholder);
        }
        sheetManualMessage.setText(p.message.isEmpty() ? "Paste the code or redirect URL here:" : p.message);
        sheetManualContinue.setOnClickListener(v -> {
            String value = sheetManualInput.getText().toString().trim();
            if (value.isEmpty()) { app.toast("Paste the code or redirect URL first"); return; }
            flow.respondPrompt(p.requestId, value, false);
        });
    }

    private void hideManualCode() {
        if (sheetManual != null) sheetManual.setVisibility(View.GONE);
        if (manualRequestId != null) {
            manualRequestId = null;
            if (sheetManualInput != null) sheetManualInput.setText("");
        }
    }

    private void buildSheet(final LoginFlow flow) {
        ScrollView scroll = new ScrollView(app);
        LinearLayout box = app.column();
        app.pad(box, 22, 12);
        scroll.addView(box);
        sheetTitle = app.text("Sign in", 19, app.FG, true);
        box.addView(sheetTitle);
        app.space(box, 4);
        box.addView(app.text("This sign-in flow has not been tried with a real account yet. The credential is stored encrypted with the Android Keystore and is never shown.", 12, app.AMBER, false));
        app.space(box, 10);
        sheetStatus = app.text("", 14, app.FG, false);
        sheetStatus.setLineSpacing(app.dp(2), 1f);
        box.addView(sheetStatus);
        app.space(box, 8);
        sheetInfo = app.text("", 12, app.MUTED, false);
        sheetInfo.setLineSpacing(app.dp(2), 1f);
        box.addView(sheetInfo);
        sheetInfoLink = app.button("More information", false, () -> {});
        sheetInfoLink.setTextSize(13);
        box.addView(sheetInfoLink);
        app.space(box, 8);
        sheetAuthRow = app.row();
        sheetAuthButton = app.button("Open browser", true, () -> {});
        sheetAuthRow.addView(sheetAuthButton, new LinearLayout.LayoutParams(0, -2, 1));
        sheetAuthCopy = app.button("Copy link", false, () -> {});
        app.marginLeft(sheetAuthRow, sheetAuthCopy, 6);
        box.addView(sheetAuthRow);
        sheetAuthLink = app.text("", 11, app.MUTED, false);
        sheetAuthLink.setLineSpacing(app.dp(1), 1f);
        sheetAuthLink.setTextIsSelectable(true);
        sheetAuthLink.setMaxLines(4);
        sheetAuthLink.setEllipsize(android.text.TextUtils.TruncateAt.END);
        box.addView(sheetAuthLink);
        app.space(box, 8);

        // Manual-code paste lives in this sheet, never in a modal on top of Open browser.
        sheetManual = app.column();
        sheetManual.setVisibility(View.GONE);
        sheetManualMessage = app.text("", 13, app.FG, false);
        sheetManualMessage.setLineSpacing(app.dp(2), 1f);
        sheetManual.addView(sheetManualMessage);
        app.space(sheetManual, 6);
        sheetManualInput = new EditText(app);
        sheetManualInput.setTextSize(14);
        sheetManualInput.setTextColor(app.FG);
        sheetManualInput.setHintTextColor(app.MUTED);
        sheetManualInput.setMinLines(2);
        sheetManualInput.setMaxLines(4);
        sheetManualInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        sheetManualInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        sheetManualInput.setSaveEnabled(false);
        sheetManualInput.setBackground(app.shape(app.PANEL, app.LINE, 10));
        app.pad(sheetManualInput, 12, 10);
        sheetManual.addView(sheetManualInput);
        app.space(sheetManual, 6);
        sheetManualContinue = app.button("Continue", true, () -> {});
        sheetManual.addView(sheetManualContinue);
        box.addView(sheetManual);
        app.space(box, 8);

        sheetDevice = app.column();
        sheetCode = app.text("", 28, app.GREEN, true);
        sheetCode.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        sheetDevice.addView(sheetCode);
        app.space(sheetDevice, 4);
        sheetUri = app.text("", 12, app.MUTED, false);
        sheetDevice.addView(sheetUri);
        app.space(sheetDevice, 8);
        LinearLayout codeButtons = app.row();
        TextView openCode = app.button("Open browser", false, () -> openUrl(flow.verificationUri));
        codeButtons.addView(openCode);
        TextView copy = app.button("Copy code", false, () -> copyText("sign-in code", flow.userCode, "Code copied"));
        app.marginLeft(codeButtons, copy, 6);
        sheetDevice.addView(codeButtons);
        box.addView(sheetDevice);
        app.space(box, 10);
        LinearLayout actions = app.row();
        actions.addView(app.button("Cancel", false, flow::cancelLogin));
        box.addView(actions);
        sheet = new AlertDialog.Builder(app).setView(scroll).setCancelable(false).create();
        sheetProvider = flow.providerId;
        try {
            sheet.show();
            app.asSheet(sheet);
            sheet.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        } catch (Exception e) { sheet = null; }
    }

    private void showPrompt(final LoginFlow flow, final LoginFlow.Prompt p) {
        promptRequestId = p.requestId;
        AlertDialog dialog;
        if ("select".equals(p.type) && !p.options.isEmpty()) {
            String[] labels = new String[p.options.size()];
            for (int i = 0; i < labels.length; i++) {
                LoginFlow.Option o = p.options.get(i);
                labels[i] = o.label + (o.description.isEmpty() ? "" : " — " + o.description);
            }
            AlertDialog.Builder b = new AlertDialog.Builder(app).setTitle(p.message.isEmpty() ? "Choose sign-in method" : p.message)
                .setSingleChoiceItems(labels, -1, (d, which) -> {
                    String id = p.options.get(which).id;
                    flow.respondPrompt(p.requestId, id, false);
                    d.dismiss();
                })
                .setNegativeButton("Cancel", null);
            dialog = b.create();
            dialog.setOnShowListener(d -> {
                dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setOnClickListener(v -> {
                    flow.respondPrompt(p.requestId, null, true);
                    dialog.dismiss();
                });
            });
        } else {
            LinearLayout box = app.column();
            app.pad(box, 22, 12);
            if (!p.message.isEmpty()) {
                TextView msg = app.text(p.message, 14, app.FG, false);
                msg.setLineSpacing(app.dp(2), 1f);
                box.addView(msg);
                app.space(box, 10);
            }
            final EditText input = new EditText(app);
            input.setSingleLine(true);
            input.setTextSize(15);
            input.setTextColor(app.FG);
            input.setHintTextColor(app.MUTED);
            input.setHint(p.placeholder);
            input.setBackground(app.shape(app.PANEL, app.LINE, 10));
            app.pad(input, 13, 12);
            if ("secret".equals(p.type)) {
                input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
                input.setSaveEnabled(false);
            } else {
                input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
                input.setSaveEnabled(false);
            }
            box.addView(input);
            dialog = new AlertDialog.Builder(app).setView(box)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Continue", null)
                .create();
            dialog.setOnShowListener(d -> {
                dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setOnClickListener(v -> {
                    flow.respondPrompt(p.requestId, null, true);
                    dialog.dismiss();
                });
                dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
                    flow.respondPrompt(p.requestId, input.getText().toString(), false);
                    dialog.dismiss();
                });
            });
        }
        dialog.setOnCancelListener(d -> flow.respondPrompt(p.requestId, null, true));
        promptDialog = dialog;
        try { dialog.show(); app.asSheet(dialog); } catch (Exception e) { promptDialog = null; promptRequestId = null; }
    }

    private String safeFailure(String providerId, String message) {
        ArrayList<String> secrets = new ArrayList<>();
        Store store = app.store;
        Store.Provider provider = store == null ? null : store.findProvider(providerId);
        if (provider != null) {
            if (provider.key != null && !provider.key.isEmpty()) secrets.add(provider.key);
            try { secrets.addAll(AuthCredential.parse(provider.credential).secretValues()); }
            catch (IllegalArgumentException ignored) {}
        }
        String safe = AuthCredential.redact(message, secrets);
        return safe.isEmpty() ? "Sign-in failed." : safe;
    }

    private void showFailure(String providerId, String displayName, String message) {
        if (app.isDestroyed()) return;
        final String safe = safeFailure(providerId, message);
        LinearLayout box = app.column();
        app.pad(box, 22, 12);
        TextView msg = app.text(safe, 15, app.FG, false);
        msg.setLineSpacing(app.dp(2), 1f);
        msg.setTextIsSelectable(true);
        box.addView(msg);
        ScrollView scroll = new ScrollView(app);
        scroll.addView(box);
        try {
            if (failureDialog != null) failureDialog.dismiss();
            failureDialog = new AlertDialog.Builder(app)
                .setTitle("Sign-in failed")
                .setView(scroll)
                .setPositiveButton("Close", null)
                .create();
            failureDialog.show();
            app.asSheet(failureDialog);
        } catch (Exception ignored) { failureDialog = null; }
    }

    private void openUrl(String url) {
        if (url == null || url.isEmpty()) return;
        try {
            app.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            app.toast("No browser available");
        }
    }
}
