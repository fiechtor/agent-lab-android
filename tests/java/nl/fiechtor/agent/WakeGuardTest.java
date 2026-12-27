package nl.fiechtor.agent;

import java.util.*;

public class WakeGuardTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    static Map<String,Object> map(Object... pairs) {
        LinkedHashMap<String,Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }

    static McpServers.Server server() {
        McpServers.Server s = new McpServers.Server("s1", "home_assistant", "https://ha/mcp");
        s.tools.addAll(Arrays.asList(
            new McpServers.Tool("intent__HassTurnOn", "On"),
            new McpServers.Tool("intent__HassTurnOff", "Off"),
            new McpServers.Tool("light__HassLightSet", "Light"),
            new McpServers.Tool("homeassistant__GetLiveContext", "Context")));
        return s;
    }

    static Store.Profile profile() {
        Store.Profile p = new Store.Profile("p", "P", "", "prov", "m", "off");
        p.grants.put("mcp__home_assistant__intent__HassTurnOn", Store.GRANT_ALLOW);
        p.grants.put("mcp__home_assistant__intent__HassTurnOff", Store.GRANT_ALLOW);
        p.grants.put("mcp__home_assistant__light__HassLightSet", Store.GRANT_ASK);
        return p;
    }

    static Router.Call on() {
        return new Router.Call(Routing.TURN_ON, map("name", "Kitchen light", "domain", Arrays.asList("light")), 0, null);
    }
    static Router.Call off() {
        return new Router.Call(Routing.TURN_OFF, map("name", "Kitchen light", "domain", Arrays.asList("light")), 0, null);
    }
    static Router.Call lightSet() {
        return new Router.Call(Routing.LIGHT_SET, map("name", "Kitchen light", "brightness", 40), 0, null);
    }

    static WakeGuard.Session restricted(WakeGuard.Speaker speaker) {
        WakeGuard.Start start = WakeGuard.begin(new WakeGuard.Facts(false, speaker, () -> true));
        check(start.restricted(), "guard starts restricted");
        return start.session;
    }

    static void lockStates() {
        boolean[] locked = {false};
        WakeGuard.Start unlocked = WakeGuard.begin(new WakeGuard.Facts(false, WakeGuard.Speaker.MATCH, () -> locked[0]));
        check(!unlocked.restricted(), "unlocked at detection and at decision is unrestricted");
        check(unlocked.unrestricted() && unlocked.usesLaunchFlow(), "unrestricted uses the existing launch flow");
        check(WakeGuard.speakerPolicy(unlocked.session()) == WakeGuard.SpeakerPolicy.UNRESTRICTED, "unrestricted speaker policy");
        check(WakeGuard.fallback(unlocked.session(), "router_no_action").allowsLlm, "unrestricted fallback reaches the LLM");

        WakeGuard.Start lockedDetection = WakeGuard.begin(new WakeGuard.Facts(true, WakeGuard.Speaker.MATCH, () -> false));
        check(lockedDetection.restricted(), "locked at detection is restricted even if unlocked now");

        WakeGuard.Start lockedNow = WakeGuard.begin(new WakeGuard.Facts(false, WakeGuard.Speaker.MATCH, () -> true));
        check(lockedNow.restricted(), "locked at the moment of decision is restricted");

        WakeGuard.Start thrown = WakeGuard.begin(new WakeGuard.Facts(false, WakeGuard.Speaker.MATCH, () -> { throw new RuntimeException("no keyguard"); }));
        check(thrown.restricted(), "a failing lock check fails closed");
        WakeGuard.Start absent = WakeGuard.begin(new WakeGuard.Facts(false, WakeGuard.Speaker.MATCH, null));
        check(absent.restricted(), "a missing lock check fails closed");
        WakeGuard.Start noFacts = WakeGuard.begin(null);
        check(noFacts.restricted() && noFacts.refused(), "missing facts fail closed and refuse");

        WakeGuard.Session sticky = lockedNow.session();
        WakeGuard.Facts unlock = null;
        boolean[] nowLocked = {false};
        WakeGuard.Start later = WakeGuard.begin(new WakeGuard.Facts(false, WakeGuard.Speaker.MATCH, () -> nowLocked[0]));
        WakeGuard.Session session = later.session();
        check(!session.restricted(), "starts unrestricted");
        nowLocked[0] = true;
        check(session.restricted(), "locking after detection restricts before the call");
        check(session.beforeCall(), "pre-call re-check sees the lock");
        nowLocked[0] = false;
        check(session.restricted(), "once restricted, unlocking later stays restricted");
        check(session.beforeCall(), "sticky restriction survives pre-call re-check");
        check(sticky.restricted(), "restricted guard stays restricted when lock check later false");
    }

    static void speakers() {
        WakeGuard.Session match = restricted(WakeGuard.Speaker.MATCH);
        equal(WakeGuard.SpeakerPolicy.ALLOWED, WakeGuard.speakerPolicy(match), "matching speaker allowed");
        check(!WakeGuard.hasTrainingWarning(match), "matching speaker has no training warning");

        WakeGuard.Session untrained = restricted(WakeGuard.Speaker.NOT_TRAINED);
        equal(WakeGuard.SpeakerPolicy.ALLOWED_WITH_WARNING, WakeGuard.speakerPolicy(untrained), "untrained speaker runs with warning");
        check(WakeGuard.hasTrainingWarning(untrained), "untrained speaker warns");
        WakeGuard.Decision refusal = WakeGuard.speakerMismatch(untrained);
        check(refusal.warning, "refusal keeps the training warning for an untrained speaker");

        WakeGuard.Session mismatch = restricted(WakeGuard.Speaker.MISMATCH);
        equal(WakeGuard.SpeakerPolicy.REFUSED, WakeGuard.speakerPolicy(mismatch), "mismatching speaker refused");
        WakeGuard.Decision d = WakeGuard.speakerMismatch(mismatch);
        check(d.refused() && !d.runs && !d.allowsLlm && !d.recordsHistory && !d.recordsJournal && !d.usesConfirmation,
            "mismatch refused without running, LLM, history, journal or confirmation");
        check(!d.warning && !d.message.isEmpty(), "mismatch refusal has a short message and no training warning");
        check(WakeGuard.speakerPolicy(restricted(null)) == WakeGuard.SpeakerPolicy.REFUSED, "missing speaker refused");
    }

    static void fallbacks() {
        WakeGuard.Session match = restricted(WakeGuard.Speaker.MATCH);
        WakeGuard.Session untrained = restricted(WakeGuard.Speaker.NOT_TRAINED);
        for (String reason : WakeGuard.FALLBACK_REASONS) {
            WakeGuard.Decision d = WakeGuard.fallback(match, reason);
            check(d.refused(), "restricted fallback refused for " + reason);
            check(!d.allowsLlm, "restricted fallback never reaches the LLM for " + reason);
            check(!d.runs, "restricted fallback runs nothing for " + reason);
            check(!d.recordsHistory, "restricted fallback records no history for " + reason);
            check(!d.recordsJournal, "restricted fallback records no journal for " + reason);
            check(!d.usesConfirmation, "restricted fallback asks no confirmation for " + reason);
            check(d.diagnostic.contains("declined") && d.diagnostic.contains(d.code),
                "diagnostic names the refusal code for " + reason);
            check(d.message != null && !d.message.isEmpty(), "refusal has a short message for " + reason);
            check(!d.warning, "matching speaker refusal has no warning for " + reason);
            check(WakeGuard.fallback(untrained, reason).warning, "untrained speaker refusal keeps warning for " + reason);
        }
        String utterance = "turn on the secret gate";
        WakeGuard.Decision unknown = WakeGuard.fallback(match, utterance);
        check(unknown.refused() && !unknown.allowsLlm && !unknown.recordsHistory && !unknown.recordsJournal,
            "unknown reason fails closed");
        check(!unknown.code.contains("secret") && !unknown.diagnostic.contains("secret")
                && !unknown.message.contains(utterance),
            "unknown reason is sanitized and the utterance never appears");

        equal("tools_not_granted", WakeGuard.fallback(match, "tools_not_granted").code, "known code kept");
        equal("routing_disabled", WakeGuard.fallback(match, "routing_disabled").code, "routing disabled code kept");
        check(WakeGuard.stopped(match).refused() && !WakeGuard.stopped(match).recordsHistory, "stopped restricted command records nothing");
    }

    static void grants() {
        McpServers.Server s = server();
        Store.Profile p = profile();
        WakeGuard.Session session = restricted(WakeGuard.Speaker.MATCH);

        WakeGuard.Plan allowed = WakeGuard.plan(session, p, s, Collections.singletonList(on()));
        check(allowed.allowed(), "Allow grant lets the call run");
        equal(1, allowed.prepared().size(), "one prepared call");
        equal("mcp__home_assistant__intent__HassTurnOn", allowed.prepared().get(0).engineTool, "engine tool prepared");

        WakeGuard.Plan ask = WakeGuard.plan(session, p, s, Collections.singletonList(lightSet()));
        check(!ask.allowed(), "Ask without a rule is refused");
        equal("needs_confirmation", ask.refusal().code, "Ask refusal code");
        check(ask.refusal().message.contains("unlock your phone"), "Ask refusal tells the owner to unlock");
        check(!ask.refusal().allowsLlm && !ask.refusal().runs && !ask.refusal().recordsHistory
                && !ask.refusal().recordsJournal && !ask.refusal().usesConfirmation,
            "Ask refusal does not run, reach the LLM, record or ask");
        check(ask.prepared().isEmpty(), "Ask refusal prepares nothing");
        WakeGuard.Plan askWarning = WakeGuard.plan(restricted(WakeGuard.Speaker.NOT_TRAINED), p, s,
            Collections.singletonList(lightSet()));
        check(!askWarning.allowed() && askWarning.refusal().warning,
            "an untrained speaker refusal keeps the training warning");
        WakeGuard.Plan mismatchPlan = WakeGuard.plan(restricted(WakeGuard.Speaker.MISMATCH), p, s,
            Collections.singletonList(on()));
        check(!mismatchPlan.allowed() && "speaker_mismatch".equals(mismatchPlan.refusal().code),
            "a restricted mismatching speaker is refused before any grant is used");
        WakeGuard.Plan missingSpeakerPlan = WakeGuard.plan(restricted(null), p, s,
            Collections.singletonList(on()));
        check(!missingSpeakerPlan.allowed() && "speaker_mismatch".equals(missingSpeakerPlan.refusal().code),
            "missing speaker is a mismatch when restricted");

        p.grants.remove("mcp__home_assistant__intent__HassTurnOn");
        WakeGuard.Plan off = WakeGuard.plan(session, p, s, Collections.singletonList(on()));
        check(!off.allowed() && "not_granted".equals(off.refusal().code), "ungranted tool refused");
        check(!off.refusal().message.contains("unlock your phone"), "ungranted refusal says not granted");
        check(!off.refusal().allowsLlm && !off.refusal().recordsHistory && !off.refusal().recordsJournal,
            "ungranted refusal records nothing and does not reach the LLM");

        p = profile();
        p.rules.add(new Store.Rule("mcp__home_assistant__light__HassLightSet",
            mapCanon("name", "\"Kitchen light\"", "brightness", "40")));
        WakeGuard.Plan ruleMatch = WakeGuard.plan(session, p, s, Collections.singletonList(lightSet()));
        check(ruleMatch.allowed(), "Ask with a matching saved rule runs without confirmation");
        Router.Call otherBrightness = new Router.Call(Routing.LIGHT_SET, map("name", "Kitchen light", "brightness", 70), 0, null);
        WakeGuard.Plan ruleMiss = WakeGuard.plan(session, p, s, Collections.singletonList(otherBrightness));
        check(!ruleMiss.allowed() && "needs_confirmation".equals(ruleMiss.refusal().code), "rule mismatch still needs confirmation");

        WakeGuard.Plan mixed = WakeGuard.plan(session, p, s, Arrays.asList(on(), otherBrightness));
        check(!mixed.allowed() && mixed.prepared().isEmpty(), "any Ask call refuses the whole command and runs none");

        p = profile();
        Router.Call timedOn = new Router.Call(Routing.TURN_ON, map("name", "Kitchen light"), 60, null);
        WakeGuard.Plan durationAllowed = WakeGuard.plan(session, p, s, Collections.singletonList(timedOn));
        check(durationAllowed.allowed(), "duration allowed when both halves are Allow");
        p.grants.put("mcp__home_assistant__intent__HassTurnOff", Store.GRANT_ASK);
        WakeGuard.Plan durationAsk = WakeGuard.plan(session, p, s, Collections.singletonList(timedOn));
        check(!durationAsk.allowed() && "needs_confirmation".equals(durationAsk.refusal().code),
            "duration refused when the later undo needs confirmation");
        check(durationAsk.refusal().message.contains("unlock your phone"), "duration Ask refusal tells the owner to unlock");
        check(durationAsk.prepared().isEmpty(), "duration Ask refusal prepares nothing");
        p.rules.add(new Store.Rule("mcp__home_assistant__intent__HassTurnOff", mapCanon("name", "\"Kitchen light\"")));
        check(WakeGuard.plan(session, p, s, Collections.singletonList(timedOn)).allowed(),
            "duration allowed when the later undo matches a saved rule");

        p = profile();
        p.grants.put("mcp__home_assistant__intent__HassTurnOn", Store.GRANT_ASK);
        p.rules.add(new Store.Rule("mcp__home_assistant__intent__HassTurnOn", mapCanon("name", "\"Kitchen light\"")));
        check(WakeGuard.plan(session, p, s, Collections.singletonList(on())).allowed(),
            "primary Ask with matching rule runs when inverse is Allow");

        Router.Call scheduled = new Router.Call(Routing.TURN_ON, map("name", "Kitchen light"), 0,
            java.time.ZonedDateTime.now().plusMinutes(5));
        check(WakeGuard.plan(session, p, s, Collections.singletonList(scheduled)).allowed(),
            "timed at-call allowed with matching rule");

        WakeGuard.Plan unknownTool = WakeGuard.plan(session, profile(), s,
            Collections.singletonList(new Router.Call("missing__Tool", map("name", "x"), 0, null)));
        check(!unknownTool.allowed() && "not_granted".equals(unknownTool.refusal().code),
            "tool absent from the server is refused as not granted");

        check(!WakeGuard.plan(session, profile(), s, Collections.<Router.Call>emptyList()).allowed(),
            "no calls is unrouted");
        check(!WakeGuard.plan(session, null, s, Collections.singletonList(on())).allowed(),
            "missing profile is refused");
        check(!WakeGuard.plan(session, profile(), null, Collections.singletonList(on())).allowed(),
            "missing server is refused");

        equal(WakeGuard.GrantState.ALLOWED,
            WakeGuard.checkGrant(p, "mcp__home_assistant__intent__HassTurnOn", mapCanon("name", "\"Kitchen light\"")).state,
            "direct grant check allows a matching rule");
        equal(WakeGuard.GrantState.NEEDS_CONFIRMATION,
            WakeGuard.checkGrant(p, "mcp__home_assistant__light__HassLightSet", mapCanon("name", "\"Kitchen light\"")).state,
            "direct grant check asks without a rule");
        equal(WakeGuard.GrantState.NOT_GRANTED,
            WakeGuard.checkGrant(p, "missing", mapCanon()).state, "direct grant check refuses unknown tool");
    }

    static LinkedHashMap<String,String> mapCanon(String... pairs) {
        LinkedHashMap<String,String> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put(pairs[i], pairs[i + 1]);
        return m;
    }

    static void timed() {
        Store.Profile p = profile();
        Map<String,Object> args = map("name", "Kitchen light");
        check(WakeGuard.timedGrantError(p, "mcp__home_assistant__intent__HassTurnOn", args, true, false) == null,
            "restricted timed Allow runs");
        p.grants.put("mcp__home_assistant__intent__HassTurnOn", Store.GRANT_ASK);
        String ask = WakeGuard.timedGrantError(p, "mcp__home_assistant__intent__HassTurnOn", args, true, true);
        check(ask != null && ask.contains("unlock your phone"), "restricted timed Ask without rule refused even if previously confirmed");
        p.rules.add(new Store.Rule("mcp__home_assistant__intent__HassTurnOn", mapCanon("name", "\"Kitchen light\"")));
        check(WakeGuard.timedGrantError(p, "mcp__home_assistant__intent__HassTurnOn", args, true, false) == null,
            "restricted timed Ask with matching rule runs");
        p.grants.remove("mcp__home_assistant__intent__HassTurnOn");
        String notGranted = WakeGuard.timedGrantError(p, "mcp__home_assistant__intent__HassTurnOn", args, true, false);
        check(notGranted != null && !notGranted.contains("unlock"), "restricted timed ungranted refused");
        check(WakeGuard.timedGrantError(null, "mcp__home_assistant__intent__HassTurnOn", args, true, false) != null,
            "restricted timed missing profile refused");

        Store.Profile unrestricted = profile();
        unrestricted.grants.put("mcp__home_assistant__intent__HassTurnOn", Store.GRANT_ASK);
        check(WakeGuard.timedGrantError(unrestricted, "mcp__home_assistant__intent__HassTurnOn", args, false, false) != null,
            "unrestricted timed Ask keeps needing its confirmation");
        check(WakeGuard.timedGrantError(unrestricted, "mcp__home_assistant__intent__HassTurnOn", args, false, true) == null,
            "unrestricted timed Ask with confirmation runs");
        TimedCommands.Entry ownerEntry = new TimedCommands.Entry();
        ownerEntry.restricted = false; ownerEntry.askConfirmed = true; ownerEntry.args = args;
        check(!WakeGuard.timedRestricted(ownerEntry), "unlocked owner-confirmed entry is not restricted");
        check(WakeGuard.timedGrantError(unrestricted, "mcp__home_assistant__intent__HassTurnOn",
            ownerEntry.args, WakeGuard.timedRestricted(ownerEntry), ownerEntry.askConfirmed) == null,
            "an unlocked owner-confirmed timed command still runs when locked at fire time");
        TimedCommands.Entry wakeEntry = new TimedCommands.Entry();
        wakeEntry.restricted = true; wakeEntry.askConfirmed = false; wakeEntry.args = args;
        check(WakeGuard.timedRestricted(wakeEntry), "entry scheduled under restriction stays restricted");
        check(WakeGuard.timedGrantError(unrestricted, "mcp__home_assistant__intent__HassTurnOn",
            wakeEntry.args, WakeGuard.timedRestricted(wakeEntry), wakeEntry.askConfirmed) != null,
            "a restricted timed Ask stays refused");
        check(WakeGuard.records(null), "no wake guard (typed/voice) records normally");
        check(!WakeGuard.records(restricted(WakeGuard.Speaker.MATCH)), "restricted wake command records nothing");
    }

    static void feedback() {
        Store.Profile p = profile();
        String msg = "Turned on Kitchen light.";
        p.routeVoice = Store.ROUTE_SPEAK;
        WakeGuard.Feedback speak = WakeGuard.feedback(p, msg, false);
        check(speak.speak && !speak.chime && !speak.notify && !speak.warning, "Speak mode speaks only");
        check(speak.speech.contains(msg) && speak.notificationText.isEmpty(), "Speak mode speech carries the result");

        p.routeVoice = Store.ROUTE_CHIME;
        WakeGuard.Feedback chime = WakeGuard.feedback(p, msg, false);
        check(chime.chime && !chime.speak && !chime.notify, "Chime mode chimes only");

        p.routeVoice = Store.ROUTE_SILENCE;
        WakeGuard.Feedback silence = WakeGuard.feedback(p, msg, false);
        check(silence.notify && !silence.speak && !silence.chime, "Silence mode notifies only");
        check(silence.notificationText.contains(msg), "Silence notification carries the result");

        for (String mode : new String[]{Store.ROUTE_SPEAK, Store.ROUTE_CHIME, Store.ROUTE_SILENCE}) {
            p.routeVoice = mode;
            WakeGuard.Feedback warn = WakeGuard.feedback(p, msg, true);
            boolean silent = Store.ROUTE_SILENCE.equals(mode);
            check(warn.warning && warn.notify && warn.speak == !silent,
                "training warning follows " + mode + " (silent profiles notify without speech)");
            check(warn.speech.contains(WakeGuard.TRAINING_WARNING) == !silent, "spoken warning matches mode " + mode);
            check(warn.notificationText.contains(WakeGuard.TRAINING_WARNING), "notification warning present in " + mode);
            if (silent) check(warn.notificationText.contains(msg), "silent notice also carries result");
            if (Store.ROUTE_CHIME.equals(mode)) check(warn.chime, "chime result still chimes with warning");
        }
        p.routeVoice = Store.ROUTE_SILENCE;
        WakeGuard.Decision untrained = WakeGuard.fallback(restricted(WakeGuard.Speaker.NOT_TRAINED), "router_no_action");
        WakeGuard.Feedback fromDecision = WakeGuard.feedback(p, untrained);
        check(fromDecision.warning && !fromDecision.speak && fromDecision.notify,
            "decision warning goes to the notification in silence mode");
        check(!fromDecision.speech.contains("Kitchen light"), "refusal feedback never includes the utterance");

        p.routeVoice = Store.ROUTE_SILENCE;
        WakeGuard.Feedback mismatch = WakeGuard.feedback(p, WakeGuard.speakerMismatch(restricted(WakeGuard.Speaker.MISMATCH)));
        check(mismatch.notify && !mismatch.speak && !mismatch.warning, "mismatch refusal follows silence mode without warning");
        p.routeVoice = Store.ROUTE_SPEAK;
        check(WakeGuard.feedback(null, msg, false).speak, "missing profile defaults to Speak");
    }

    static void timedPersistence() throws Exception {
        java.nio.file.Path root = java.nio.file.Files.createTempDirectory("agentlab-wake-timed-");
        try {
            java.io.File file = root.resolve("timed.json").toFile();
            TimedCommands store = new TimedCommands(file);
            TimedCommands.Entry e = new TimedCommands.Entry();
            e.id = "t1"; e.profileId = "p"; e.profileName = "P";
            e.sessionPath = "/private/session.jsonl"; e.sessionId = "session-secret";
            e.utterance = "turn on the secret gate";
            e.tool = "intent__HassTurnOn";
            e.engineTool = "mcp__home_assistant__intent__HassTurnOn";
            e.dueAt = 1000L; e.restricted = true; e.speaker = WakeGuard.Speaker.NOT_TRAINED;
            store.add(e);
            TimedCommands.Entry saved = store.find("t1");
            check(saved.restricted, "restricted entry flag persisted");
            equal("", saved.utterance, "restricted entry does not keep the utterance");
            equal("", saved.sessionPath, "restricted entry does not keep the session path");
            equal("", saved.sessionId, "restricted entry does not keep the session id");
            equal(WakeGuard.Speaker.NOT_TRAINED, saved.speaker, "restricted entry keeps speaker state");
            String raw = new String(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8);
            check(!raw.contains("secret gate") && !raw.contains("private/session") && !raw.contains("session-secret"),
                "restricted entry metadata is not written to disk");
            store.markInFlight("t1");
            TimedCommands.Result result = TimedCommands.result(store.find("t1"),
                ChatModel.State.DONE.name(), "ok", 2000L);
            check(result.restricted, "restricted result carries the flag");
            equal(WakeGuard.Speaker.NOT_TRAINED, result.speaker, "restricted result carries speaker state");
            equal("", result.utterance, "restricted result does not keep the utterance");
            store.complete("t1", result);
            TimedCommands reloaded = new TimedCommands(file);
            check(reloaded.results().isEmpty(), "restricted timed result is not persisted");
            check(reloaded.takeResults("p", "").isEmpty(), "restricted timed result is not delivered to any session");
            check(!new String(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8).contains("\"message\""),
                "restricted result message is not written to disk");
        } finally {
            java.nio.file.Files.walk(root).sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try { java.nio.file.Files.deleteIfExists(path); } catch (Exception ignored) {}
            });
        }
    }

    static void screenOffLatch() {
        boolean[] locked = {false};
        WakeGuard.Start unlocked = WakeGuard.begin(new WakeGuard.Facts(false, WakeGuard.Speaker.MATCH, () -> locked[0]));
        WakeGuard.Session session = unlocked.session();
        check(!session.restricted(), "unlocked session starts unrestricted before screen off");
        WakeGuard.onScreenOff();
        check(session.restricted(), "screen off event latches an unlocked session even after unlock");
        WakeGuard.Start after = WakeGuard.begin(new WakeGuard.Facts(false, WakeGuard.Speaker.MATCH, () -> locked[0]));
        check(!after.restricted(), "a new session after the event is not restricted by the old event");
        after.session().latch();
        check(after.session().restricted(), "explicit latch restricts the session");
    }

    static void midFlightLock() {
        WakeGuard.Session session = WakeGuard.begin(new WakeGuard.Facts(false, WakeGuard.Speaker.MATCH, () -> false)).session();
        check(WakeGuard.recordsAtEnd(session), "a wake command waits with its record while unlocked");
        check(!WakeGuard.recordsAtEnd(null), "in-app commands are journaled as they run");
        equal("turn on the lamp", WakeGuard.previousCommand(session, "turn on the lamp"), "an unlocked follow-up keeps the previous command");
        equal("turn on the lamp", WakeGuard.previousCommand(null, "turn on the lamp"), "an in-app follow-up keeps it too");
        check(WakeGuard.records(session), "still unlocked at the end is recorded");
        WakeGuard.onScreenOff();
        check(!WakeGuard.records(session), "locked during the command is not recorded, also after unlocking");
        equal(null, WakeGuard.previousCommand(session, "turn on the lamp"), "a command locked before routing gets no earlier content");
        equal(null, WakeGuard.previousCommand(restricted(WakeGuard.Speaker.MATCH), "turn on the lamp"), "a restricted command gets no earlier content");
    }

    static void restrictedRuntimeBounds() {
        check(WakeGuard.canStartRestricted(false), "no other restricted command allows a new one");
        check(!WakeGuard.canStartRestricted(true), "an active restricted command refuses another");
        check(WakeGuard.restrictedDeadlineExpired(true, false), "an unready restricted command expires at its deadline");
        check(!WakeGuard.restrictedDeadlineExpired(true, true), "a ready runtime has not expired");
        check(!WakeGuard.restrictedDeadlineExpired(false, false), "no restricted work does not expire");
        WakeGuard.Decision busy = WakeGuard.busy(restricted(WakeGuard.Speaker.MATCH));
        check(busy.refused() && "busy".equals(busy.code) && !busy.allowsLlm && !busy.recordsHistory && !busy.recordsJournal,
            "busy refusal runs nothing and records nothing");
        check(WakeGuard.BUSY_MESSAGE.equals(busy.message), "busy refusal has its short message");
        check(WakeGuard.RESTRICTED_START_DEADLINE_MS > 0, "restricted startup deadline is positive");
    }

    public static void main(String[] args) throws Exception {
        lockStates();
        speakers();
        fallbacks();
        grants();
        timed();
        timedPersistence();
        feedback();
        screenOffLatch();
        midFlightLock();
        restrictedRuntimeBounds();
        System.out.println("WakeGuardTest: " + checks + " checks passed.");
    }
}
