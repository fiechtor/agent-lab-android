package nl.fiechtor.agent;

import java.util.*;

public class RoutingTest {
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

    static void liveContext() {
        String yaml = "Live Context: An overview of the areas and the devices in this smart home:\n"
            + "- areas: Living room, woonkamer\n"
            + "  domain: light\n"
            + "  names: Living room light, woonkamerlamp, sitting room light, a very\n"
            + "    long alias that wraps onto this line\n"
            + "  state: 'on'\n"
            + "  attributes:\n"
            + "    brightness_pct: '80'\n"
            + "- areas: Bedroom, slaapkamer\n"
            + "  domain: fan\n"
            + "  names: 'Bedroom fan'\n"
            + "  state: 'off'\n"
            + "- areas: Kitchen, keuken\n"
            + "  domain: switch\n"
            + "  names: Coffee machine, koffiemachine\n"
            + "  state: 'off'\n"
            + "- domain: scene\n"
            + "  names: Movie night\n"
            + "  state: 'scening'\n"
            + "- areas: Kitchen\n"
            + "  domain: sensor\n"
            + "  names: Kitchen temperature\n"
            + "  state: '21.5'\n"
            + "- areas: Hallway\n"
            + "  domain: climate\n"
            + "  names: Hallway thermostat\n"
            + "  state: 'heat'\n";
        String content = Grants.canonical(map("result", yaml));
        Routing.Home home = Routing.parseLiveContext(content);
        check(home != null, "live context parsed");
        equal(4, home.areas.size(), "areas collected from kept and all domain entities");
        equal("Living room", home.areas.get(0).name, "first area name");
        equal(Arrays.asList("woonkamer"), home.areas.get(0).aliases, "area aliases");
        equal(5, home.devices.size(), "sensor filtered out, four devices plus climate");
        equal("Living room light", home.devices.get(0).name, "first name primary");
        equal(Arrays.asList("woonkamerlamp", "sitting room light", "a very long alias that wraps onto this line"),
            home.devices.get(0).aliases, "aliases keep wrapped continuation");
        equal("light", home.devices.get(0).domain, "domain kept");
        equal("Living room", home.devices.get(0).area, "primary area kept");
        equal("Bedroom fan", home.devices.get(1).name, "quoted name unquoted");
        equal("fan", home.devices.get(1).domain, "fan kept");
        equal("Movie night", home.devices.get(3).name, "scene kept");
        equal(null, home.devices.get(3).area, "scene without area");
        equal("climate", home.devices.get(4).domain, "climate kept");
        check(Routing.parseLiveContext("") == null, "empty live context unreadable");
        check(Routing.parseLiveContext("{\"result\":42}") == null, "non-text result unreadable");
        check(Routing.parseLiveContext("just text") == null, "no list unreadable");
        check(Routing.parseLiveContext("{\"result\":\"Live Context:\\n- names: A\\n  domain: light\\n\"}") != null,
            "direct YAML list with no area reads");
    }

    static McpServers.Server server() {
        McpServers.Server s = new McpServers.Server("s1", "home-assistant", "https://ha/mcp");
        s.tools.addAll(Arrays.asList(
            new McpServers.Tool("intent__HassTurnOn", "On"),
            new McpServers.Tool("intent__HassTurnOff", "Off"),
            new McpServers.Tool("light__HassLightSet", "Light"),
            new McpServers.Tool("climate__HassClimateSetTemperature", "Climate"),
            new McpServers.Tool("homeassistant__GetLiveContext", "Context")));
        return s;
    }

    static Router.Call call(String tool, Map<String,Object> args) {
        return new Router.Call(tool, args, 0, null);
    }

    static void prepare() {
        Store.Profile p = new Store.Profile("p", "P", "", "prov", "m", "off");
        p.grants.put("mcp__home_assistant__intent__HassTurnOn", Store.GRANT_ALLOW);
        p.grants.put("mcp__home_assistant__light__HassLightSet", Store.GRANT_ASK);
        McpServers.Server s = server();
        List<Router.Call> calls = Arrays.asList(
            call(Routing.TURN_ON, map("name", "Kitchen light", "domain", Arrays.asList("light"))),
            call(Routing.LIGHT_SET, map("area", "Living room", "brightness", 40)));
        List<Routing.Prepared> prepared = Routing.prepare(p, s, calls);
        check(prepared != null && prepared.size() == 2, "both calls prepared");
        equal("mcp__home_assistant__intent__HassTurnOn", prepared.get(0).engineTool, "engine name from server");
        equal("\"Kitchen light\"", prepared.get(0).canonical.get("name"), "canonical arg");
        equal("Kitchen light", prepared.get(0).display.get("name"), "display arg");
        equal("Living room", prepared.get(1).display.get("area"), "area display");
        equal("40", prepared.get(1).canonical.get("brightness"), "number canonical");

        Store.Profile off = new Store.Profile("o", "O", "", "prov", "m", "off");
        off.grants.put("mcp__home_assistant__intent__HassTurnOn", Store.GRANT_ALLOW);
        check(Routing.prepare(off, s, calls) == null, "off tool hands whole command to LLM");
        check(Routing.prepare(p, s, Collections.singletonList(
            new Router.Call(Routing.TURN_ON, map("name", "Kitchen light"), 30, null))) != null,
            "for-time call is prepared by the app");
        check(Routing.inverse(p, s, Routing.prepare(p, s, Collections.singletonList(
            new Router.Call(Routing.TURN_ON, map("name", "Kitchen light"), 30, null))).get(0)) == null,
            "missing inverse grant has no inverse");
        p.grants.put("mcp__home_assistant__intent__HassTurnOff", Store.GRANT_ASK);
        Routing.Prepared forOn = Routing.prepare(p, s, Collections.singletonList(
            new Router.Call(Routing.TURN_ON, map("name", "Kitchen light"), 30, null))).get(0);
        check(Routing.prepare(p, s, Collections.singletonList(
            new Router.Call(Routing.TURN_ON, map("name", "Kitchen light"), 0,
                java.time.ZonedDateTime.now()))) != null, "at-time call is prepared by the app");
        Routing.Prepared inverse = Routing.inverse(p, s, forOn);
        check(inverse != null, "inverse made when granted");
        equal(Routing.TURN_OFF, inverse.call.tool, "inverse flips the tool");
        equal("\"Kitchen light\"", inverse.canonical.get("name"), "inverse keeps the target");
        check(Routing.isTimed(forOn), "for-time is timed");
        check(!Routing.isTimed(Routing.prepare(p, s, calls).get(0)), "plain call is not timed");
        p.grants.put("mcp__home_assistant__intent__HassTurnOff", Store.GRANT_ALLOW);
        check(Routing.prepare(p, s, Collections.singletonList(
            call("unknown__Tool", map("name", "x")))) == null, "unknown tool goes to LLM");
        check(Routing.prepare(p, s, Collections.<Router.Call>emptyList()) == null, "no calls goes to LLM");
        McpServers.Server noContext = server();
        noContext.tools.clear();
        check(Routing.prepare(p, noContext, calls) == null, "missing tool list means no engine names");
    }

    static void results() {
        String speech = "{\"speech\":{\"plain\":{\"speech\":\"Turned on the kitchen light\",\"extra_data\":null}},"
            + "\"response_type\":\"action_done\",\"data\":{\"success\":[{\"name\":\"Kitchen light\",\"type\":\"entity\",\"id\":\"light.k\"}]}}";
        Router.Call on = call(Routing.TURN_ON, map("name", "Kitchen light", "domain", Arrays.asList("light")));
        Routing.Result r = Routing.result(speech, false, on);
        check(r.ok, "success result");
        equal("Turned on the kitchen light", r.speech, "HA speech used");
        equal(r.speech, r.message, "chat message is speech");
        Routing.Result fallback = Routing.result("{\"speech\":{},\"response_type\":\"action_done\"}", false, on);
        check(fallback.ok, "fallback success");
        equal("Turned on Kitchen light.", fallback.speech, "app sentence when HA has no speech");
        Routing.Result partial = Routing.result("{\"speech\":{\"plain\":{\"speech\":\"Turned off the kitchen lights\"}},"
            + "\"response_type\":\"action_done\",\"data\":{\"success\":[{\"name\":\"Hall light\"}],"
            + "\"failed\":[{\"name\":\"Kitchen light\",\"type\":\"entity\",\"id\":\"light.k\"}]}}", false, on);
        check(!partial.ok && partial.partial, "data.failed with success is partial");
        check(partial.progressed(), "partial result progressed");
        check(partial.message.contains("Kitchen light"), "failed target name reported");
        check(partial.message.contains("Turned off the kitchen lights"), "partial success speech kept");
        check(Routing.cancelsUndo(on, partial), "partial failure of the named target cancels its undo");
        Router.Call area = call(Routing.TURN_ON, map("area", "Kitchen", "domain", Arrays.asList("light")));
        check(!Routing.cancelsUndo(area, partial), "partial broad call keeps the undo");
        Router.Call on2 = call(Routing.TURN_ON, map("name", "Hall light", "domain", Arrays.asList("light")));
        check(!Routing.cancelsUndo(on2, partial), "partial result keeps undo for the target that succeeded");
        check(!Routing.cancelsUndo(on, r), "success keeps the undo");
        check(!Routing.cancelsUndo(on, new Routing.Result(false, false, true, "", "timed out")),
            "timeout after sending keeps the undo");
        Routing.Result haError = new Routing.Result(false, "", "Home Assistant could not carry out the command.");
        check(Routing.cancelsUndo(on, haError), "definite HA error cancels the undo");
        check(Routing.cancelsUndo(on, new Routing.Result(false, "", "Refused: denied")), "refused cancels the undo");
        Routing.Result undoGone = Routing.withUndoCancelled(haError, 0);
        check(undoGone.message.contains("Home Assistant could not carry out")
            && undoGone.message.contains("undo at") && undoGone.message.contains("cancelled"),
            "cancelled undo is stated in the record");
        Routing.Result failedOnly = Routing.result("{\"speech\":{},\"response_type\":\"action_done\","
            + "\"data\":{\"success\":[],\"failed\":[{\"name\":\"Hall light\"},{\"id\":\"fan.bed\"}]}}", false, on);
        check(!failedOnly.ok && !failedOnly.partial && failedOnly.message.contains("Hall light") && failedOnly.message.contains("fan.bed"),
            "failed names and ids reported, no success means not partial");

        Router.Call off = call(Routing.TURN_OFF, map("area", "Kitchen", "domain", Arrays.asList("light")));
        equal("Turned off the Kitchen lights.", Routing.result("{\"speech\":{}}", false, off).speech, "area sentence");
        Router.Call light = call(Routing.LIGHT_SET, map("name", "Bedroom light", "brightness", 30));
        equal("Set Bedroom light to 30%.", Routing.result("{\"speech\":{}}", false, light).speech, "brightness sentence");
        Router.Call climate = call(Routing.CLIMATE_SET, map("name", "Hallway thermostat", "temperature", 21.5));
        equal("Set Hallway thermostat to 21.5 degrees.", Routing.result("{\"speech\":{}}", false, climate).speech, "temperature sentence");
        Router.Call scene = call(Routing.TURN_ON, map("name", "Movie night", "domain", Arrays.asList("scene")));
        equal("Started Movie night.", Routing.result("{\"speech\":{}}", false, scene).speech, "scene sentence");

        Routing.Result error = Routing.result("{\"response_type\":\"error\",\"speech\":{\"plain\":{\"speech\":\"No such area\"}},\"data\":{\"code\":\"no_valid_targets\"}}", false, on);
        check(!error.ok && error.message.equals("No such area"), "error response_type");
        Routing.Result noSpeechError = Routing.result("{\"response_type\":\"error\",\"data\":{\"code\":\"failed_to_handle\"}}", false, on);
        check(!noSpeechError.ok && noSpeechError.message.contains("failed_to_handle"), "error code shown");
        Routing.Result toolError = Routing.result("Error calling tool: Could not find Kitchen", true, on);
        check(!toolError.ok && toolError.message.equals("Could not find Kitchen"), "isError text stripped prefix");
        Routing.Result plain = Routing.result("All good", false, on);
        check(plain.ok && plain.message.equals("All good"), "plain result text");
        check(Routing.result("", true, on).message.equals("The call failed."), "empty error has default");

        List<Routing.Result> list = Arrays.asList(
            new Routing.Result(true, "Turned on Kitchen light.", "Turned on Kitchen light."),
            new Routing.Result(false, "", "Refused: The owner denied this call."));
        equal("Turned on Kitchen light. Refused: The owner denied this call.", Routing.summary(list), "summary joins results");
    }

    static void context() {
        Store.Profile p = new Store.Profile("p", "P", "", "prov", "m", "off");
        p.grants.put("mcp__home_assistant__intent__HassTurnOn", Store.GRANT_ALLOW);
        McpServers.Server s = server();
        List<Routing.Prepared> prepared = Routing.prepare(p, s, Collections.singletonList(
            call(Routing.TURN_ON, map("name", "Kitchen light", "domain", Arrays.asList("light")))));
        List<Routing.Result> results = Collections.singletonList(
            new Routing.Result(true, "Turned on the kitchen light", "Turned on the kitchen light"));
        String note = Routing.contextText(" turn on the kitchen light ", prepared, results);
        check(note.contains("already carried out"), "note says already carried out");
        check(note.contains("do not run it again"), "note says do not run again");
        check(note.contains("turn on the kitchen light"), "note quotes utterance");
        check(note.contains("intent__HassTurnOn"), "note names call");
        check(note.contains("Turned on the kitchen light"), "note includes result");

        String none = Routing.contextText("turn it off", prepared,
            Collections.singletonList(new Routing.Result(false, "", "Refused: denied")));
        check(none.contains("was not carried out"), "all-failed context says not carried out");
        check(!none.contains("already carried out"), "all-failed context does not claim success");
        String partly = Routing.contextText("turn it off", prepared,
            Collections.singletonList(new Routing.Result(true, "Done.", "Done.")));
        List<Routing.Prepared> two = new ArrayList<>(prepared);
        two.add(prepared.get(0));
        String partial = Routing.contextText("turn it off", two, Arrays.asList(
            new Routing.Result(true, "Done.", "Done."),
            new Routing.Result(false, "", "Failed: Kettle.")));
        check(partial.contains("partly carried out"), "partial context says partly carried out");
        check(partial.contains("failed: Failed: Kettle."), "partial context keeps failure");
        Routing.Result partialOne = Routing.result("{\"response_type\":\"action_done\","
            + "\"data\":{\"success\":[{\"name\":\"Hall light\"}],\"failed\":[{\"name\":\"Kitchen light\"}]}}", false, prepared.get(0).call);
        String partialOneNote = Routing.contextText("turn it off", prepared, Collections.singletonList(partialOne));
        check(partialOneNote.contains("partly carried out"), "one partial call says partly carried out");
        check(!partialOneNote.contains("was not carried out"), "partial call is not called unexecuted");
        check(partly.contains("already carried out"), "all-ok context says already carried out");
        Routing.Result timedOut = new Routing.Result(false, false, true, "", "timed out after sending");
        String unknownNote = Routing.contextText("turn it off", prepared, Collections.singletonList(timedOut));
        check(unknownNote.contains("outcome unknown") && unknownNote.contains("may have been carried out"),
            "unknown outcome says may have been carried out");
        check(unknownNote.contains("timed out after sending"), "unknown outcome line keeps its reason");
        check(!unknownNote.contains("was not carried out"), "unknown outcome is not called unexecuted");

        TimedCommands.Entry scheduled = new TimedCommands.Entry();
        scheduled.tool = Routing.TURN_OFF;
        scheduled.engineTool = "mcp__home_assistant__intent__HassTurnOff";
        scheduled.args = map("name", "Kitchen light");
        scheduled.dueAt = System.currentTimeMillis() + 600000;
        String sched = Routing.scheduledContextText("kitchen off in ten minutes", Collections.singletonList(scheduled));
        check(sched.contains("has not run yet"), "scheduled context says not run yet");
        check(sched.contains("do not run it yourself"), "scheduled context tells the LLM not to run it");
        check(sched.contains("scheduled for"), "scheduled context names the time");
        String carried = Routing.contextText("turn on for 5 minutes", prepared, results,
            Collections.singletonList(scheduled));
        check(carried.contains("already carried out") && carried.contains("scheduled for"),
            "carried-out context also lists the undo");
        String failed = Routing.notRunContextText("kitchen off in ten minutes", prepared,
            Collections.singletonList(new Routing.Result(false, "", "Not scheduled: no access")));
        check(failed.contains("was not carried out") && failed.contains("Not scheduled"), "not-run context");

        TimedCommands.Result timed = new TimedCommands.Result();
        timed.tool = Routing.TURN_OFF; timed.engineTool = "mcp__home_assistant__intent__HassTurnOff";
        timed.args = map("name", "Kitchen light"); timed.utterance = "kitchen off at 19:00";
        timed.state = ChatModel.State.DONE.name(); timed.message = "Turned off Kitchen light.";
        String resultNote = Routing.timedResultContextText(timed);
        check(resultNote.contains("Scheduled command carried out") && resultNote.contains("do not run it again"),
            "timed result context is marked carried out");
        timed.state = ChatModel.State.NOT_RUN.name(); timed.message = "Not run: overdue.";
        timed.maybeHappened = false; timed.partial = false;
        check(Routing.timedResultContextText(timed).contains("was not carried out"), "failed timed result context");
        timed.state = ChatModel.State.FAILED.name(); timed.message = "Home Assistant did not answer: timed out.";
        timed.maybeHappened = true;
        String unknownTimed = Routing.timedResultContextText(timed);
        check(unknownTimed.contains("may have been carried out"), "unknown timed result says may have been carried out");
        check(unknownTimed.contains("may have happened:"), "unknown timed result line says may have happened");
        check(!unknownTimed.contains("was not carried out"), "unknown timed result is not called unexecuted");
        timed.maybeHappened = false; timed.partial = true; timed.message = "The command partially failed. Failed: Kettle.";
        String partialTimed = Routing.timedResultContextText(timed);
        check(partialTimed.contains("partly carried out"), "partial timed result says partly carried out");
        check(partialTimed.contains("partly failed:"), "partial timed result line says partly failed");

        Router.Call on = call(Routing.TURN_ON, map("name", "Kitchen light"));
        Router.Call inv = call(Routing.TURN_OFF, map("name", "Kitchen light"));
        String duration = Routing.durationNote(on, inv, 300);
        check(duration.contains("Runs now") && duration.contains("Undone 5 minutes after you confirm")
            && duration.contains("Turns off"), "duration confirmation names both actions and relative time");
        equal("1 minute", Routing.durationWords(60), "duration words singular");
        check(Routing.undoSummary(inv, 0).startsWith("Turns off Kitchen light at "), "undo summary");
        long tomorrow = java.time.ZonedDateTime.now().toLocalDate().plusDays(1).atTime(7, 5)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        check(Routing.undoSummary(inv, tomorrow).contains("tomorrow at 07:05"),
            "undo summary says tomorrow for a next-day time: " + Routing.undoSummary(inv, tomorrow));
        check(Routing.undoCancelledNote(tomorrow).contains("tomorrow at 07:05"),
            "cancelled undo says tomorrow for a next-day time");
        TimedCommands.Result undoResult = new TimedCommands.Result();
        undoResult.undo = true;
        undoResult.tool = Routing.TURN_OFF;
        undoResult.args = map("name", "Kitchen light");
        undoResult.utterance = "turn on the kitchen light for 5 minutes";
        String undoLabel = Routing.timedCommandLabel(undoResult);
        check(undoLabel.contains("Turn off Kitchen light") && undoLabel.contains("(undo of 'turn on the kitchen light for 5 minutes')"),
            "undo notification names its own action and original command: " + undoLabel);
        TimedCommands.Result normalResult = new TimedCommands.Result();
        normalResult.utterance = "kitchen off at 19:00";
        equal("kitchen off at 19:00", Routing.timedCommandLabel(normalResult), "normal timed label is the utterance");
    }


    static void failures() {
        Router.Call on = call(Routing.TURN_ON, map("name", "Kitchen light", "domain", Arrays.asList("light")));
        Routing.Result rejected = Routing.callFailure(new McpClient.RejectedException("HTTP 401: bad token"),
            Collections.singletonList("secret-token"));
        check(!rejected.ok && !rejected.partial && !rejected.maybeHappened && !rejected.progressed(),
            "rejected action definitely did not run");
        check(rejected.message.contains("HTTP 401") && !rejected.message.contains("secret-token"),
            "rejected message cleaned and redacted");
        McpClient.UnsentException rawUnsent = new McpClient.UnsentException(
            new java.net.ConnectException("Failed to connect to /10.0.2.2:8123"));
        check(rawUnsent.getMessage().equals(McpClient.UnsentException.UNSENT_MESSAGE)
            && !rawUnsent.getMessage().contains("Failed to connect") && !rawUnsent.getMessage().contains("10.0.2.2"),
            "unsent exception carries a plain message");
        Routing.Result unsent = Routing.callFailure(rawUnsent, Collections.<String>emptyList());
        check(!unsent.ok && !unsent.maybeHappened && unsent.message.equals(McpClient.UnsentException.UNSENT_MESSAGE),
            "unsent action definitely did not run and is plain");
        String timedUnsent = Routing.timedFailureText(rawUnsent, Collections.<String>emptyList());
        check(timedUnsent.equals(McpClient.UnsentException.UNSENT_MESSAGE),
            "timed unsent failure is plain");
        McpClient.UnsentException explained = new McpClient.UnsentException(
            "The call was not sent: HTTP 401: the server rejected the token or headers.", rawUnsent);
        check(Routing.callFailure(explained, Collections.<String>emptyList()).message
            .equals("The call was not sent: HTTP 401: the server rejected the token or headers."),
            "reached-server unsent keeps the explanation");
        check(Routing.timedFailureText(explained, Collections.<String>emptyList())
            .equals("The call was not sent: HTTP 401: the server rejected the token or headers."),
            "timed reached-server unsent keeps the explanation");
        String timedRaw = Routing.timedFailureText(
            new java.io.IOException("unexpected end of stream on com.android.okhttp.Address@abc"),
            Collections.<String>emptyList());
        check(timedRaw.contains("did not answer") && timedRaw.contains("may have run")
            && !timedRaw.contains("Address@") && !timedRaw.contains("okhttp") && !timedRaw.contains("stream"),
            "timed ambiguous failure hides Java exception text: " + timedRaw);
        String timedRejected = Routing.timedFailureText(new McpClient.RejectedException("HTTP 401: token secret-token"),
            Collections.singletonList("secret-token"));
        check(timedRejected.contains("refused the command") && timedRejected.contains("HTTP 401")
            && !timedRejected.contains("secret-token"), "timed rejected failure is plain and redacted");
        Routing.Result unknown = Routing.callFailure(new java.net.SocketTimeoutException("Read timed out"),
            Collections.<String>emptyList());
        check(!unknown.ok && unknown.maybeHappened && !unknown.progressed(),
            "timeout after sending has unknown outcome");
        equal(Routing.UNKNOWN_OUTCOME, unknown.message, "unknown outcome has plain message");
        check(!unknown.message.contains("Socket") && !unknown.message.contains("Read timed out"),
            "unknown outcome hides Java exception text");

        Store.Profile p = new Store.Profile("p", "P", "", "prov", "m", "off");
        p.grants.put("mcp__home_assistant__intent__HassTurnOn", Store.GRANT_ALLOW);
        List<Routing.Prepared> prepared = Routing.prepare(p, server(), Collections.singletonList(on));
        String unknownNote = Routing.contextText("turn it on", prepared, Collections.singletonList(unknown));
        check(unknownNote.contains("outcome unknown") && unknownNote.contains("may have been carried out")
            && unknownNote.contains("check before repeating"), "unknown context tells the LLM to check first");
        check(!unknownNote.contains("was not carried out"), "unknown context does not say it was not carried out");
        check(unknownNote.contains(Routing.UNKNOWN_OUTCOME), "unknown context includes its plain message");

        Routing.Result notRun = new Routing.Result(false, false, false, "", Routing.NOT_RUN);
        String notRunNote = Routing.contextText("turn it on", prepared, Collections.singletonList(notRun));
        check(notRunNote.contains("was not carried out") && notRunNote.contains("Not run"),
            "never-sent call is recorded as not run");
        List<Routing.Prepared> two = new ArrayList<>(prepared);
        two.add(prepared.get(0));
        String mixed = Routing.contextText("turn it on", two,
            Arrays.asList(new Routing.Result(true, "Done.", "Done."), unknown));
        check(mixed.contains("partly carried out") && mixed.contains("unknown outcome"),
            "success plus unknown is partly carried out with unknown outcome");
    }

    static void fallbackNoteAndCommand() {
        String note = Routing.FALLBACK_NOTE;
        check(note.contains("cannot delay a tool call") && note.contains("undo it later"),
            "fallback note says routing cannot delay or undo");
        check(note.contains("later time") && note.contains("limited duration") && note.contains("do not switch anything")
            && note.contains("not scheduled"), "fallback note blocks delayed/duration switches and says not scheduled");
        check(note.contains("only to this request") && note.contains("later requests are handled as before"),
            "fallback note scopes itself to this request");
        String spoken = Routing.fallbackRouteCommand("turn on the light in 10 minutes", true);
        check(spoken.startsWith("/agentlab-route "), "fallback command uses route extension command");
        Map<String,Object> payload = Json.object(spoken.substring("/agentlab-route ".length()));
        check(payload != null && Boolean.TRUE.equals(payload.get("fallback")), "fallback payload marked fallback");
        equal(Routing.FALLBACK_NOTE, payload.get("context"), "fallback payload carries hidden note");
        equal("[spoken] turn on the light in 10 minutes", payload.get("prompt"), "spoken marker keeps voice mode");
        check(!((String) payload.get("context")).contains("turn on the light"), "note does not repeat the owner's words");
        Map<String,Object> typed = Json.object(Routing.fallbackRouteCommand("typed home command", false)
            .substring("/agentlab-route ".length()));
        equal("typed home command", typed.get("prompt"), "non-spoken fallback prompt has no spoken marker");
    }

    static void liveContextRetry() {
        String goodYaml = "Live Context:\n- areas: Kitchen\n  domain: light\n  names: Kitchen light\n  state: 'on'\n";
        String goodJson = Grants.canonical(map("result", goodYaml));
        int[] calls = {0};
        Routing.LiveContextRead retried = Routing.readLiveContext((timeout, total) -> {
            calls[0]++;
            if (calls[0] == 1) throw new java.net.SocketTimeoutException("first read timed out");
            return new McpClient.CallResult(goodJson, false);
        }, Collections.<String>emptyList(), System.currentTimeMillis() + 5000, 1000);
        check(retried.ok() && retried.attempts == 2 && retried.home.devices.size() == 1,
            "GetLiveContext read retries once on timeout");
        check(calls[0] == 2, "two GetLiveContext attempts on first failure");

        calls[0] = 0;
        Routing.LiveContextRead errorThenGood = Routing.readLiveContext((timeout, total) -> {
            calls[0]++;
            if (calls[0] == 1) return new McpClient.CallResult("error", true);
            return new McpClient.CallResult(goodJson, false);
        }, Collections.<String>emptyList(), System.currentTimeMillis() + 5000, 1000);
        check(errorThenGood.ok() && errorThenGood.attempts == 2 && calls[0] == 2,
            "GetLiveContext read retries once on tool error");

        calls[0] = 0;
        Routing.LiveContextRead unreadableThenGood = Routing.readLiveContext((timeout, total) -> {
            calls[0]++;
            if (calls[0] == 1) return new McpClient.CallResult("not yaml", false);
            return new McpClient.CallResult(goodJson, false);
        }, Collections.<String>emptyList(), System.currentTimeMillis() + 5000, 1000);
        check(unreadableThenGood.ok() && unreadableThenGood.attempts == 2,
            "GetLiveContext read retries once on unreadable answer");

        calls[0] = 0;
        Routing.LiveContextRead failed = Routing.readLiveContext((timeout, total) -> {
            calls[0]++;
            throw new java.io.IOException("secret-token at https://ha.local?token=secret-token");
        }, Collections.singletonList("secret-token"), System.currentTimeMillis() + 5000, 1000);
        check(!failed.ok() && failed.attempts == 2 && calls[0] == 2, "GetLiveContext read fails after two attempts");
        equal("live_context_failed", failed.failure, "fixed safe failure reason for logging");
        check(!failed.failure.contains("secret-token") && !failed.failure.contains("http"),
            "failure reason carries no exception text, URL or token");

        calls[0] = 0;
        Routing.LiveContextRead expired = Routing.readLiveContext((timeout, total) -> {
            calls[0]++;
            return new McpClient.CallResult(goodJson, false);
        }, Collections.<String>emptyList(), System.currentTimeMillis() - 1, 1000);
        check(!expired.ok() && expired.attempts == 0 && calls[0] == 0 && "routing_deadline".equals(expired.failure),
            "no GetLiveContext attempt after the routing deadline");

        // A succeeded retry passes its timeout to the fetcher inside the remaining budget.
        final long[] seen = new long[2];
        calls[0] = 0;
        long deadline = System.currentTimeMillis() + 5000;
        Routing.readLiveContext((timeout, total) -> {
            calls[0]++;
            if (calls[0] == 1) {
                seen[0] = timeout;
                seen[1] = total;
                throw new java.net.SocketTimeoutException();
            }
            return new McpClient.CallResult(goodJson, false);
        }, Collections.<String>emptyList(), deadline, 1000);
        check(seen[0] <= 1000 && seen[0] > 0 && seen[1] <= 5000 && seen[1] > 0,
            "fetcher timeout and total are inside the existing deadline");

        check(Routing.isFallbackPromptFailure("<runtime>", "send_user_message"),
            "fire-and-forget fallback prompt failure is detected");
        check(Routing.isFallbackPromptFailure("command:agentlab-route", "command"),
            "route command handler failure is detected");
        check(!Routing.isFallbackPromptFailure("command:agentlab-route", "context"),
            "context hook errors do not fail the request");
        check(!Routing.isFallbackPromptFailure("command:other", "command"),
            "unrelated extension command errors are ignored");
    }

    public static void main(String[] args) {
        liveContext();
        prepare();
        results();
        context();
        failures();
        fallbackNoteAndCommand();
        liveContextRetry();
        System.out.println("RoutingTest: " + checks + " checks passed.");
    }
}
