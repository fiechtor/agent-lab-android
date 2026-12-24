package nl.fiechtor.agent;

import java.util.*;

// Pure-Java wait for Android access that a call is missing. Android shows one request at a time,
// so callers queue. A call fails, naming the access, when the app is not on screen, the owner does
// not grant it, or nobody answers in time. All calls are made on the main thread.
final class AccessWait {
    interface Host {
        boolean granted(String access);
        boolean visible();
        // Shows Android's dialog or settings screen and later calls answered(). False: it cannot.
        boolean request(String access);
        String label(String access);
        // A fix for a refusal, or "" when there is none (e.g. Allow restricted settings).
        String hint(String access);
        long nowMs();
    }
    // error is null once everything is granted.
    interface Done { void done(String error); }

    private static final class Waiter {
        final Object owner; final List<String> access; final long deadline; final Done done;
        Waiter(Object owner, List<String> access, long deadline, Done done) {
            this.owner = owner; this.access = access; this.deadline = deadline; this.done = done;
        }
    }

    private final Host host;
    private final ArrayList<Waiter> waiters = new ArrayList<>();
    private String asking;

    AccessWait(Host host) { this.host = host; }

    void need(Object owner, List<String> access, int timeoutSeconds, Done done) {
        String missing = missing(access);
        if (missing == null) { done.done(null); return; }
        // Behind a request that is already up (a settings screen), the app is off screen by itself.
        if (asking == null && !host.visible()) {
            done.done(error(missing, "Agent Lab was not on screen to ask for it."));
            return;
        }
        waiters.add(new Waiter(owner, access, host.nowMs() + timeoutSeconds * 1000L, done));
        if (asking == null) ask(missing);
    }

    // The dialog or settings screen closed, whatever the owner chose.
    void answered() {
        if (asking == null) return;
        String was = asking;
        asking = null;
        ArrayList<Waiter> granted = new ArrayList<>(), refused = new ArrayList<>();
        boolean got = host.granted(was);
        for (Waiter w : waiters) {
            if (!got && w.access.contains(was)) refused.add(w);
            else if (missing(w.access) == null) granted.add(w);
        }
        waiters.removeAll(granted);
        waiters.removeAll(refused);
        if (!waiters.isEmpty()) ask(missing(waiters.get(0).access));
        for (Waiter w : granted) w.done.done(null);
        String hint = host.hint(was);
        String why = "It was not granted." + (hint == null || hint.isEmpty() ? "" : " " + hint);
        for (Waiter w : refused) w.done.done(error(was, why));
    }

    void tick() {
        ArrayList<Waiter> late = new ArrayList<>();
        for (Waiter w : waiters) if (host.nowMs() >= w.deadline) late.add(w);
        if (late.isEmpty()) return;
        waiters.removeAll(late);
        // Keep asking: the dialog is still on screen, so the next call must not start a second one.
        for (Waiter w : late) {
            String missing = missing(w.access);
            w.done.done(missing == null ? null : error(missing, "Nobody answered the request in time."));
        }
    }

    void cancel(Object owner) {
        ArrayList<Waiter> gone = new ArrayList<>();
        for (Waiter w : waiters) if (w.owner == owner) gone.add(w);
        waiters.removeAll(gone);
        for (Waiter w : gone) w.done.done("The call was stopped.");
    }

    // The activity that could show the request is gone, so no answer will come.
    void reset() {
        asking = null;
        ArrayList<Waiter> gone = new ArrayList<>(waiters);
        waiters.clear();
        for (Waiter w : gone) {
            String missing = missing(w.access);
            w.done.done(missing == null ? null : error(missing, "Agent Lab was not on screen to ask for it."));
        }
    }

    private String missing(List<String> access) {
        for (String a : access) if (!host.granted(a)) return a;
        return null;
    }

    private void ask(String access) {
        asking = access;
        if (host.request(access)) return;
        asking = null;
        ArrayList<Waiter> failed = new ArrayList<>();
        for (Waiter w : waiters) if (w.access.contains(access)) failed.add(w);
        waiters.removeAll(failed);
        if (!waiters.isEmpty()) ask(missing(waiters.get(0).access));
        for (Waiter w : failed) w.done.done(error(access, "Agent Lab could not ask for it."));
    }

    private String error(String access, String why) {
        return "The Android permission \"" + host.label(access) + "\" is missing, so the call failed. " + why;
    }
}
