package nl.fiechtor.agent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

// Pure-Java rules for launching a profile from another app, a wake command or an app
// shortcut. Internal extras are only honoured when the launch token matches; everyone else
// gets a public launch by profile name whose prompt is only filled in.
final class Launch {
    static final String ACTION_LAUNCH = "nl.fiechtor.agent.action.LAUNCH_PROFILE";
    static final String EXTRA_PROFILE_NAME = "nl.fiechtor.agent.PROFILE_NAME";
    static final String EXTRA_PROMPT = "nl.fiechtor.agent.PROMPT";
    static final String EXTRA_PROFILE_ID = "nl.fiechtor.agent.PROFILE_ID";
    static final String EXTRA_SESSION_PATH = "nl.fiechtor.agent.SESSION_PATH";
    static final String EXTRA_TOKEN = "nl.fiechtor.agent.LAUNCH_TOKEN";
    static final String EXTRA_INTERNAL_WAKE = "nl.fiechtor.agent.INTERNAL_WAKE";
    static final String EXTRA_WAKE_SPEAKER = "nl.fiechtor.agent.WAKE_SPEAKER";
    static final String EXTRA_WAKE_LOCKED_AT_DETECTION = "nl.fiechtor.agent.WAKE_LOCKED_AT_DETECTION";
    static final String WAKE_SPEAKER_MATCH = "match", WAKE_SPEAKER_NOT_TRAINED = "not_trained", WAKE_SPEAKER_MISMATCH = "mismatch";
    static final String EXTRA_INTERNAL_SHORTCUT = "nl.fiechtor.agent.INTERNAL_SHORTCUT";
    static final String EXTRA_MODE = "nl.fiechtor.agent.MODE";
    static final String PROVIDER_AUTHORITY = "nl.fiechtor.agent.profiles";
    static final String COLUMN_NAME = "name";

    enum Source { NONE, PUBLIC, WAKE, SHORTCUT, NOTIFICATION }

    static final class Request {
        final Source source;
        final String profileName, profileId, sessionPath, prompt, mode;

        Request(Source source, String profileName, String prompt, String profileId, String sessionPath) {
            this(source, profileName, prompt, profileId, sessionPath, null);
        }

        Request(Source source, String profileName, String prompt, String profileId, String sessionPath, String mode) {
            this.source = source == null ? Source.NONE : source;
            this.profileName = profileName;
            this.prompt = prompt;
            this.profileId = profileId;
            this.sessionPath = sessionPath;
            this.mode = Voice.normalizeModeOrNull(mode);
        }

        static Request none() { return new Request(Source.NONE, null, null, null, null, null); }
    }

    // FIFO of launches received while locked or behind a prompt waiting for its engine.
    // Keeps all entries instead of overwriting the previous launch.
    static final class Pending<T> {
        private final ArrayList<T> items = new ArrayList<>();

        void add(T item) { if (item != null) items.add(item); }
        T poll() { return items.isEmpty() ? null : items.remove(0); }
        int size() { return items.size(); }
        boolean isEmpty() { return items.isEmpty(); }
        List<T> snapshot() { return new ArrayList<>(items); }
        void clear() { items.clear(); }
    }

    private Launch() {}

    // A task restored from Recents/history or after its original launch was already handled
    // must not replay that launch's extras.
    static boolean replayBlocked(boolean launchedFromHistory, boolean savedStateProcessed) {
        return launchedFromHistory || savedStateProcessed;
    }

    // The token is the only thing that can make internal extras trusted. A public launch action
    // stays public when the token is missing or wrong, even if internal flags were supplied.
    static Source classify(boolean tokenPresent, boolean tokenOk, boolean internalWake,
            boolean internalShortcut, boolean launchAction) {
        if (tokenPresent && tokenOk) {
            if (internalWake) return Source.WAKE;
            if (internalShortcut) return Source.SHORTCUT;
            return Source.NOTIFICATION;
        }
        if (launchAction) return Source.PUBLIC;
        return Source.NONE;
    }

    static Request request(Source source, String rawName, String rawPrompt, String rawId, String rawPath) {
        return request(source, rawName, rawPrompt, rawId, rawPath, null);
    }

    static Request request(Source source, String rawName, String rawPrompt, String rawId, String rawPath, String rawMode) {
        if (source == null || source == Source.NONE) return Request.none();
        String name = optionalText(rawName);
        String prompt = promptText(rawPrompt);
        String id = optionalText(rawId);
        String path = optionalText(rawPath);
        if (source == Source.PUBLIC) {
            id = null;
            path = null;
        } else if (source != Source.NOTIFICATION) {
            path = null;
        }
        return new Request(source, name, prompt, id, path, rawMode);
    }

    static String normalizeMode(String raw) {
        return Voice.normalizeModeOrNull(raw);
    }

    private static String optionalText(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    // Preserve the message itself; only blank prompts count as absent.
    private static String promptText(String value) {
        if (value == null || value.trim().isEmpty()) return null;
        return value;
    }

    // A trusted request carrying a profile id must resolve that id and never fall back to a
    // different profile with a matching name. Public launches resolve by name only.
    static Store.Profile resolve(Store store, Request request) {
        if (store == null || request == null || request.source == Source.NONE) return null;
        if (request.source != Source.PUBLIC && request.profileId != null)
            return store.findProfile(request.profileId);
        if (request.profileName != null) return store.findProfileByName(request.profileName);
        return null;
    }

    static boolean opensNewWhenBusy(Source source, boolean lastSessionActive) {
        return source == Source.WAKE && lastSessionActive;
    }

    enum Delivery { WAIT, SEND, FILL }

    // A wake prompt waits until the engine is ready and the session's history is in, because
    // history that arrives during a reply is not shown. A session that failed to start keeps the
    // prompt in the message box.
    static Delivery delivery(boolean closed, boolean starting, boolean ready, boolean historyLoaded) {
        if (closed || (!starting && !ready)) return Delivery.FILL;
        return ready && historyLoaded ? Delivery.SEND : Delivery.WAIT;
    }

    // Intake for a launch arriving while locked or during activity restore. A wake intent is
    // never parked in the pending queue or saved instance state: it is processed at once (which
    // takes the restricted or launch-flow path); history/replays are refused.
    enum Intake { PROCESS, QUEUE, REFUSE }

    static Intake intake(Source source, boolean locked, boolean fromHistory) {
        if (source == null || source == Source.NONE || fromHistory) return Intake.REFUSE;
        if (source == Source.WAKE) return Intake.PROCESS;
        return locked ? Intake.QUEUE : Intake.PROCESS;
    }

    // A wake prompt parked while its engine starts is re-checked at delivery. If locked now or
    // locked at detection it takes the restricted path; it never falls back to routeSpoken/submitPrompt.
    enum WakeDelivery { WAIT, RESTRICTED, SEND, FILL }

    static WakeDelivery wakeDelivery(boolean closed, boolean starting, boolean ready, boolean historyLoaded,
            boolean restricted) {
        if (!closed && (starting || ready) && !(ready && historyLoaded)) return WakeDelivery.WAIT;
        if (restricted) return WakeDelivery.RESTRICTED;
        return closed || (!starting && !ready) ? WakeDelivery.FILL : WakeDelivery.SEND;
    }

    // A pending wake prompt is restricted if its guard was restricted/latching or the phone
    // is locked now; a missing guard fails closed. An unlocked pending wake stays unrestricted.
    static boolean pendingWakeRestricted(WakeGuard.Session guard, boolean lockedNow) {
        return guard == null || lockedNow || guard.restricted();
    }

    static WakeGuard.Speaker wakeSpeaker(String raw) {
        if (WAKE_SPEAKER_MATCH.equals(raw)) return WakeGuard.Speaker.MATCH;
        if (WAKE_SPEAKER_NOT_TRAINED.equals(raw)) return WakeGuard.Speaker.NOT_TRAINED;
        return WakeGuard.Speaker.MISMATCH;
    }

    static boolean wakeLockedAtDetection(boolean raw, boolean lockedAtReceipt) {
        return raw || lockedAtReceipt;
    }

    static boolean usesExplicitSession(Request request) {
        return request != null && request.source == Source.NOTIFICATION && request.sessionPath != null;
    }

    static boolean sendsPrompt(Request request) {
        return request != null && request.source == Source.WAKE && request.prompt != null;
    }

    static boolean fillsPrompt(Request request) {
        return request != null && request.source != Source.NONE && request.source != Source.WAKE
            && request.prompt != null;
    }

    static boolean isBringForward(Request request) {
        return request != null && request.source == Source.NOTIFICATION
            && request.profileId == null && request.sessionPath == null;
    }

    static boolean tokenMatches(String expected, String candidate) {
        if (expected == null || expected.isEmpty() || candidate == null) return false;
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), candidate.getBytes(StandardCharsets.UTF_8));
    }

    // Reads profile names straight from the stored record keys without decrypting any provider keys.
    static List<String> profileNames(Store.Bytes bytes) {
        ArrayList<String> names = new ArrayList<>();
        if (bytes == null) return names;
        String ids = bytes.get("profile_ids", "");
        if (ids == null || ids.isEmpty()) return names;
        for (String id : ids.split(",")) {
            if (id.isEmpty()) continue;
            String name = bytes.get("profile." + id + ".name", "Profile");
            if (name == null || name.trim().isEmpty()) name = "Profile";
            names.add(name);
        }
        return names;
    }

    static String shortcutId(String profileId) {
        return "profile:" + (profileId == null ? "" : profileId);
    }

    static int limit(int count, int max) {
        if (count <= 0 || max <= 0) return 0;
        return Math.min(count, max);
    }

    static List<Store.Profile> shortcutProfiles(List<Store.Profile> profiles, int max) {
        ArrayList<Store.Profile> out = new ArrayList<>();
        if (profiles == null) return out;
        int count = limit(profiles.size(), max);
        for (int i = 0; i < count; i++) out.add(profiles.get(i));
        return out;
    }
}
