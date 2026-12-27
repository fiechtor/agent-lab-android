package nl.fiechtor.agent;

import java.io.File;
import java.util.*;
import java.util.concurrent.*;

public class AuthTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    static String credential(String access, String refresh, long expires, String extra) {
        return "{\"type\":\"oauth\",\"access\":\"" + access + "\",\"refresh\":\"" + refresh
            + "\",\"expires\":" + expires + (extra == null ? "" : "," + extra) + "}";
    }

    static Store newStore(StoreTest.MapBytes bytes, Store.Secrets secrets) {
        return Store.load(bytes, secrets, null);
    }

    static final class BlockingSecrets implements Store.Secrets {
        final StoreTest.FakeSecrets base = new StoreTest.FakeSecrets();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        volatile boolean block;
        public String[] encrypt(String value) throws Exception {
            if (block) {
                entered.countDown();
                if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("encrypt wait timed out");
            }
            return base.encrypt(value);
        }
        public String decrypt(String iv, String data) throws Exception { return base.decrypt(iv, data); }
    }

    public static void main(String[] args) throws Exception {
        credentialParsing();
        storeLoginLifecycle();
        staleAndConcurrent();
        managerTokensAndRefresh();
        keySaveWaitsForRefreshCommit();
        loginStaleness();
        backgroundAuthChangeDoesNotBlockLogin();
        cancellationMessages();
        loginTempCleanup();
        loginEngineContract();
        System.out.println("PASS: AuthTest " + checks + " checks");
    }

    static void credentialParsing() {
        String json = credential("tok-123456", "ref-123456", 1000000,
            "\"dpopKey\":{\"kty\":\"EC\",\"d\":\"private-dpop-key-value\"},"
            + "\"dpopNonce\":\"nonce-secret\",\"enterpriseUrl\":\"ghe.example.com\","
            + "\"availableModelIds\":[\"m1\",\"m2\"],\"availableClassifierModelIds\":[\"c1\"]");
        AuthCredential c = AuthCredential.parse(json);
        equal("tok-123456", c.accessToken(), "access token parsed");
        check(c.canRefresh(), "refresh token available");
        check(c.needsRefresh(960000), "within margin needs refresh");
        check(!c.needsRefresh(900000), "outside margin does not need refresh");
        String catalog = c.catalogJson();
        check(!catalog.contains("ref-123456"), "catalog payload has no refresh token");
        check(!catalog.contains("private-dpop-key-value") && !catalog.contains("dpopKey"),
            "catalog payload has no DPoP key");
        check(!catalog.contains("nonce-secret") && !catalog.contains("dpopNonce"),
            "catalog payload has no extra secret fields");
        check(catalog.contains("ghe.example.com") && catalog.contains("m1") && catalog.contains("c1"),
            "catalog payload keeps safe account metadata");
        check(catalog.contains("\"refresh\":\"\""), "catalog payload uses an empty refresh placeholder");
        String redacted = AuthCredential.redact("failed with tok-123456 and private-dpop-key-value", c.secretValues());
        check(!redacted.contains("tok-123456") && !redacted.contains("private-dpop-key-value"),
            "known secret values are redacted from error text");
        boolean rejected = false;
        try { AuthCredential.parse("{\"type\":\"oauth\",\"refresh\":\"r\",\"expires\":1}"); }
        catch (IllegalArgumentException e) { rejected = true; }
        check(rejected, "credential without access rejected");
        rejected = false;
        try { AuthCredential.parse("not json"); }
        catch (IllegalArgumentException e) { rejected = true; }
        check(rejected, "invalid credential JSON rejected");
        AuthCredential open = AuthCredential.parse(credential("api-key", "", 9007199254740991L, null));
        check(!open.canRefresh() && !open.needsRefresh(1_000_000L), "openrouter-like permanent key is valid");
    }

    static void storeLoginLifecycle() throws Exception {
        StoreTest.MapBytes bytes = new StoreTest.MapBytes();
        StoreTest.FakeSecrets secrets = new StoreTest.FakeSecrets();
        Store store = newStore(bytes, secrets);
        String first = credential("tok-1", "ref-1", 5000, "\"dpopKey\":{\"d\":\"dpop-secret-value\"}");
        Store.LoginSnapshot absent = store.loginSnapshot("openrouter");
        check(!absent.exists, "absent snapshot");
        check(store.commitLoginCredential("openrouter", "openrouter", "OpenRouter", absent, first),
            "first login added provider");
        Store.Provider p = store.findProvider("openrouter");
        check(p != null && p.isOAuth() && p.hasLogin() && !p.needsSignIn(), "provider is signed in");
        equal("", p.key, "login clears key");
        check(!bytes.map.toString().contains("tok-1") && !bytes.map.toString().contains("ref-1"),
            "credential not plain in storage");
        check(bytes.map.containsKey("provider.openrouter.login_iv")
            && bytes.map.containsKey("provider.openrouter.login_data"), "encrypted login fields written");
        Store reloaded = Store.load(bytes, secrets, null);
        equal("tok-1", AuthCredential.parse(reloaded.findProvider("openrouter").credential).accessToken(),
            "credential survives reload");

        // Switching from key to login clears key only after commit.
        Store keyed = newStore(bytes, secrets);
        keyed.addBuiltInProvider("anthropic", "Anthropic", "sk-ant-secret", null);
        Store.LoginSnapshot keySnap = keyed.loginSnapshot("anthropic");
        check(keyed.commitLoginCredential("anthropic", "anthropic", "Anthropic", keySnap,
            credential("tok-2", "ref-2", 9000000000000L, null)), "login over key succeeds");
        Store.Provider ant = keyed.findProvider("anthropic");
        check(ant.isOAuth() && ant.key.isEmpty() && ant.hasLogin(), "key replaced after login");
        check(!bytes.map.containsKey("provider.anthropic.key_iv")
            && !bytes.map.containsKey("provider.anthropic.key_data"), "key pair removed atomically");
        Store reloaded2 = Store.load(bytes, secrets, null);
        check(reloaded2.findProvider("anthropic").key.isEmpty() && reloaded2.findProvider("anthropic").hasLogin(),
            "key replacement persisted");

        // Rejected refresh clears credential and shows needs sign-in, keeping provider and profiles.
        Store.Profile prof = keyed.addProfile("P", "", "anthropic", "m", "off");
        check(keyed.rejectLoginCredential("anthropic", ant.credential), "rejected credential accepted once");
        check(ant.needsSignIn() && !ant.hasLogin(), "provider needs sign-in after rejected refresh");
        check(keyed.findProvider("anthropic") != null && keyed.findProfile(prof.id).providerId.equals("anthropic"),
            "provider and profiles kept after rejection");
        check(!keyed.rejectLoginCredential("anthropic", "old-credential"), "stale rejection does nothing");
        Store reloaded3 = Store.load(bytes, secrets, null);
        check(reloaded3.findProvider("anthropic").needsSignIn(), "needs sign-in survives reload");

        // New login replaces credential; sign-out clears credential and keeps entry.
        Store.LoginSnapshot snapOut = keyed.loginSnapshot("anthropic");
        check(keyed.commitLoginCredential("anthropic", "anthropic", "Anthropic", snapOut,
            credential("tok-3", "ref-3", 9000000000000L, null)), "login after sign-out/rejection works");
        keyed.signOutProvider("anthropic");
        check(keyed.findProvider("anthropic").needsSignIn(), "sign-out needs sign-in");
        check(keyed.findProvider("anthropic") != null && keyed.findProfile(prof.id) != null,
            "sign-out keeps provider and profiles");
        check(!bytes.map.containsKey("provider.anthropic.login_iv")
            && !bytes.map.containsKey("provider.anthropic.login_data"), "sign-out removes encrypted credential");
        Store reloaded4 = Store.load(bytes, secrets, null);
        check(reloaded4.findProvider("anthropic").needsSignIn(), "sign-out persists");

        // Decrypt failure marks login unavailable.
        bytes.map.put("provider.openrouter.login_data", "bad-cipher");
        Store broken = Store.load(bytes, new StoreTest.ThrowingDecryptSecrets(), null);
        // decrypt failing means secret exception swallowed; check login error state without crashing
        check(broken.findProvider("openrouter") == null || broken.findProvider("openrouter").needsSignIn(),
            "unreadable login credential is needs sign-in");
    }

    static void staleAndConcurrent() throws Exception {
        StoreTest.MapBytes bytes = new StoreTest.MapBytes();
        StoreTest.FakeSecrets secrets = new StoreTest.FakeSecrets();
        Store store = newStore(bytes, secrets);
        Store.Provider keyed = store.addBuiltInProvider("openrouter", "OpenRouter", "sk-old", null);
        Store.LoginSnapshot snap = store.loginSnapshot("openrouter"); // package-level manager test
        store.signOutProvider("openrouter");
        check(!store.commitLoginCredential("openrouter", "openrouter", "OpenRouter", snap,
            credential("stale-login", "ref", 9000000000000L, null)), "login after sign-out is discarded");
        check(store.findProvider("openrouter").needsSignIn(), "old login did not restore credential");

        Store store2 = newStore(bytes, secrets);
        Store.Provider existing = store2.addBuiltInProvider("anthropic", "Anthropic", "sk-old", null);
        Store.LoginSnapshot loginSnap = store2.loginSnapshot("anthropic");
        store2.updateProvider("anthropic", "Anthropic", "", "sk-new", null);
        check(!store2.commitLoginCredential("anthropic", "anthropic", "Anthropic", loginSnap,
            credential("stale-login", "ref", 9000000000000L, null)), "login after new key is discarded");
        Store.Provider after = store2.findProvider("anthropic");
        check("sk-new".equals(after.key) && !after.isOAuth() && after.credential.isEmpty(),
            "new key kept and old login not restored");

        // Refresh snapshot condition.
        String oldCred = credential("tok-old", "ref-old", 1000, null);
        String newCred = credential("tok-new", "ref-new", 9000000000000L, null);
        Store.LoginSnapshot absent = store2.loginSnapshot("openrouter");
        store2.commitLoginCredential("openrouter", "openrouter", "OpenRouter", absent, oldCred);
        store2.signOutProvider("openrouter");
        check(!store2.commitRefreshedCredential("openrouter", oldCred, newCred),
            "refresh after sign-out is discarded");
        check(store2.findProvider("openrouter").needsSignIn(), "refresh did not bring credential back");
        store2.commitLoginCredential("openrouter", "openrouter", "OpenRouter", store2.loginSnapshot("openrouter"), oldCred);
        store2.updateProvider("openrouter", "OpenRouter", "", "sk-key", null);
        check(!store2.commitRefreshedCredential("openrouter", oldCred, newCred),
            "refresh after new key is discarded");
        equal("sk-key", store2.findProvider("openrouter").key, "new key stays after stale refresh");
        check(store2.findProvider("openrouter").credential.isEmpty(), "stale refresh did not restore credential");

        // Same old credential refresh only once under concurrency.
        StoreTest.MapBytes cbytes = new StoreTest.MapBytes();
        Store cstore = newStore(cbytes, secrets);
        cstore.commitLoginCredential("openrouter", "openrouter", "OpenRouter", cstore.loginSnapshot("openrouter"),
            credential("tok-old", "ref-old", 1000, null));
        final int[] refreshes = {0};
        final CountDownLatch gate = new CountDownLatch(1);
        AuthManager mgr = new AuthManager(cstore, (id, cred) -> {
            synchronized (refreshes) { refreshes[0]++; }
            try { gate.await(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            return AuthManager.Result.ok(credential("tok-new", "ref-new", 9000000000000L, null));
        }, () -> 2000L);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<String> a = pool.submit(() -> mgr.accessToken("openrouter"));
        Future<String> b = pool.submit(() -> mgr.accessToken("openrouter"));
        Thread.sleep(100);
        gate.countDown();
        equal("tok-new", a.get(5, TimeUnit.SECONDS), "first concurrent reader gets refreshed token");
        equal("tok-new", b.get(5, TimeUnit.SECONDS), "second concurrent reader gets refreshed token");
        equal(1, refreshes[0], "concurrent token reads refresh once");
        pool.shutdownNow();
    }

    static void managerTokensAndRefresh() throws Exception {
        StoreTest.MapBytes bytes = new StoreTest.MapBytes();
        StoreTest.FakeSecrets secrets = new StoreTest.FakeSecrets();
        Store store = newStore(bytes, secrets);
        long now = 10_000_000L;
        store.commitLoginCredential("openrouter", "openrouter", "OpenRouter", store.loginSnapshot("openrouter"),
            credential("or-access-secret", "or-refresh-secret", now + 10_000_000L,
                "\"dpopKey\":{\"d\":\"dpop-secret-value\"}"));
        store.commitLoginCredential("anthropic", "anthropic", "Anthropic", store.loginSnapshot("anthropic"),
            credential("ant-access-secret", "ant-refresh-secret", now + 10_000_000L, null));
        AuthManager mgr = new AuthManager(store, (id, cred) -> AuthManager.Result.error("retryable", "no refresh"), () -> now);

        // Session token always answers for the profile's provider, ignoring the requested id.
        String token = mgr.sessionToken("openrouter", "anthropic");
        equal("or-access-secret", token, "session token uses session provider not requested provider");
        check(!token.contains("refresh") && !token.contains("dpop") && !token.contains("ant-access"),
            "session token hands out only access token");
        boolean noOther = false;
        try { mgr.sessionToken("google", "anthropic"); }
        catch (AuthManager.AuthError e) { noOther = true; }
        check(noOther, "session token never falls back to another provider");
        equal(Store.loginReplacesKeyNote(), "Signing in replaces the saved API key only after sign-in succeeds.",
            "form notes login replaces key");
        equal(Store.keyReplacesLoginNote(), "Saving an API key replaces the saved sign-in only after the key is saved.",
            "form notes key replaces login");
        String payload = mgr.catalogPayload("openrouter");
        check(payload.contains("or-access-secret") && !payload.contains("or-refresh-secret")
            && !payload.contains("dpop-secret-value"), "catalog payload has access and safe metadata only");

        // Rejected refresh clears credential and shows needs sign-in.
        store.commitLoginCredential("anthropic", "anthropic", "Anthropic", store.loginSnapshot("anthropic"),
            credential("ant-access-2", "ant-refresh-2", now + 1, null));
        AuthManager rejected = new AuthManager(store,
            (id, cred) -> AuthManager.Result.error("rejected", "invalid_grant"), () -> now);
        try { rejected.accessToken("anthropic"); check(false, "rejected refresh must throw"); }
        catch (AuthManager.AuthError e) {
            equal(AuthManager.KIND_SIGN_IN, e.kind, "rejected refresh is sign-in-again kind");
            equal("Sign in again", e.getMessage(), "rejected refresh message");
        }
        check(store.findProvider("anthropic").needsSignIn(), "rejected refresh clears credential");

        // Network/server error keeps credential, retryable message, secrets redacted.
        store.commitLoginCredential("anthropic", "anthropic", "Anthropic", store.loginSnapshot("anthropic"),
            credential("ant-secret-token", "ant-secret-refresh", now + 1, null));
        AuthManager retry = new AuthManager(store,
            (id, cred) -> AuthManager.Result.error("retryable", "server error with ant-secret-refresh"), () -> now);
        try { retry.accessToken("anthropic"); check(false, "retry refresh must throw"); }
        catch (AuthManager.AuthError e) {
            equal(AuthManager.KIND_RETRY, e.kind, "network/server error is retryable");
            equal(AuthManager.REFRESH_FAILED, e.getMessage(), "retry refresh uses one clear message");
            check(!e.getMessage().contains("ant-secret-refresh") && !e.getMessage().contains("server error"),
                "retry message hides raw provider text and secrets");
        }
        check(store.findProvider("anthropic").hasLogin(), "network/server error keeps credential");

        // Rotated refresh persists before token is returned and replaces old secret.
        store.commitLoginCredential("openrouter", "openrouter", "OpenRouter", store.loginSnapshot("openrouter"),
            credential("old-access-x", "old-refresh-x", now + 1, null));
        final boolean[] returned = {false};
        AuthManager rotating = new AuthManager(store, (id, cred) -> AuthManager.Result.ok(
            credential("new-access-x", "new-refresh-x", now + 9000000, null)), () -> now);
        equal("new-access-x", rotating.accessToken("openrouter"), "rotated access token returned");
        Store.Provider p = store.findProvider("openrouter");
        AuthCredential after = AuthCredential.parse(p.credential);
        equal("new-refresh-x", after.refresh, "rotated refresh token persisted before hand-out");
        check(!p.credential.contains("old-access") && !p.credential.contains("old-refresh"),
            "old credential gone after rotation");
        Store reloaded = Store.load(bytes, secrets, null);
        equal("new-refresh-x", AuthCredential.parse(reloaded.findProvider("openrouter").credential).refresh,
            "rotated refresh token survives reload");

        // If persisting refreshed credential fails, no token is handed out.
        store.commitLoginCredential("openrouter", "openrouter", "OpenRouter", store.loginSnapshot("openrouter"),
            credential("old-access-y", "old-refresh-y", now + 1, null));
        bytes.failCommit = true;
        AuthManager failingSave = new AuthManager(store, (id, cred) -> AuthManager.Result.ok(
            credential("new-access-y", "new-refresh-y", now + 9000000, null)), () -> now);
        boolean threw = false;
        try { failingSave.accessToken("openrouter"); }
        catch (AuthManager.AuthError e) { threw = true; }
        check(threw, "failed persistence does not hand out new access token");
        check(AuthCredential.parse(store.findProvider("openrouter").credential).access.equals("old-access-y"),
            "failed persistence leaves old credential");

        // Expired with no refresh token clears and asks for sign in.
        store.commitLoginCredential("meta", "meta", "Meta", store.loginSnapshot("meta"),
            credential("meta-access", "", now + 1, null));
        try { rotating.accessToken("meta"); check(false, "unrefreshable expired credential must throw"); }
        catch (AuthManager.AuthError e) { equal(AuthManager.KIND_SIGN_IN, e.kind, "unrefreshable is sign-in-again"); }
        check(store.findProvider("meta").needsSignIn(), "unrefreshable cleared credential");

        // Mutations during in-flight refresh do not bring old/new credential back.
        store.commitLoginCredential("xai", "xai", "xAI", store.loginSnapshot("xai"),
            credential("xai-old-access", "xai-old-refresh", now + 1, null));
        AuthManager race = new AuthManager(store, (id, cred) -> {
            store.signOutProvider(id);
            return AuthManager.Result.ok(credential("xai-new-access", "xai-new-refresh", now + 9000000, null));
        }, () -> now);
        try { race.accessToken("xai"); check(false, "sign-out during refresh must throw"); }
        catch (AuthManager.AuthError e) { equal(AuthManager.KIND_SIGN_IN, e.kind, "sign-out during refresh is sign-in-again"); }
        check(store.findProvider("xai").needsSignIn() && !store.findProvider("xai").credential.contains("xai-new"),
            "sign-out during refresh keeps credential cleared");

        store.commitLoginCredential("kimi-coding", "kimi-coding", "Kimi", store.loginSnapshot("kimi-coding"),
            credential("kimi-old-access", "kimi-old-refresh", now + 1, null));
        AuthManager keyRace = new AuthManager(store, (id, cred) -> {
            try { store.updateProvider(id, "Kimi", "", "sk-new-key", null); }
            catch (Exception e) { throw new RuntimeException(e); }
            return AuthManager.Result.ok(credential("kimi-new-access", "kimi-new-refresh", now + 9000000, null));
        }, () -> now);
        try { keyRace.accessToken("kimi-coding"); check(false, "new key during refresh must throw"); }
        catch (AuthManager.AuthError e) { equal(AuthManager.KIND_SIGN_IN, e.kind, "new key during refresh is sign-in-again"); }
        Store.Provider kim = store.findProvider("kimi-coding");
        check(!kim.isOAuth() && "sk-new-key".equals(kim.key) && kim.credential.isEmpty(),
            "new key during refresh is not overwritten by refreshed login");
    }

    // A new API key saved while a refresh is encrypting its rotated credential must wait for
    // the refresh commit, then replace it; the old login must never overwrite the new key.
    static void keySaveWaitsForRefreshCommit() throws Exception {
        StoreTest.MapBytes bytes = new StoreTest.MapBytes();
        BlockingSecrets secrets = new BlockingSecrets();
        Store store = newStore(bytes, secrets);
        final long now = 1000L;
        store.commitLoginCredential("anthropic", "anthropic", "Anthropic", store.loginSnapshot("anthropic"),
            credential("old-access", "old-refresh", now + 1, null));
        secrets.block = true;
        final AuthManager mgr = new AuthManager(store,
            (id, cred) -> AuthManager.Result.ok(credential("new-access", "new-refresh", now + 9000000, null)), () -> now);
        final String[] token = {null};
        final Throwable[] refreshError = {null};
        Thread refresh = new Thread(() -> {
            try { token[0] = mgr.accessToken("anthropic"); }
            catch (Throwable t) { refreshError[0] = t; }
        }, "refresh-test");
        refresh.start();
        check(secrets.entered.await(5, TimeUnit.SECONDS), "refresh reached the encrypted credential write");

        final boolean[] saved = {false};
        final Throwable[] saveError = {null};
        Thread saver = new Thread(() -> {
            try { store.updateProvider("anthropic", "Anthropic", "", "sk-new-key", null); saved[0] = true; }
            catch (Throwable t) { saveError[0] = t; }
        }, "key-save-test");
        saver.start();
        long deadline = System.currentTimeMillis() + 2000;
        while (saver.isAlive() && saver.getState() != Thread.State.BLOCKED && System.currentTimeMillis() < deadline)
            Thread.sleep(5);
        check(saver.isAlive() && saver.getState() == Thread.State.BLOCKED,
            "saving a new key waits while the refresh commit is encrypting");
        secrets.block = false;
        secrets.release.countDown();
        refresh.join(5000);
        saver.join(5000);
        check(!refresh.isAlive() && !saver.isAlive(), "refresh and key save both finish");
        check(refreshError[0] == null, "refresh completes without error: " + refreshError[0]);
        check(saveError[0] == null && saved[0], "key save completes: " + saveError[0]);
        equal("new-access", token[0], "refreshed access token returned before the key save");
        Store.Provider after = store.findProvider("anthropic");
        check(!after.isOAuth() && "sk-new-key".equals(after.key) && after.credential.isEmpty(),
            "new key is saved and the old login is not restored");
        check(!bytes.map.containsKey("provider.anthropic.login_data"),
            "login secret fields are removed by the key save");
        Store reloaded = Store.load(bytes, secrets, null);
        Store.Provider again = reloaded.findProvider("anthropic");
        check(again != null && !again.isOAuth() && "sk-new-key".equals(again.key),
            "new key survives a reload without the old credential");
    }

    static void backgroundAuthChangeDoesNotBlockLogin() throws Exception {
        StoreTest.MapBytes bytes = new StoreTest.MapBytes();
        StoreTest.FakeSecrets secrets = new StoreTest.FakeSecrets();
        Store store = newStore(bytes, secrets);
        AuthManager mgr = new AuthManager(store, (id, cred) -> AuthManager.Result.error("retryable", ""), () -> 1000L);
        String first = credential("tok-a", "ref-a", 9000000000000L, null);
        check(store.commitLoginCredential("openrouter", "openrouter", "OpenRouter", store.loginSnapshot("openrouter"), first),
            "initial login stored");
        Store.LoginSnapshot snap = mgr.beginLogin("openrouter");
        String firstRaw = store.loginSnapshot("openrouter").credential;
        String rotated = credential("tok-b", "ref-b", 9000000000000L, null);
        check(store.commitRefreshedCredential("openrouter", firstRaw, rotated), "background refresh rotated token");
        equal(snap.revision, store.loginSnapshot("openrouter").revision, "background refresh keeps owner revision");
        check(mgr.commitLogin("openrouter", "openrouter", "OpenRouter", snap,
            credential("tok-c", "ref-c", 9000000000000L, null)), "login succeeds after background refresh");
        equal("tok-c", AuthCredential.parse(store.findProvider("openrouter").credential).access,
            "fresh owner login replaced the refreshed token");

        Store.LoginSnapshot afterLogin = mgr.beginLogin("openrouter");
        String current = store.findProvider("openrouter").credential;
        check(store.rejectLoginCredential("openrouter", current), "background refresh rejection cleared token");
        equal(afterLogin.revision, store.loginSnapshot("openrouter").revision, "background rejection keeps owner revision");
        check(mgr.commitLogin("openrouter", "openrouter", "OpenRouter", afterLogin,
            credential("tok-d", "ref-d", 9000000000000L, null)), "login succeeds after background rejection");
        equal("tok-d", AuthCredential.parse(store.findProvider("openrouter").credential).access,
            "fresh owner login restored sign-in after rejection");

        // Owner changes still block stale logins.
        Store.LoginSnapshot beforeSignOut = mgr.beginLogin("openrouter");
        mgr.signOut("openrouter");
        check(!mgr.commitLogin("openrouter", "openrouter", "OpenRouter", beforeSignOut,
            credential("late", "ref", 9000000000000L, null)), "sign-out still blocks stale login");
        store.updateProvider("openrouter", "OpenRouter", "", "sk-owner", null);
        Store.LoginSnapshot beforeKey = mgr.beginLogin("openrouter");
        store.updateProvider("openrouter", "OpenRouter", "", "sk-owner-2", null);
        check(!mgr.commitLogin("openrouter", "openrouter", "OpenRouter", beforeKey,
            credential("late-2", "ref", 9000000000000L, null)), "new key still blocks stale login");
    }

    static void cancellationMessages() {
        check(AuthProtocol.isCancellation("Login cancelled"), "login cancelled is cancellation");
        check(AuthProtocol.isCancellation("Sign-in cancelled."), "sign-in cancelled is cancellation");
        check(AuthProtocol.isCancellation("sign in was cancelled"), "was cancelled is cancellation");
        check(!AuthProtocol.isCancellation("Token exchange failed"), "failure is not cancellation");
        check(!AuthProtocol.isCancellation("Sign in failed."), "failed sign-in is not cancellation");
        check(!AuthProtocol.isCancellation(null), "null is not cancellation");
    }

    static void loginTempCleanup() throws Exception {
        File cache = java.nio.file.Files.createTempDirectory("agentlab-login-cache-test").toFile();
        try {
            LoginTemp live = new LoginTemp();
            File keep = live.create(cache);
            File marker = new File(keep, "keep.txt");
            java.nio.file.Files.write(marker.toPath(), "keep".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            File stale = new File(cache, "pi-login-leftover");
            check(stale.mkdirs() && new File(stale, "old").createNewFile(), "stale login dir set up");
            File alsoLive = live.create(cache);
            check(new File(keep, "keep.txt").isFile(), "active login dir is kept by cleanup");
            check(!stale.exists(), "stale login dir is removed by cleanup");
            // A new process has no active dirs: every prior pi-login-* is stale.
            LoginTemp restarted = new LoginTemp();
            File fresh = restarted.create(cache);
            check(!keep.exists() && !alsoLive.exists(), "process restart cleans leftover login dirs");
            check(fresh.isDirectory() && fresh.getName().startsWith("pi-login-"), "fresh login dir created");
            live.release(keep); live.release(alsoLive); restarted.release(fresh);
        } finally { Quarantine.deleteTree(cache); }
    }

    static void loginEngineContract() {
        List<String> args = AuthProtocol.loginEngineArgs("/engine", "github-copilot", "/tmp/loginauth.js", "test-model");
        int extensions = 0, scripts = 0;
        for (int i = 0; i < args.size(); i++) {
            if ("-e".equals(args.get(i))) { extensions++; if (i + 1 < args.size() && args.get(i + 1).endsWith("loginauth.js")) scripts++; }
            if ("--skill".equals(args.get(i))) check(false, "login engine must not load skills");
        }
        equal(1, extensions, "login engine loads exactly one extension");
        equal(1, scripts, "login engine loads only loginauth.js");
        for (String flag : new String[]{"--no-extensions", "--no-skills", "--no-prompt-templates", "--no-context-files", "--no-tools", "--no-mcp"})
            check(args.contains(flag), "login engine passes " + flag);
        check(!args.contains("--context") && !args.contains("--skill"), "no extra skill/context flags");
        Map<String,String> env = AuthProtocol.loginEngineEnv("refresh", "github-copilot", "dev-1");
        equal("refresh", env.get("AGENT_LAB_AUTH_ACTION"), "auth action env");
        equal("github-copilot", env.get("AGENT_LAB_PROVIDER"), "provider env");
        equal("dev-1", env.get("AGENT_LAB_DEVICE_ID"), "device id env");
        check(!env.toString().contains("access") && !env.toString().contains("refresh_token") && !env.toString().contains("credential"),
            "no credential is passed through the login/refresh engine environment");
    }

    static void loginStaleness() throws Exception {
        StoreTest.MapBytes bytes = new StoreTest.MapBytes();
        StoreTest.FakeSecrets secrets = new StoreTest.FakeSecrets();
        Store store = newStore(bytes, secrets);
        AuthManager mgr = new AuthManager(store, (id, cred) -> AuthManager.Result.error("retryable", ""), () -> 1000L);
        Store.LoginSnapshot snap = mgr.beginLogin("openrouter");
        store.addBuiltInProvider("openrouter", "OpenRouter", "sk-other", null);
        check(!mgr.commitLogin("openrouter", "openrouter", "OpenRouter", snap,
            credential("late-login", "ref", 9000000000000L, null)), "stale login discarded after provider added");
        equal("sk-other", store.findProvider("openrouter").key, "provider added during login keeps its key");
        check(!store.findProvider("openrouter").isOAuth(), "stale login did not turn provider into login");

        // Sign-out during an in-flight login keeps the entry needing sign-in and discards the result.
        mgr.signOut("openrouter");
        check(store.findProvider("openrouter").needsSignIn(), "sign-out keeps provider needing sign-in");
        Store.LoginSnapshot afterSignOut = mgr.beginLogin("openrouter");
        mgr.signOut("openrouter");
        check(!mgr.commitLogin("openrouter", "openrouter", "OpenRouter", afterSignOut,
            credential("late-login-2", "ref", 9000000000000L, null)), "stale login discarded after sign-out");
        check(store.findProvider("openrouter").needsSignIn(), "stale login did not restore after sign-out");

        // Login committing over an existing key clears the key only on success.
        store.updateProvider("openrouter", "OpenRouter", "", "sk-saved", null);
        Store.LoginSnapshot keySnap = mgr.beginLogin("openrouter");
        check(keySnap.exists && "api_key".equals(keySnap.authType), "key snapshot captured");
        check(!mgr.commitLogin("openrouter", "openrouter", "OpenRouter", keySnap, "{\"type\":\"oauth\"}"),
            "invalid login result does not commit");
        check("sk-saved".equals(store.findProvider("openrouter").key)
            && !store.findProvider("openrouter").isOAuth(), "failed login leaves the saved key intact");
        check(mgr.commitLogin("openrouter", "openrouter", "OpenRouter", keySnap,
            credential("ok-login", "ref", 9000000000000L, null)), "fresh login commits");
        Store.Provider committed = store.findProvider("openrouter");
        check(committed.isOAuth() && committed.key.isEmpty(), "login success clears key");
        mgr.signOut("openrouter");
        check(store.findProvider("openrouter").needsSignIn(), "manager sign-out keeps provider needing sign-in");
    }
}
