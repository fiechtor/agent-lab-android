package nl.fiechtor.agent;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

// Pure policy for a wake word command: phone lock restriction, speaker policy, exact
// grants and saved rules, refusal wording and feedback. Android glue only asks whether the
// phone is locked, starts the restricted route and plays what WakeGuard decides.
final class WakeGuard {
    enum Speaker { NOT_TRAINED, MATCH, MISMATCH }
    enum SpeakerPolicy { UNRESTRICTED, ALLOWED, ALLOWED_WITH_WARNING, REFUSED }
    enum Kind { UNRESTRICTED, PROCEED, REFUSED }
    enum GrantState { ALLOWED, NEEDS_CONFIRMATION, NOT_GRANTED }

    interface LockCheck { boolean isLockedNow(); }

    // Incremented by ACTION_SCREEN_OFF while the process is alive. A session created before
    // the event stays restricted even when the phone is unlocked again before its next check.
    private static final AtomicLong SCREEN_OFF_EPOCH = new AtomicLong();

    static void onScreenOff() { SCREEN_OFF_EPOCH.incrementAndGet(); }

    static final String TRAINING_WARNING = "Voice training is advised for wake commands while the phone is locked.";
    static final String SPEAKER_REFUSAL = "Wake command refused: this voice does not match the enrolled speaker.";
    static final String UNLOCK_MESSAGE = "To run this command, unlock your phone to confirm it.";
    static final String NOT_GRANTED_MESSAGE = "That command was not run: this profile is not granted a tool it needs.";
    static final String UNROUTED_MESSAGE = "That command was not run: only routed home commands run while the phone is locked.";
    static final String ROUTING_FAILED_MESSAGE = "That command was not run: it could not be routed while the phone is locked.";
    static final String ENGINE_MESSAGE = "That command was not run: the agent is not ready while the phone is locked.";
    static final String PROFILE_MESSAGE = "That command was not run: this profile is no longer available.";
    static final String STOPPED_MESSAGE = "That command was stopped before it ran.";
    static final String BUSY_MESSAGE = "That command was not run: another wake command is still in progress.";
    // A restricted command waits at most this long for its engine to become ready.
    static final long RESTRICTED_START_DEADLINE_MS = 15000L;

    // Every reason SessionRuntime may hand to the LLM on an unrestricted route. While restricted
    // none of them may reach the LLM, enter a session or be journaled.
    static final String[] FALLBACK_REASONS = {
        "engine_not_ready", "profile_missing", "home_assistant_server_missing",
        "home_assistant_server_key_error", "home_assistant_server_not_selected", "routing_disabled",
        "decision_provider_unavailable", "decision_model_unset", "extraction_provider_unavailable",
        "routing_deadline", "live_context_unavailable", "live_context_not_sent", "live_context_timed_out",
        "live_context_failed", "live_context_error", "live_context_unreadable",
        "decision_model_timed_out", "decision_model_failed", "extraction_model_timed_out",
        "extraction_model_failed", "router_handed_to_llm", "router_no_action",
        "router_error_RuntimeException", "router_error_Exception", "tools_not_granted"
    };
    private static final HashSet<String> KNOWN_REASONS = new HashSet<>(Arrays.asList(FALLBACK_REASONS));

    private WakeGuard() {}

    static final class Facts {
        final boolean phoneLockedAtDetection;
        final Speaker speaker;
        final LockCheck lock;
        Facts(boolean phoneLockedAtDetection, Speaker speaker, LockCheck lock) {
            this.phoneLockedAtDetection = phoneLockedAtDetection;
            this.speaker = speaker;
            this.lock = lock;
        }
    }

    // One command's sticky restriction. Once restricted, unlocking later does not lift it.
    static final class Session {
        private volatile boolean restricted;
        private final Speaker speaker;
        private final LockCheck lock;
        private final long createdEpoch;
        Session(boolean restricted, Speaker speaker, LockCheck lock) {
            this(restricted, speaker, lock, SCREEN_OFF_EPOCH.get());
        }
        Session(boolean restricted, Speaker speaker, LockCheck lock, long createdEpoch) {
            this.restricted = restricted; this.speaker = speaker; this.lock = lock;
            this.createdEpoch = createdEpoch;
        }
        private boolean lockedNow() {
            if (lock == null) return true;
            try { return lock.isLockedNow(); }
            catch (RuntimeException e) { return true; }
        }
        private boolean screenOffSinceCreation() { return SCREEN_OFF_EPOCH.get() != createdEpoch; }
        void latch() { restricted = true; }
        // Re-reads the lock state and the screen-off event latch; true stays true once set.
        boolean refresh() {
            if (!restricted && (screenOffSinceCreation() || lockedNow())) restricted = true;
            return restricted;
        }
        boolean restricted() { return refresh(); }
        // Called right before each call is sent, so a phone locked in between is restricted.
        boolean beforeCall() { return refresh(); }
        Speaker speaker() { return speaker; }
    }

    static final class Start {
        final Session session;
        final boolean restricted;
        final SpeakerPolicy speakerPolicy;
        Start(Session session, boolean restricted, SpeakerPolicy speakerPolicy) {
            this.session = session; this.restricted = restricted; this.speakerPolicy = speakerPolicy;
        }
        // True when the caller should use the existing launch flow instead of this restricted path.
        boolean unrestricted() { return !restricted; }
        boolean usesLaunchFlow() { return !restricted; }
        boolean restricted() { return restricted; }
        boolean refused() { return speakerPolicy == SpeakerPolicy.REFUSED; }
        boolean needsTrainingWarning() { return speakerPolicy == SpeakerPolicy.ALLOWED_WITH_WARNING; }
        Session session() { return session; }
    }

    static Start begin(Facts facts) {
        Speaker speaker = facts == null ? Speaker.MISMATCH : facts.speaker;
        boolean lockedDetection = facts != null && facts.phoneLockedAtDetection;
        LockCheck lock = facts == null ? null : facts.lock;
        long epoch = SCREEN_OFF_EPOCH.get();
        boolean lockedNow;
        if (lock == null) lockedNow = true;
        else try { lockedNow = lock.isLockedNow(); } catch (RuntimeException e) { lockedNow = true; }
        boolean restricted = lockedDetection || lockedNow || SCREEN_OFF_EPOCH.get() != epoch;
        Session session = new Session(restricted, speaker, lock, epoch);
        return new Start(session, restricted, speakerPolicy(session, speaker));
    }

    static SpeakerPolicy speakerPolicy(Session session, Speaker speaker) {
        if (session == null || !session.restricted()) return SpeakerPolicy.UNRESTRICTED;
        if (speaker == Speaker.MATCH) return SpeakerPolicy.ALLOWED;
        if (speaker == Speaker.NOT_TRAINED) return SpeakerPolicy.ALLOWED_WITH_WARNING;
        return SpeakerPolicy.REFUSED;
    }

    static SpeakerPolicy speakerPolicy(Session session) {
        return speakerPolicy(session, session == null ? null : session.speaker());
    }

    static boolean hasTrainingWarning(Session session) {
        return speakerPolicy(session) == SpeakerPolicy.ALLOWED_WITH_WARNING;
    }

    // Owner decision: a wake command run while restricted is never saved in a session.
    static boolean records(Session session) {
        return session == null || !session.restricted();
    }

    // The phone can lock at any moment before a wake command ends, so its title, journal record
    // and session link are written only once it has ended unrestricted. A crash before that
    // leaves no record of the command.
    static boolean recordsAtEnd(Session session) { return session != null; }

    // The earlier routed command is context for a follow-up like "turn it off", but earlier
    // content never reaches a restricted command.
    static String previousCommand(Session session, String previous) {
        return records(session) ? previous : null;
    }

    static final class Decision {
        final Kind kind;
        final String code, message, diagnostic;
        final boolean runs, allowsLlm, recordsHistory, recordsJournal, usesConfirmation, warning;
        Decision(Kind kind, String code, String message, boolean runs, boolean allowsLlm,
                boolean recordsHistory, boolean recordsJournal, boolean usesConfirmation, boolean warning) {
            this.kind = kind; this.code = code; this.message = message;
            this.diagnostic = kind == Kind.REFUSED ? "Restricted wake command declined: " + code : "";
            this.runs = runs; this.allowsLlm = allowsLlm;
            this.recordsHistory = recordsHistory; this.recordsJournal = recordsJournal;
            this.usesConfirmation = usesConfirmation; this.warning = warning;
        }
        boolean unrestricted() { return kind == Kind.UNRESTRICTED; }
        boolean refused() { return kind == Kind.REFUSED; }
        boolean proceed() { return kind == Kind.PROCEED; }
    }

    private static Decision refused(Session session, String code, String message) {
        return new Decision(Kind.REFUSED, code, message, false, false, false, false, false,
            hasTrainingWarning(session));
    }

    static Decision speakerMismatch(Session session) {
        return refused(session, "speaker_mismatch", SPEAKER_REFUSAL);
    }

    static Decision stopped(Session session) {
        return refused(session, "stopped", STOPPED_MESSAGE);
    }

    static Decision busy(Session session) {
        return refused(session, "busy", BUSY_MESSAGE);
    }

    // At most one restricted command may own a restricted runtime at a time.
    static boolean canStartRestricted(boolean otherRestrictedActive) {
        return !otherRestrictedActive;
    }

    // A restricted command whose engine never becomes ready is refused at its deadline.
    static boolean restrictedDeadlineExpired(boolean hasRestrictedWork, boolean ready) {
        return hasRestrictedWork && !ready;
    }

    static Decision profileMissing(Session session) {
        return refused(session, "profile_missing", PROFILE_MESSAGE);
    }

    static Decision unrouted(Session session) {
        return refused(session, "unrouted", UNROUTED_MESSAGE);
    }

    private static String safeCode(String reason) {
        if (reason == null) return "unknown";
        if (reason.startsWith("router_error_")) {
            String suffix = reason.substring("router_error_".length());
            return suffix.matches("[A-Za-z0-9_]{1,40}") ? reason : "router_error";
        }
        return KNOWN_REASONS.contains(reason) ? reason : "unrouted";
    }

    // On an unrestricted route the existing LLM fallback stays as it is. While restricted every
    // reason is refused: no LLM, no session history, no journal, no confirmation.
    static Decision fallback(Session session, String reason) {
        if (session == null || !session.restricted()) {
            return new Decision(Kind.UNRESTRICTED, "unrestricted", "", false, true, false, false, false, false);
        }
        String code = safeCode(reason);
        String message;
        if ("engine_not_ready".equals(code)) message = ENGINE_MESSAGE;
        else if ("profile_missing".equals(code)) message = PROFILE_MESSAGE;
        else if ("routing_disabled".equals(code) || "router_handed_to_llm".equals(code)
                || "router_no_action".equals(code)) message = UNROUTED_MESSAGE;
        else if ("tools_not_granted".equals(code)) message = NOT_GRANTED_MESSAGE;
        else message = ROUTING_FAILED_MESSAGE;
        return refused(session, code, message);
    }

    static String diagnostic(Decision decision) {
        if (decision == null) return "Restricted wake command declined: unknown";
        if (decision.kind != Kind.REFUSED) return "";
        return decision.diagnostic;
    }

    static final class GrantCheck {
        final GrantState state;
        final String message;
        GrantCheck(GrantState state, String message) { this.state = state; this.message = message; }
        boolean allowed() { return state == GrantState.ALLOWED; }
    }

    // Only an Allow grant or a saved rule that matches these exact arguments lets a call run
    // without confirmation. No session approval or confirmation is consulted.
    static GrantCheck checkGrant(Store.Profile profile, String engineTool, Map<String,String> canonical) {
        if (profile == null) return new GrantCheck(GrantState.NOT_GRANTED, PROFILE_MESSAGE);
        if (engineTool == null || engineTool.isEmpty())
            return new GrantCheck(GrantState.NOT_GRANTED, NOT_GRANTED_MESSAGE);
        Grants.Decision decision = Grants.check(profile, engineTool,
            canonical == null ? Collections.<String,String>emptyMap() : canonical, null);
        if (Grants.ALLOW.equals(decision.action)) return new GrantCheck(GrantState.ALLOWED, "");
        if (Grants.ASK.equals(decision.action))
            return new GrantCheck(GrantState.NEEDS_CONFIRMATION, UNLOCK_MESSAGE);
        return new GrantCheck(GrantState.NOT_GRANTED, NOT_GRANTED_MESSAGE);
    }

    static final class Plan {
        final List<Routing.Prepared> prepared;
        final Decision refusal;
        Plan(List<Routing.Prepared> prepared, Decision refusal) {
            this.prepared = prepared == null ? Collections.<Routing.Prepared>emptyList() : prepared;
            this.refusal = refusal;
        }
        boolean allowed() { return refusal == null; }
        List<Routing.Prepared> prepared() { return prepared; }
        Decision refusal() { return refusal; }
    }

    private static Plan refusePlan(Session session, String code, String message) {
        return new Plan(Collections.<Routing.Prepared>emptyList(), refused(session, code, message));
    }

    // All-or-nothing check of one restricted routed command: every call, and every later undo
    // of a duration command, must be allowed without confirmation by Allow or a saved rule.
    static Plan plan(Session session, Store.Profile profile, McpServers.Server server, List<Router.Call> calls) {
        if (session != null && session.restricted() && speakerPolicy(session) == SpeakerPolicy.REFUSED)
            return refusePlan(session, "speaker_mismatch", SPEAKER_REFUSAL);
        if (profile == null) return refusePlan(session, "profile_missing", PROFILE_MESSAGE);
        if (server == null) return refusePlan(session, "home_assistant_server_missing", ROUTING_FAILED_MESSAGE);
        if (calls == null || calls.isEmpty()) return refusePlan(session, "unrouted", UNROUTED_MESSAGE);
        Map<String,String> names = McpServers.engineNames(server);
        ArrayList<Routing.Prepared> out = new ArrayList<>();
        for (Router.Call call : calls) {
            if (call == null || call.tool == null)
                return refusePlan(session, "unrouted", UNROUTED_MESSAGE);
            String engine = names.get(call.tool);
            if (engine == null) return refusePlan(session, "not_granted", NOT_GRANTED_MESSAGE);
            LinkedHashMap<String,String> canonical = Grants.canonicalArgs(call.args);
            LinkedHashMap<String,String> display = new LinkedHashMap<>();
            for (Map.Entry<String,String> e : canonical.entrySet())
                display.put(e.getKey(), Grants.display(e.getValue()));
            GrantCheck grant = checkGrant(profile, engine, canonical);
            if (!grant.allowed()) {
                return refusePlan(session,
                    grant.state == GrantState.NEEDS_CONFIRMATION ? "needs_confirmation" : "not_granted",
                    grant.message);
            }
            out.add(new Routing.Prepared(call, engine, canonical, display));
        }
        for (Routing.Prepared p : out) {
            if (p.call.forSeconds <= 0) continue;
            Routing.Prepared inverse = Routing.inverse(profile, server, p);
            if (inverse == null) return refusePlan(session, "not_granted", NOT_GRANTED_MESSAGE);
            GrantCheck grant = checkGrant(profile, inverse.engineTool, inverse.canonical);
            if (!grant.allowed()) {
                return refusePlan(session,
                    grant.state == GrantState.NEEDS_CONFIRMATION ? "needs_confirmation" : "not_granted",
                    grant.message);
            }
        }
        return new Plan(Collections.unmodifiableList(out), null);
    }

    // Only an entry scheduled by a restricted wake command stays restricted at fire time; a
    // command the unlocked owner confirmed still runs if the phone happens to be locked later.
    static boolean timedRestricted(TimedCommands.Entry entry) {
        return entry != null && entry.restricted;
    }

    // A timed or later undo call from a restricted command is checked again when it is sent.
    static String timedGrantError(Store.Profile profile, String engineTool, Map<String,Object> args,
            boolean restricted, boolean askConfirmed) {
        if (!restricted) return TimedCommands.checkGrant(profile, engineTool, askConfirmed);
        if (profile == null) return "the profile no longer exists.";
        GrantCheck grant = checkGrant(profile, engineTool, Grants.canonicalArgs(args));
        if (grant.state == GrantState.ALLOWED) return null;
        if (grant.state == GrantState.NEEDS_CONFIRMATION)
            return "the " + engineTool + " tool needs confirmation. " + UNLOCK_MESSAGE;
        return "this profile is not granted the " + engineTool + " tool.";
    }

    static final class Feedback {
        final boolean speak, chime, notify, warning;
        final String speech, notificationTitle, notificationText;
        Feedback(boolean speak, boolean chime, boolean notify, boolean warning,
                String speech, String notificationTitle, String notificationText) {
            this.speak = speak; this.chime = chime; this.notify = notify; this.warning = warning;
            this.speech = speech == null ? "" : speech;
            this.notificationTitle = notificationTitle == null ? "" : notificationTitle;
            this.notificationText = notificationText == null ? "" : notificationText;
        }
    }

    // Spoken result (Speak), chime (Chime) or a notification only (Silence) per the profile's
    // routed-result setting. A not-trained speaker warning is always spoken and notified.
    static Feedback feedback(Store.Profile profile, String message, boolean trainingWarning) {
        String text = message == null ? "" : message.trim();
        String mode = profile == null ? Store.ROUTE_SPEAK : Store.normalizeRouteVoice(profile.routeVoice);
        boolean speak = false, chime = false, notify = false;
        StringBuilder speech = new StringBuilder();
        StringBuilder notice = new StringBuilder();
        if (!text.isEmpty()) {
            if (Store.ROUTE_CHIME.equals(mode)) chime = true;
            else if (Store.ROUTE_SILENCE.equals(mode)) { notify = true; notice.append(text); }
            else { speak = true; speech.append(text); }
        }
        if (trainingWarning) {
            if (!Store.ROUTE_SILENCE.equals(mode)) speak = true;
            if (speak) {
                if (speech.length() > 0) speech.append(' ');
                speech.append(TRAINING_WARNING);
            }
            notify = true;
            if (notice.length() > 0) notice.append(' ');
            notice.append(TRAINING_WARNING);
        }
        return new Feedback(speak, chime, notify, trainingWarning,
            speech.toString(), notify ? "Wake command" : "", notice.toString());
    }

    static Feedback feedback(Store.Profile profile, Decision decision) {
        return feedback(profile, decision == null ? "" : decision.message, decision != null && decision.warning);
    }
}
