package nl.fiechtor.agent;

import android.content.Context;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;

// One short-lived, tool-less RPC engine running only assets/loginauth.js for a login or
// refresh. Pi's own OAuth flow runs there; the app talks to it through the extension-UI
// protocol. Credentials arrive over stdin and return over the pipe in memory; nothing is
// logged, passed in env/argv, or written outside the Keystore-encrypted store.
final class AuthEngine {
    interface Listener {
        void event(JSONObject event);
        void prompt(String requestId, JSONObject prompt);
        void result(String credentialJson);
        void error(String kind, String message);
    }

    static final class Handle {
        private final Process process;
        private final BufferedWriter writer;
        private final File temp;
        private final Object writeLock = new Object();
        private final Timer timer;
        private final Listener listener;
        private volatile boolean closed;

        Handle(Process process, BufferedWriter writer, File temp, Timer timer, Listener listener) {
            this.process = process; this.writer = writer; this.temp = temp;
            this.timer = timer; this.listener = listener;
        }

        void respondPrompt(String id, String value, boolean cancelled) {
            try {
                synchronized (writeLock) {
                    if (closed || writer == null) return;
                    JSONObject reply = new JSONObject();
                    reply.put("type", "extension_ui_response");
                    reply.put("id", id);
                    if (cancelled) reply.put("cancelled", true);
                    else reply.put("value", value == null ? "" : value);
                    writer.write(reply.toString());
                    writer.newLine();
                    writer.flush();
                }
            } catch (Exception ignored) {}
        }

        void cancel() {
            if (closed) return;
            closed = true;
            if (timer != null) timer.cancel();
            try { if (writer != null) writer.close(); } catch (IOException ignored) {}
            if (process != null) {
                process.destroy();
                try {
                    if (!process.waitFor(1, TimeUnit.SECONDS)) {
                        process.destroyForcibly();
                        process.waitFor(1, TimeUnit.SECONDS);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    process.destroyForcibly();
                }
            }
            if (temp != null) {
                LOGIN_TEMP.release(temp);
                Engine.removeTree(temp);
            }
        }
    }

    private static final LoginTemp LOGIN_TEMP = new LoginTemp();

    static void cleanupStale(Context app) {
        if (app != null) LOGIN_TEMP.cleanup(app.getCacheDir());
    }

    private AuthEngine() {}

    static Handle start(final Context app, final String providerId, final String action,
            final String deviceId, final String inputCredential, final Listener listener) {
        File createdTemp = null;
        Process createdProcess = null;
        try {
            final Context context = app.getApplicationContext();
            final Engine base = new Engine(context, new Engine.Listener() {
                public void event(JSONObject e) {}
                public void status(String s) {}
                public void failure(String s) {}
                public void skills(SkillCopies copies) {}
                public void extensions(ExtensionCopies copies) {}
            });
            base.prepare();
            final File temp = LOGIN_TEMP.create(context.getCacheDir());
            createdTemp = temp;
            final File home = new File(temp, "home"), agent = new File(home, ".pi/agent"), cwd = new File(temp, "workspace");
            home.mkdirs(); agent.mkdirs(); cwd.mkdirs();
            File script = new File(agent, "loginauth.js");
            base.copy("loginauth.js", script);
            Engine.Config cfg = new Engine.Config("", "", providerId, "", "test-model", "", "", Store.DEFAULT_THINKING,
                Collections.<String>emptyList(), null, null, false);
            cfg.offlineCatalog = true;
            Engine.configure(agent, cfg);
            ArrayList<String> cmd = new ArrayList<>(AuthProtocol.loginEngineArgs(
                base.executable(), providerId, script.getPath(), "test-model"));
            ProcessBuilder pb = base.builder(cmd, home, agent, cwd, cfg);
            pb.environment().putAll(AuthProtocol.loginEngineEnv(action, providerId, deviceId));
            final Process process = pb.start();
            createdProcess = process;
            final BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            final Timer timer = new Timer("pi-login-timeout", true);
            final Handle handle = new Handle(process, writer, temp, timer, listener);
            timer.schedule(new TimerTask() {
                public void run() {
                    if (handle.closed) return;
                    try { listener.error(action.equals("refresh") ? "retryable" : "login", "Sign-in timed out."); }
                    catch (RuntimeException ignored) {}
                    handle.cancel();
                }
            }, 15L * 60L * 1000L);
            Thread err = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                    while (r.readLine() != null) { /* discarded: never log stderr from a credential process */ }
                } catch (IOException ignored) {}
            }, "pi-login-stderr");
            err.setDaemon(true); err.start();
            Thread out = new Thread(() -> {
                boolean finished = false;
                try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        if (handle.closed || !line.startsWith("{")) continue;
                        JSONObject event;
                        try { event = new JSONObject(line); } catch (Exception e) { continue; }
                        String type = event.optString("type");
                        if ("extension_ui_request".equals(type)) {
                            String method = event.optString("method");
                            String id = event.optString("id", "");
                            if ("notify".equals(method)) {
                                String msg = event.optString("message", "");
                                if (msg.startsWith(AuthProtocol.LOGIN_EVENT_PREFIX)) {
                                    JSONObject payload = parseObject(msg.substring(AuthProtocol.LOGIN_EVENT_PREFIX.length()));
                                    if (payload != null && !handle.closed) safe(() -> listener.event(payload));
                                } else if (msg.startsWith(AuthProtocol.LOGIN_RESULT_PREFIX)) {
                                    final String credential = msg.substring(AuthProtocol.LOGIN_RESULT_PREFIX.length());
                                    finished = true;
                                    if (!handle.closed) safe(() -> listener.result(credential));
                                    break;
                                } else if (msg.startsWith(AuthProtocol.LOGIN_ERROR_PREFIX)) {
                                    JSONObject payload = parseObject(msg.substring(AuthProtocol.LOGIN_ERROR_PREFIX.length()));
                                    String kind = payload == null ? "retryable" : payload.optString("kind", "retryable");
                                    String message = payload == null ? "Sign in failed." : payload.optString("message", "Sign in failed.");
                                    finished = true;
                                    if (!handle.closed) safe(() -> listener.error(kind, message));
                                    break;
                                }
                            } else if ("input".equals(method) && AuthProtocol.LOGIN_CREDENTIAL_TAG.equals(event.optString("title"))) {
                                // Credentials enter the refresh process over stdin only.
                                if (inputCredential != null) handle.respondPrompt(id, inputCredential, false);
                                else handle.respondPrompt(id, null, true);
                            } else if ("input".equals(method) && AuthProtocol.LOGIN_PROMPT_TAG.equals(event.optString("title"))) {
                                JSONObject prompt = parseObject(event.optString("placeholder", ""));
                                if (prompt != null && !handle.closed) safe(() -> listener.prompt(id, prompt));
                            } else if ("select".equals(method) || "confirm".equals(method) || "input".equals(method) || "editor".equals(method)) {
                                handle.respondPrompt(id, null, true);
                            }
                        }
                    }
                } catch (IOException ignored) {}
                if (!finished && !handle.closed) {
                    String kind = action.equals("refresh") ? "retryable" : "login";
                    safe(() -> listener.error(kind, action.equals("refresh")
                        ? "Could not refresh sign-in. Try again." : "The sign-in process ended."));
                }
                handle.cancel();
            }, "pi-login-out");
            out.setDaemon(true); out.start();
            try {
                synchronized (writer) {
                    writer.write(Engine.object("id", "boot", "type", "get_state").toString());
                    writer.newLine();
                    writer.flush();
                }
            } catch (IOException ignored) {}
            return handle;
        } catch (Throwable e) {
            if (createdProcess != null) createdProcess.destroyForcibly();
            if (createdTemp != null) {
                LOGIN_TEMP.release(createdTemp);
                Engine.removeTree(createdTemp);
            }
            String failure = "Could not start the sign-in engine (" + e.getClass().getSimpleName() + ").";
            safe(() -> listener.error(action.equals("refresh") ? "retryable" : "login", failure));
            return null;
        }
    }

    // Blocking refresh used by AuthManager on a background thread. The stored credential is
    // passed to the tool-less refresh engine only after it asks for it over stdin.
    static AuthManager.Result refreshBlocking(final Context app, final String providerId, final String credentialJson) {
        final AuthManager.Result[] result = new AuthManager.Result[1];
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final Handle handle = start(app, providerId, "refresh", "", credentialJson, new Listener() {
            public void event(JSONObject event) {}
            public void prompt(String requestId, JSONObject prompt) {}
            public void result(String json) {
                result[0] = AuthManager.Result.ok(json);
                latch.countDown();
            }
            public void error(String kind, String message) {
                result[0] = AuthManager.Result.error(kind, message);
                latch.countDown();
            }
        });
        if (handle == null) {
            return AuthManager.Result.error("retryable", "Could not start the sign-in engine.");
        }
        try {
            if (!latch.await(120, TimeUnit.SECONDS)) {
                handle.cancel();
                return AuthManager.Result.error("retryable", "Refreshing the sign-in timed out. Try again.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            handle.cancel();
            return AuthManager.Result.error("retryable", "Refreshing the sign-in was interrupted. Try again.");
        }
        return result[0] == null
            ? AuthManager.Result.error("retryable", "The sign-in refresh ended without a result.")
            : result[0];
    }

    private static JSONObject parseObject(String text) {
        try { return new JSONObject(text); } catch (Exception e) { return null; }
    }

    private static void safe(Runnable run) {
        try { run.run(); } catch (RuntimeException ignored) {}
    }
}
