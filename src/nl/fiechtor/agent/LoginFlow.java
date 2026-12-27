package nl.fiechtor.agent;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import org.json.*;
import java.util.*;

// Process-wide active provider sign-in: the tool-less engine process and its prompts/events
// live here, not in the Activity, so going to the browser or recreating the Activity keeps
// the login running. The UI attaches as an observer and can render the current state again.
final class LoginFlow {
    interface Observer {
        void changed();
        void finished(String providerId, String displayName, boolean signedIn, boolean credentialChanged, String message);
    }
    interface CredentialChanged { void providerChanged(String providerId); }

    static final class Option {
        final String id, label, description;
        Option(String id, String label, String description) {
            this.id = id == null ? "" : id; this.label = label == null || label.isEmpty() ? this.id : label;
            this.description = description == null ? "" : description;
        }
    }

    static final class Prompt {
        final String requestId, type, message, placeholder;
        final ArrayList<Option> options = new ArrayList<>();
        Prompt(String requestId, String type, String message, String placeholder) {
            this.requestId = requestId == null ? "" : requestId;
            this.type = type == null ? "text" : type;
            this.message = message == null ? "" : message;
            this.placeholder = placeholder == null ? "" : placeholder;
        }
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private AuthManager auth;
    private Observer observer;
    private CredentialChanged credentialChanged;

    boolean active;
    String providerId = "", engineId = "", providerName = "", displayName = "";
    String status = "", authUrl = "", authInstructions = "", infoMessage = "";
    String infoLinkLabel = "", infoLinkUrl = "";
    String userCode = "", verificationUri = "";
    int intervalSeconds, expiresInSeconds;
    Prompt prompt;

    private AuthEngine.Handle handle;
    private Store.LoginSnapshot snapshot;
    private int serial;

    LoginFlow(Context context, AuthManager auth) {
        this.app = context.getApplicationContext();
        this.auth = auth;
    }

    void setAuth(AuthManager auth) { this.auth = auth; }
    void setCredentialChanged(CredentialChanged listener) { this.credentialChanged = listener; }
    void setObserver(Observer observer) {
        this.observer = observer;
        if (observer != null) observer.changed();
    }
    void clearObserver(Observer observer) {
        if (this.observer == observer) this.observer = null;
    }

    private void changed() {
        if (observer != null) observer.changed();
    }

    void startLogin(String providerId, String engineId, String providerName, String displayName) {
        if (active && Objects.equals(providerId, this.providerId)) return;
        if (active) cancelLogin();
        final int mySerial = ++serial;
        this.providerId = providerId == null ? "" : providerId;
        this.engineId = engineId == null ? "" : engineId;
        this.providerName = providerName == null ? "" : providerName;
        this.displayName = displayName == null || displayName.isEmpty() ? (providerName == null ? providerId : providerName) : displayName;
        active = true;
        snapshot = auth.beginLogin(this.providerId);
        status = "Starting sign-in…"; authUrl = ""; authInstructions = ""; infoMessage = "";
        infoLinkLabel = ""; infoLinkUrl = ""; userCode = ""; verificationUri = "";
        intervalSeconds = 0; expiresInSeconds = 0; prompt = null; handle = null;
        LoginService.start(app, this.displayName);
        changed();
        final String launchProvider = this.providerId, launchEngine = this.engineId, launchName = this.providerName, launchDisplay = this.displayName;
        new Thread(() -> {
            AuthEngine.Handle started = AuthEngine.start(app, launchProvider, "login", DeviceId.get(app), null,
                new AuthEngine.Listener() {
                    public void event(final JSONObject event) {
                        main.post(() -> handleEvent(mySerial, event));
                    }
                    public void prompt(final String requestId, final JSONObject value) {
                        main.post(() -> handlePrompt(mySerial, requestId, value));
                    }
                    public void result(final String credentialJson) {
                        main.post(() -> handleResult(mySerial, credentialJson));
                    }
                    public void error(final String kind, final String message) {
                        main.post(() -> handleError(mySerial, kind, message));
                    }
                });
            main.post(() -> {
                if (!active || serial != mySerial) {
                    if (started != null) started.cancel();
                    return;
                }
                handle = started;
            });
        }, "login-engine").start();
    }

    private boolean current(int mySerial) {
        return active && serial == mySerial;
    }

    private void handleEvent(int mySerial, JSONObject event) {
        if (!current(mySerial) || event == null) return;
        String type = event.optString("type", "");
        if ("progress".equals(type)) {
            String message = McpServers.clean(event.optString("message", ""));
            if (!message.isEmpty()) status = message;
        } else if ("auth_url".equals(type)) {
            authUrl = event.optString("url", "");
            authInstructions = McpServers.clean(event.optString("instructions", ""));
            if (authUrl.isEmpty()) return;
            status = "Open the sign-in page in your browser.";
        } else if ("device_code".equals(type)) {
            userCode = event.optString("userCode", "");
            verificationUri = event.optString("verificationUri", "");
            intervalSeconds = event.optInt("intervalSeconds", 0);
            expiresInSeconds = event.optInt("expiresInSeconds", 0);
            status = "Enter the code in your browser.";
        } else if ("info".equals(type)) {
            infoMessage = McpServers.clean(event.optString("message", ""));
            JSONArray links = event.optJSONArray("links");
            if (links != null && links.length() > 0) {
                JSONObject link = links.optJSONObject(0);
                if (link != null) {
                    infoLinkLabel = McpServers.clean(link.optString("label", ""));
                    infoLinkUrl = link.optString("url", "");
                }
            }
        } else return;
        changed();
    }

    private void handlePrompt(int mySerial, String requestId, JSONObject value) {
        if (!current(mySerial) || value == null) return;
        Prompt p = new Prompt(requestId, value.optString("type", "text"),
            McpServers.clean(value.optString("message", "")), McpServers.clean(value.optString("placeholder", "")));
        JSONArray options = value.optJSONArray("options");
        if (options != null) for (int i = 0; i < options.length(); i++) {
            JSONObject o = options.optJSONObject(i);
            if (o != null) p.options.add(new Option(o.optString("id", ""), McpServers.clean(o.optString("label", "")),
                McpServers.clean(o.optString("description", ""))));
        }
        prompt = p;
        if (!p.message.isEmpty()) status = p.message;
        changed();
    }

    private void handleResult(int mySerial, String credentialJson) {
        if (!current(mySerial)) return;
        try { AuthCredential.parse(credentialJson); }
        catch (IllegalArgumentException e) { finish(mySerial, false, false, "The provider returned an unreadable sign-in credential."); return; }
        boolean committed = auth.commitLogin(providerId, engineId, providerName, snapshot, credentialJson);
        if (committed) finish(mySerial, true, true, "Signed in to " + displayName + ".");
        else finish(mySerial, false, false, "Sign-in was not saved because the provider changed.");
    }

    private void handleError(int mySerial, String kind, String message) {
        if (!current(mySerial)) return;
        String shown = message == null || message.trim().isEmpty() ? "Sign in failed. Try again." : message;
        if (AuthProtocol.isCancellation(shown)) {
            finish(mySerial, false, false, "Sign-in cancelled.");
            return;
        }
        finish(mySerial, false, false, shown);
    }

    private void finish(int mySerial, boolean signedIn, boolean changedCredential, String message) {
        if (!current(mySerial)) return;
        serial++;
        active = false;
        prompt = null;
        handle = null;
        LoginService.stop(app);
        String pid = providerId, display = displayName;
        if (observer != null) {
            observer.changed();
            observer.finished(pid, display, signedIn, changedCredential, message);
        } else if (changedCredential && credentialChanged != null) {
            credentialChanged.providerChanged(pid);
        }
    }

    void respondPrompt(String requestId, String value, boolean cancelled) {
        if (!active || prompt == null || requestId == null || !requestId.equals(prompt.requestId)) return;
        prompt = null;
        AuthEngine.Handle current = handle;
        if (current != null) current.respondPrompt(requestId, value, cancelled);
        changed();
    }

    void cancelLogin() {
        if (!active) return;
        serial++;
        active = false;
        prompt = null;
        AuthEngine.Handle current = handle;
        handle = null;
        if (current != null) current.cancel();
        LoginService.stop(app);
        String pid = providerId, display = displayName;
        if (observer != null) {
            observer.changed();
            observer.finished(pid, display, false, false, "Sign-in cancelled.");
        }
    }
}
