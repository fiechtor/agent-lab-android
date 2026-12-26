package nl.fiechtor.agent;

import java.util.*;

// Pure-Java credential lifecycle: current access token, serialized refresh, login commit
// snapshots and sign-out. No Android types, so tests can drive it with a fake refresher.
final class AuthManager {
    static final int KIND_SIGN_IN = 1, KIND_RETRY = 2;
    static final String SIGN_IN_AGAIN = "Sign in again";

    static final class AuthError extends Exception {
        final int kind;
        AuthError(int kind, String message) {
            super(message);
            this.kind = kind;
        }
    }

    interface Clock { long nowMs(); }

    static final class Result {
        final boolean ok;
        final String credentialJson, errorKind, errorMessage;
        private Result(boolean ok, String credentialJson, String errorKind, String errorMessage) {
            this.ok = ok; this.credentialJson = credentialJson;
            this.errorKind = errorKind; this.errorMessage = errorMessage;
        }
        static Result ok(String credentialJson) { return new Result(true, credentialJson, "", ""); }
        static Result error(String kind, String message) {
            return new Result(false, "", kind == null ? "retryable" : kind, message == null ? "" : message);
        }
    }

    interface Refresher {
        // Runs Pi's own refresh in a tool-less process. Blocking; called off the UI thread.
        Result refresh(String providerId, String credentialJson);
    }

    private Store store;
    private final Refresher refresher;
    private final Clock clock;
    private final HashMap<String,Object> locks = new HashMap<>();

    AuthManager(Store store, Refresher refresher, Clock clock) {
        this.store = store;
        this.refresher = refresher;
        this.clock = clock == null ? new Clock() { public long nowMs() { return System.currentTimeMillis(); } } : clock;
    }

    void setStore(Store store) { this.store = store; }

    private Object lockFor(String providerId) {
        String key = providerId == null ? "" : providerId;
        synchronized (locks) {
            Object lock = locks.get(key);
            if (lock == null) { lock = new Object(); locks.put(key, lock); }
            return lock;
        }
    }

    private static AuthCredential parseOrSignIn(Store.Provider p) throws AuthError {
        try { return AuthCredential.parse(p.credential); }
        catch (IllegalArgumentException e) { throw new AuthError(KIND_SIGN_IN, SIGN_IN_AGAIN); }
    }

    // Returns a usable current credential for a provider, refreshing it under the
    // per-provider lock and persisting the rotated credential before its access token
    // is returned. Network/server failures keep the credential; a rejected refresh
    // clears it so the provider shows needs sign-in.
    private AuthCredential freshCredential(String providerId) throws AuthError {
        Store.Provider p = store.findProvider(providerId);
        if (p == null || !p.isOAuth() || p.needsSignIn())
            throw new AuthError(KIND_SIGN_IN, SIGN_IN_AGAIN);
        AuthCredential credential = parseOrSignIn(p);
        if (!credential.needsRefresh(clock.nowMs())) return credential;
        if (!credential.canRefresh()) {
            try { store.rejectLoginCredential(providerId, credential.raw); }
            catch (RuntimeException e) { throw new AuthError(KIND_RETRY, "Could not clear the expired sign-in. Try again."); }
            throw new AuthError(KIND_SIGN_IN, SIGN_IN_AGAIN);
        }
        Result result;
        try { result = refresher.refresh(providerId, credential.raw); }
        catch (RuntimeException e) { result = Result.error("retryable", "Could not refresh sign-in. Try again."); }
        if (result == null) result = Result.error("retryable", "Could not refresh sign-in. Try again.");
        if (result.ok) {
            AuthCredential next;
            try { next = AuthCredential.parse(result.credentialJson); }
            catch (IllegalArgumentException e) {
                throw new AuthError(KIND_RETRY, "The provider sent an unreadable refreshed sign-in. Try again.");
            }
            boolean committed;
            try { committed = store.commitRefreshedCredential(providerId, credential.raw, next.raw); }
            catch (Exception e) { throw new AuthError(KIND_RETRY, "Could not save the refreshed sign-in. Try again."); }
            if (!committed) throw new AuthError(KIND_SIGN_IN, SIGN_IN_AGAIN);
            return next;
        }
        if ("rejected".equals(result.errorKind)) {
            try { store.rejectLoginCredential(providerId, credential.raw); }
            catch (RuntimeException e) { throw new AuthError(KIND_RETRY, "Could not clear the rejected sign-in. Try again."); }
            throw new AuthError(KIND_SIGN_IN, SIGN_IN_AGAIN);
        }
        String message = AuthCredential.redact(result.errorMessage, credential.secretValues());
        if (message.isEmpty() || "fetch failed".equalsIgnoreCase(message.trim()))
            message = "Could not refresh sign-in. Check the connection and try again.";
        throw new AuthError(KIND_RETRY, message);
    }

    String accessToken(String providerId) throws AuthError {
        synchronized (lockFor(providerId)) {
            return freshCredential(providerId).accessToken();
        }
    }

    // The app answers a session's token request only for that session's own provider;
    // the requested id is ignored. Only the access token is returned, never the refresh
    // token or extra credential fields.
    String sessionToken(String sessionProviderId, String requestedProviderId) throws AuthError {
        return accessToken(sessionProviderId);
    }

    // Model-list process input: access token plus whitelisted non-secret account metadata.
    String catalogPayload(String providerId) throws AuthError {
        synchronized (lockFor(providerId)) {
            return freshCredential(providerId).catalogJson();
        }
    }

    Store.LoginSnapshot beginLogin(String providerId) {
        return store.loginSnapshot(providerId);
    }

    boolean commitLogin(String providerId, String engineId, String name,
            Store.LoginSnapshot expected, String credentialJson) {
        try {
            return store.commitLoginCredential(providerId, engineId, name, expected, credentialJson);
        } catch (Exception e) {
            return false;
        }
    }

    void signOut(String providerId) {
        store.signOutProvider(providerId);
    }
}
