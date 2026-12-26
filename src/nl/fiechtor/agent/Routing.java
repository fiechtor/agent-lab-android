package nl.fiechtor.agent;

import java.util.*;

// Pure-Java glue around Router: reads Home Assistant's GetLiveContext text (only names,
// aliases, domains and areas, never states), maps router calls to the server's engine tool
// names and profile grants, and turns tool responses into chat, spoken and context text.
final class Routing {
    static final String LIVE_CONTEXT = "homeassistant__GetLiveContext";
    static final String TURN_ON = "intent__HassTurnOn", TURN_OFF = "intent__HassTurnOff";
    static final String LIGHT_SET = "light__HassLightSet", CLIMATE_SET = "climate__HassClimateSetTemperature";
    static final String UNKNOWN_OUTCOME = "Outcome unknown, may have been carried out; check before repeating.";
    static final String NOT_RUN = "Not run: never sent before the app stopped.";
    static final String FALLBACK_NOTE = "Agent Lab routing handed this spoken request to you instead of carrying it out. "
        + "Routing cannot delay a tool call or undo it later. If this request asks for something at a later time or "
        + "for a limited duration, do not switch anything, and say it was not scheduled. This note applies only to "
        + "this request; later requests are handled as before.";
    static final String FALLBACK_CUSTOM_TYPE = "agentlab-route-note";
    private static final HashSet<String> DOMAINS = new HashSet<>(Arrays.asList(
        "light", "switch", "fan", "scene", "climate"));

    private Routing() {}

    static final class Home {
        final List<Router.Area> areas;
        final List<Router.Device> devices;
        Home(List<Router.Area> areas, List<Router.Device> devices) {
            this.areas = areas == null ? Collections.<Router.Area>emptyList() : areas;
            this.devices = devices == null ? Collections.<Router.Device>emptyList() : devices;
        }
    }

    // The Home Assistant MCP GetLiveContext result (the JSON text inside the tool result):
    // {"result": "Live Context: ...:\n- names: ..., domain: ..., state: ...\n  areas: ..."}.
    // Only devices in routed domains are kept. Null when the text cannot be read as a list.
    static Home parseLiveContext(String toolText) {
        if (toolText == null || toolText.trim().isEmpty()) return null;
        String yaml = toolText;
        Map<String,Object> root = Json.object(toolText.trim());
        if (root != null) {
            Object result = root.get("result");
            if (!(result instanceof String)) return null;
            yaml = (String) result;
        }
        String[] lines = yaml.split("\r?\n", -1);
        ArrayList<LinkedHashMap<String,String>> records = new ArrayList<>();
        LinkedHashMap<String,String> current = null;
        String key = null;
        for (String rawLine : lines) {
            if (rawLine.isEmpty()) continue;
            int indent = 0;
            while (indent < rawLine.length() && rawLine.charAt(indent) == ' ') indent++;
            if (indent >= rawLine.length()) continue;
            if (indent == 0 && rawLine.startsWith("- ")) {
                current = new LinkedHashMap<>();
                records.add(current);
                key = readField(rawLine.substring(2), current);
                continue;
            }
            if (current == null) continue;
            if (indent == 2) {
                key = readField(rawLine.substring(2), current);
            } else if (indent > 2 && key != null) {
                // PyYAML wraps long plain scalars onto a more indented line. Nested maps
                // (attributes) are under a key we do not keep, so their lines are ignored.
                if (key.equals("names") || key.equals("domain") || key.equals("areas")) {
                    String continuation = rawLine.trim();
                    if (!continuation.isEmpty()) {
                        String before = current.get(key);
                        current.put(key, before == null || before.isEmpty() ? continuation : before + " " + continuation);
                    }
                }
            }
        }
        if (records.isEmpty()) return null;
        LinkedHashMap<String,LinkedHashSet<String>> areaAliases = new LinkedHashMap<>();
        for (LinkedHashMap<String,String> record : records) {
            List<String> areas = splitNames(record.get("areas"));
            if (areas.isEmpty()) continue;
            LinkedHashSet<String> aliases = areaAliases.get(areas.get(0));
            if (aliases == null) { aliases = new LinkedHashSet<>(); areaAliases.put(areas.get(0), aliases); }
            for (int i = 1; i < areas.size(); i++) aliases.add(areas.get(i));
        }
        ArrayList<Router.Area> areaList = new ArrayList<>();
        for (Map.Entry<String,LinkedHashSet<String>> e : areaAliases.entrySet())
            areaList.add(new Router.Area(e.getKey(), new ArrayList<>(e.getValue())));
        ArrayList<Router.Device> devices = new ArrayList<>();
        for (LinkedHashMap<String,String> record : records) {
            String domain = unquote(record.get("domain")).trim().toLowerCase(Locale.ROOT);
            if (!DOMAINS.contains(domain)) continue;
            List<String> names = splitNames(record.get("names"));
            if (names.isEmpty()) continue;
            List<String> areas = splitNames(record.get("areas"));
            String area = areas.isEmpty() ? null : areas.get(0);
            devices.add(new Router.Device(names.get(0), names.size() > 1 ? names.subList(1, names.size()) : null, domain, area));
        }
        return new Home(areaList, devices);
    }

    // The extension command that adds the hidden note and sends this spoken prompt through route.js
    // in one ordered call, so the note is in place before the prompt even in a new session.
    static String fallbackRouteCommand(String utterance, boolean spoken) {
        LinkedHashMap<String,Object> payload = new LinkedHashMap<>();
        payload.put("fallback", true);
        payload.put("context", FALLBACK_NOTE);
        payload.put("prompt", Voice.enginePrompt(utterance, spoken));
        return "/agentlab-route " + Grants.canonical(payload);
    }

    // The engine reports a failed fire-and-forget fallback prompt as an extension_error
    // (send_user_message) or as a command handler failure of /agentlab-route.
    static boolean isFallbackPromptFailure(String extensionPath, String event) {
        return "send_user_message".equals(event)
            || ("command".equals(event) && "command:agentlab-route".equals(extensionPath));
    }

    interface LiveContextFetcher {
        McpClient.CallResult fetch(int timeoutMs, long totalMs) throws Exception;
    }

    static final class LiveContextRead {
        final Home home;
        final int attempts;
        final String failure;
        LiveContextRead(Home home, int attempts, String failure) {
            this.home = home; this.attempts = attempts; this.failure = failure == null ? "" : failure;
        }
        boolean ok() { return home != null; }
    }

    // GetLiveContext is read-only metadata, so a failed read may be retried once inside the
    // shared routing deadline. Action calls never use this helper and are never retried.
    static LiveContextRead readLiveContext(LiveContextFetcher fetcher, Collection<String> secrets,
            long deadlineMs, int timeoutMs) {
        String failure = "live_context_unavailable";
        int attempts = 0;
        for (int attempt = 1; attempt <= 2; attempt++) {
            long remaining = deadlineMs - System.currentTimeMillis();
            if (remaining <= 0) { failure = "routing_deadline"; break; }
            attempts = attempt;
            int attemptTimeout = (int) Math.min((long) timeoutMs, Math.max(1L, remaining));
            McpClient.CallResult live;
            try {
                live = fetcher.fetch(attemptTimeout, remaining);
            } catch (McpClient.UnsentException e) {
                failure = "live_context_not_sent";
                continue;
            } catch (java.net.SocketTimeoutException e) {
                failure = "live_context_timed_out";
                continue;
            } catch (Exception e) {
                failure = "live_context_failed";
                continue;
            }
            if (live == null || live.isError) {
                failure = "live_context_error";
                continue;
            }
            Home home = parseLiveContext(McpServers.redact(live.text, secrets));
            if (home == null) { failure = "live_context_unreadable"; continue; }
            return new LiveContextRead(home, attempt, "");
        }
        return new LiveContextRead(null, attempts, failure);
    }

    private static String readField(String field, LinkedHashMap<String,String> into) {
        int colon = field.indexOf(':');
        if (colon <= 0) return null;
        String name = field.substring(0, colon).trim();
        String value = field.substring(colon + 1).trim();
        if (name.equals("names") || name.equals("domain") || name.equals("areas"))
            into.put(name, unquote(value));
        return name;
    }

    private static List<String> splitNames(String value) {
        ArrayList<String> out = new ArrayList<>();
        if (value == null) return out;
        for (String part : value.split(",")) {
            String name = unquote(part).trim();
            if (!name.isEmpty()) out.add(name);
        }
        return out;
    }

    private static String unquote(String value) {
        if (value == null) return "";
        String v = value.trim();
        if (v.length() >= 2 && v.charAt(0) == '\'' && v.charAt(v.length() - 1) == '\'')
            return v.substring(1, v.length() - 1).replace("''", "'");
        if (v.length() >= 2 && v.charAt(0) == '"' && v.charAt(v.length() - 1) == '"') {
            String inner = v.substring(1, v.length() - 1);
            return inner.replace("\\\"", "\"").replace("\\\\", "\\");
        }
        return v;
    }

    static boolean usesServer(Store store, Store.Profile profile, McpServers.Server server) {
        if (store == null || profile == null || server == null) return false;
        for (McpServers.Server picked : store.serversFor(profile))
            if (picked.id.equals(server.id)) return true;
        return false;
    }

    static final class Prepared {
        final Router.Call call;
        final String engineTool;
        final LinkedHashMap<String,String> canonical, display;
        Prepared(Router.Call call, String engineTool, LinkedHashMap<String,String> canonical,
                LinkedHashMap<String,String> display) {
            this.call = call; this.engineTool = engineTool;
            this.canonical = canonical; this.display = display;
        }
    }

    // Null when any call is timed, has no matching engine tool, or a tool is not granted
    // (Ask or Allow); the whole command then goes to the LLM and nothing runs.
    static List<Prepared> prepare(Store.Profile profile, McpServers.Server server, List<Router.Call> calls) {
        if (profile == null || server == null || calls == null || calls.isEmpty()) return null;
        Map<String,String> names = McpServers.engineNames(server);
        ArrayList<Prepared> out = new ArrayList<>();
        for (Router.Call call : calls) {
            if (call == null || call.tool == null) return null;
            String engine = names.get(call.tool);
            if (engine == null) return null;
            String level = profile.grants.get(engine);
            if (!Store.GRANT_ASK.equals(level) && !Store.GRANT_ALLOW.equals(level)) return null;
            LinkedHashMap<String,String> canonical = Grants.canonicalArgs(call.args);
            LinkedHashMap<String,String> display = new LinkedHashMap<>();
            for (Map.Entry<String,String> e : canonical.entrySet()) display.put(e.getKey(), Grants.display(e.getValue()));
            out.add(new Prepared(call, engine, canonical, display));
        }
        return out;
    }

    static boolean isTimed(Prepared p) {
        return p != null && p.call != null && (p.call.at != null || p.call.forSeconds > 0);
    }

    // The call that undoes a "for N minutes" change. Null when that tool is not granted
    // or the change cannot be undone.
    static Prepared inverse(Store.Profile profile, McpServers.Server server, Prepared p) {
        if (p == null || p.call == null || p.call.forSeconds <= 0) return null;
        String inverseTool;
        if (TURN_ON.equals(p.call.tool)) inverseTool = TURN_OFF;
        else if (TURN_OFF.equals(p.call.tool)) inverseTool = TURN_ON;
        else return null;
        List<Prepared> prepared = prepare(profile, server,
            Collections.singletonList(new Router.Call(inverseTool, p.call.args, 0, null)));
        return prepared == null || prepared.isEmpty() ? null : prepared.get(0);
    }

    // "Turns on the kitchen light." from the past-tense sentence used after a call.
    static String actionPhrase(Router.Call call) {
        String speech = appSpeech(call);
        if (speech.startsWith("Turned ")) return "Turns " + speech.substring(7);
        if (speech.startsWith("Set ")) return "Sets " + speech.substring(4);
        if (speech.startsWith("Changed ")) return "Changes " + speech.substring(8);
        if (speech.startsWith("Started ")) return "Starts " + speech.substring(8);
        return speech;
    }

    // The confirmation note for a duration names what happens now and what is undone when.
    // The undo counts from when the first call is sent, after this confirmation.
    static String durationNote(Router.Call primary, Router.Call inverse, long forSeconds) {
        return "Runs now: " + actionPhrase(primary) + " Undone " + durationWords(forSeconds)
            + " after you confirm: " + actionPhrase(inverse);
    }

    static String durationWords(long seconds) {
        if (seconds <= 0) return "after you confirm";
        if (seconds % 86400L == 0) {
            long n = seconds / 86400L;
            return n + (n == 1 ? " day" : " days");
        }
        if (seconds % 3600L == 0) {
            long n = seconds / 3600L;
            return n + (n == 1 ? " hour" : " hours");
        }
        if (seconds % 60L == 0) {
            long n = seconds / 60L;
            return n + (n == 1 ? " minute" : " minutes");
        }
        return seconds + (seconds == 1 ? " second" : " seconds");
    }

    static String undoSummary(Router.Call inverse, long undoAt) {
        String phrase = actionPhrase(inverse);
        if (phrase.endsWith(".")) phrase = phrase.substring(0, phrase.length() - 1);
        return phrase + " " + TimedCommands.at(undoAt) + ".";
    }

    // When the first call definitely did not happen, its scheduled undo is cancelled. A call
    // that may have happened (timeout after sending) keeps it. Partial success keeps the undo
    // unless the call targets one named device that the server reports failed.
    static boolean cancelsUndo(Router.Call primary, Result result) {
        if (primary == null || result == null || result.maybeHappened || result.ok) return false;
        if (!result.partial) return true;
        String name = namedTarget(primary);
        if (name == null) return false;
        boolean failed = containsIgnoreCase(result.failed, name);
        boolean succeeded = containsIgnoreCase(result.succeeded, name);
        return failed && !succeeded;
    }

    static String undoCancelledNote(long undoAt) {
        return "The undo " + TimedCommands.at(undoAt) + " was cancelled because the command did not happen.";
    }

    static Result withUndoCancelled(Result result, long undoAt) {
        if (result == null) return new Result(false, "", undoCancelledNote(undoAt));
        String suffix = undoCancelledNote(undoAt);
        String base = result.message == null ? "" : result.message.trim();
        String message = base.isEmpty() ? suffix : base + (endsSentence(base) ? " " : ". ") + suffix;
        return new Result(result.ok, result.partial, result.maybeHappened, result.speech, message,
            result.succeeded, result.failed);
    }

    private static String namedTarget(Router.Call call) {
        if (call.args == null) return null;
        Object name = call.args.get("name");
        if (!(name instanceof String) || ((String) name).trim().isEmpty()) return null;
        return ((String) name).trim();
    }

    private static boolean containsIgnoreCase(List<String> values, String target) {
        if (values == null || target == null) return false;
        for (String v : values) if (v != null && v.trim().equalsIgnoreCase(target)) return true;
        return false;
    }

    private static boolean endsSentence(String text) {
        if (text.isEmpty()) return true;
        char c = text.charAt(text.length() - 1);
        return c == '.' || c == '!' || c == '?';
    }

    static final class Result {
        final boolean ok, partial, maybeHappened;
        final String speech, message;
        final List<String> succeeded, failed;
        Result(boolean ok, String speech, String message) {
            this(ok, false, false, speech, message, Collections.<String>emptyList(), Collections.<String>emptyList());
        }
        Result(boolean ok, boolean partial, String speech, String message) {
            this(ok, partial, false, speech, message, Collections.<String>emptyList(), Collections.<String>emptyList());
        }
        Result(boolean ok, boolean partial, boolean maybeHappened, String speech, String message) {
            this(ok, partial, maybeHappened, speech, message, Collections.<String>emptyList(), Collections.<String>emptyList());
        }
        Result(boolean ok, boolean partial, boolean maybeHappened, String speech, String message,
                List<String> succeeded, List<String> failed) {
            this.ok = ok; this.partial = partial; this.maybeHappened = maybeHappened;
            this.speech = speech == null ? "" : speech; this.message = message == null ? "" : message;
            this.succeeded = succeeded == null ? Collections.<String>emptyList() : succeeded;
            this.failed = failed == null ? Collections.<String>emptyList() : failed;
        }
        boolean progressed() { return ok || partial; }
    }

    // Classifies a call that threw after it was allowed/confirmed. Unsent and server-rejected
    // actions definitely did not run; any other failure may have run and must not be retried blindly.
    static Result callFailure(Throwable error, Collection<String> secrets) {
        if (error instanceof McpClient.UnsentException) {
            String message = error.getMessage() == null ? "" : error.getMessage();
            message = McpServers.clean(McpServers.redact(message, secrets));
            if (message.isEmpty()) message = McpClient.UnsentException.UNSENT_MESSAGE;
            return new Result(false, false, false, "", message);
        }
        if (error instanceof McpClient.RejectedException) {
            String message = error.getMessage() == null ? "" : error.getMessage();
            message = McpServers.clean(McpServers.redact(message, secrets));
            if (message.isEmpty()) message = "The call was not sent.";
            return new Result(false, false, false, "", message);
        }
        return new Result(false, false, true, "", UNKNOWN_OUTCOME);
    }

    // The outcome message for a timed command call that failed, without Java exception text.
    static String timedFailureText(Throwable error, Collection<String> secrets) {
        if (error instanceof McpClient.UnsentException) {
            String message = error.getMessage() == null ? "" : error.getMessage();
            message = McpServers.clean(McpServers.redact(message, secrets));
            return message.isEmpty() ? McpClient.UnsentException.UNSENT_MESSAGE : message;
        }
        if (error instanceof McpClient.RejectedException) {
            String why = error.getMessage() == null ? "" : error.getMessage();
            why = McpServers.clean(McpServers.redact(why, secrets));
            return "Home Assistant refused the command" + (why.isEmpty() ? "." : ": " + why)
                + " The command was not run.";
        }
        return "Home Assistant did not answer. The command may have run; it was not retried so it cannot run twice.";
    }

    // One Home Assistant tool response. Speech is the intent's plain speech when it gave
    // one, else a short app sentence; message is what the chat shows.
    static Result result(String text, boolean isError, Router.Call call) {
        String raw = text == null ? "" : text.trim();
        if (isError) {
            String why = errorText(raw);
            return new Result(false, "", why);
        }
        Map<String,Object> body = Json.object(raw);
        if (body == null) {
            String message = raw.isEmpty() ? appSpeech(call) : McpServers.cleanResult(raw);
            if (message.isEmpty()) message = "Done.";
            return new Result(true, message, message);
        }
        String responseType = asString(body.get("response_type"));
        String spoken = speech(body.get("speech"));
        if ("error".equals(responseType)) {
            Map<?,?> data = body.get("data") instanceof Map ? (Map<?,?>) body.get("data") : Collections.emptyMap();
            String code = asString(data.get("code"));
            String message = spoken.isEmpty() ? "Home Assistant could not carry out the command"
                + (code.isEmpty() ? "." : " (" + code + ").") : McpServers.cleanResult(spoken);
            return new Result(false, "", message);
        }
        String fallback = appSpeech(call);
        String speech = spoken.isEmpty() ? fallback : McpServers.cleanResult(spoken);
        List<String> failed = names(body.get("data"), "failed");
        if (!failed.isEmpty()) {
            String base = speech.isEmpty() ? "The command partially failed." : speech;
            String message = base + " Failed: " + join(failed) + ".";
            List<String> succeeded = names(body.get("data"), "success");
            boolean someSucceeded = !succeeded.isEmpty();
            return new Result(false, someSucceeded, false, message, message, succeeded, failed);
        }
        if (speech.isEmpty()) speech = "Done.";
        return new Result(true, speech, speech);
    }

    // Home Assistant's IntentResponse data.success/data.failed lists targets.
    private static List<String> names(Object dataValue, String key) {
        if (!(dataValue instanceof Map)) return Collections.emptyList();
        Object list = ((Map<?,?>) dataValue).get(key);
        if (!(list instanceof List)) return Collections.emptyList();
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (Object raw : (List<?>) list) {
            Object name = raw;
            if (raw instanceof Map) {
                Map<?,?> target = (Map<?,?>) raw;
                name = target.get("name");
                if (!(name instanceof String) || ((String) name).trim().isEmpty()) name = target.get("id");
            }
            if (!(name instanceof String)) continue;
            String cleaned = McpServers.clean((String) name);
            if (!cleaned.isEmpty()) names.add(cleaned);
        }
        return new ArrayList<>(names);
    }

    private static String join(List<String> names) {
        StringBuilder out = new StringBuilder();
        for (String name : names) {
            if (out.length() > 0) out.append(", ");
            out.append(name);
        }
        return out.toString();
    }

    private static String errorText(String raw) {
        Map<String,Object> body = Json.object(raw);
        if (body != null) {
            Object err = body.get("error");
            if (err instanceof String && !((String) err).trim().isEmpty()) return McpServers.cleanResult((String) err);
        }
        String text = raw.startsWith("Error calling tool:") ? raw.substring("Error calling tool:".length()).trim() : raw;
        if (text.isEmpty()) text = "The call failed.";
        if (text.length() > 500) text = text.substring(0, 500) + "…";
        return McpServers.cleanResult(text);
    }

    // Plain speech from an IntentResponse dictionary: {"plain": {"speech": "..."}} (the map
    // key is the speech type in HA's IntentResponse.as_dict).
    private static String speech(Object value) {
        if (!(value instanceof Map)) return "";
        Map<?,?> map = (Map<?,?>) value;
        for (Object entry : map.values())
            if (entry instanceof Map) {
                Object text = ((Map<?,?>) entry).get("speech");
                if (text instanceof String && !((String) text).trim().isEmpty()) return (String) text;
            }
        return "";
    }

    private static String asString(Object value) { return value instanceof String ? (String) value : ""; }

    static String appSpeech(Router.Call call) {
        if (call == null) return "";
        Map<String,Object> args = call.args == null ? Collections.<String,Object>emptyMap() : call.args;
        String target = target(args);
        if (LIGHT_SET.equals(call.tool)) {
            Object brightness = args.get("brightness");
            if (brightness instanceof Number) return "Set " + target + " to " + ((Number) brightness).intValue() + "%.";
            return "Changed " + target + ".";
        }
        if (CLIMATE_SET.equals(call.tool)) {
            Object temp = args.get("temperature");
            if (temp instanceof Number) return "Set " + target + " to " + number((Number) temp) + " degrees.";
            return "Changed " + target + ".";
        }
        if (TURN_OFF.equals(call.tool)) return "Turned off " + target + ".";
        if (TURN_ON.equals(call.tool)) {
            Object domains = args.get("domain");
            if (domains instanceof List && ((List<?>) domains).contains("scene"))
                return "Started " + (target.startsWith("the ") ? target.substring(4) : target) + ".";
            return "Turned on " + target + ".";
        }
        return "Done.";
    }

    private static String target(Map<String,Object> args) {
        Object name = args.get("name");
        if (name instanceof String && !((String) name).trim().isEmpty()) return McpServers.clean((String) name);
        Object area = args.get("area");
        if (area instanceof String && !((String) area).trim().isEmpty()) {
            String domain = "";
            Object domains = args.get("domain");
            if (domains instanceof List && !((List<?>) domains).isEmpty()
                    && ((List<?>) domains).get(0) instanceof String) domain = (String) ((List<?>) domains).get(0);
            String kind = "";
            if ("light".equals(domain)) kind = " lights";
            else if ("switch".equals(domain)) kind = " switches";
            else if ("fan".equals(domain)) kind = " fans";
            return "the " + McpServers.clean((String) area) + kind;
        }
        Object floor = args.get("floor");
        if (floor instanceof String && !((String) floor).trim().isEmpty()) return "the " + McpServers.clean((String) floor) + " floor";
        return "the device";
    }

    private static String number(Number value) {
        double d = value.doubleValue();
        if (d == Math.rint(d)) return String.valueOf((long) d);
        return String.valueOf(d);
    }

    static String summary(List<Result> results) {
        StringBuilder out = new StringBuilder();
        if (results == null) return "";
        for (Result r : results) {
            if (r == null || r.message.isEmpty()) continue;
            if (out.length() > 0) out.append(' ');
            out.append(r.message);
        }
        return out.toString();
    }

    // The record fed to the engine as a custom context message after a routed command.
    static String contextText(String utterance, List<Prepared> calls, List<Result> results) {
        return contextText(utterance, calls, results, Collections.<TimedCommands.Entry>emptyList());
    }

    static String contextText(String utterance, List<Prepared> calls, List<Result> results,
            List<TimedCommands.Entry> scheduled) {
        boolean anyProgress = false, anyUnknown = false, allOk = calls != null && !calls.isEmpty();
        if (calls != null) {
            for (int i = 0; i < calls.size(); i++) {
                Result r = results != null && i < results.size() ? results.get(i) : null;
                if (r != null && r.progressed()) anyProgress = true;
                if (r != null && r.maybeHappened) anyUnknown = true;
                if (r == null || !r.ok) allOk = false;
            }
        } else allOk = false;
        StringBuilder out = new StringBuilder();
        if (allOk) out.append("Spoken command already carried out by Agent Lab routing (context only; do not run it again).\n");
        else if (anyUnknown && !anyProgress)
            out.append("Spoken command outcome unknown; it may have been carried out, so check before repeating (context only).\n");
        else if (anyUnknown)
            out.append("Spoken command partly carried out by Agent Lab routing; some calls have unknown outcome, may have been carried out; check before repeating (context only; do not repeat calls that succeeded).\n");
        else if (anyProgress) out.append("Spoken command partly carried out by Agent Lab routing (context only; do not repeat calls that succeeded).\n");
        else out.append("Spoken command was not carried out by Agent Lab routing (context only).\n");
        out.append("The owner said: \"").append(utterance == null ? "" : utterance.replaceAll("\\s+", " ").trim()).append("\"\n");
        if (calls != null) for (int i = 0; i < calls.size(); i++) {
            Prepared p = calls.get(i);
            Result r = results != null && i < results.size() ? results.get(i) : null;
            out.append("- ").append(p.call.tool).append(' ').append(Grants.canonical(p.call.args));
            if (r == null) out.append(" -> no result");
            else if (r.ok) out.append(" -> ").append(r.message);
            else if (r.partial) out.append(" -> partly failed: ").append(r.message);
            else if (r.maybeHappened) out.append(" -> ").append(r.message);
            else if (r.message.startsWith("Not run")) out.append(" -> ").append(r.message);
            else out.append(" -> failed: ").append(r.message);
            out.append('\n');
        }
        appendScheduled(out, scheduled);
        return out.toString().trim();
    }

    static String scheduledContextText(String utterance, List<TimedCommands.Entry> entries) {
        StringBuilder out = new StringBuilder();
        out.append("Spoken command scheduled by Agent Lab routing (context only; it has not run yet; do not run it yourself).\n");
        out.append("The owner said: \"").append(utterance == null ? "" : utterance.replaceAll("\\s+", " ").trim()).append("\"\n");
        appendScheduled(out, entries);
        return out.toString().trim();
    }

    static String notRunContextText(String utterance, List<Prepared> calls, List<Result> results) {
        StringBuilder out = new StringBuilder();
        out.append("Spoken command was not carried out by Agent Lab routing (context only; do not run it again).\n");
        out.append("The owner said: \"").append(utterance == null ? "" : utterance.replaceAll("\\s+", " ").trim()).append("\"\n");
        if (calls != null) for (int i = 0; i < calls.size(); i++) {
            Prepared p = calls.get(i);
            Result r = results != null && i < results.size() ? results.get(i) : null;
            out.append("- ").append(p.call.tool).append(' ').append(Grants.canonical(p.call.args));
            out.append(r == null ? " -> not run" : " -> not run: " + r.message);
            out.append('\n');
        }
        return out.toString().trim();
    }

    // Notification label: a normal command names its utterance; an undo names its own action
    // and target, with the original command in parentheses.
    static String timedCommandLabel(TimedCommands.Result r) {
        if (r == null) return "";
        String said = r.utterance == null ? "" : r.utterance.trim();
        if (!r.undo) return said;
        String action = actionPhrase(new Router.Call(r.tool, r.args, 0, null));
        if (action.endsWith(".")) action = action.substring(0, action.length() - 1);
        if (action.startsWith("Turns ")) action = "Turn " + action.substring(6);
        else if (action.startsWith("Sets ")) action = "Set " + action.substring(5);
        else if (action.startsWith("Changes ")) action = "Change " + action.substring(8);
        else if (action.startsWith("Starts ")) action = "Start " + action.substring(7);
        return action + (said.isEmpty() ? "" : " (undo of '" + said + "')");
    }

    static String timedResultContextText(TimedCommands.Result r) {
        if (r == null) return "";
        boolean ok = r.ok();
        StringBuilder out = new StringBuilder();
        if (ok) out.append("Scheduled command carried out by Agent Lab routing (context only; do not run it again).\n");
        else if (r.partial) out.append("Scheduled command partly carried out by Agent Lab routing (context only; do not repeat calls that succeeded).\n");
        else if (r.maybeHappened) out.append("Scheduled command may have been carried out by Agent Lab routing (it timed out after sending; context only; do not run it again unless the owner asks).\n");
        else out.append("Scheduled command was not carried out by Agent Lab routing (context only; do not run it again).\n");
        out.append("The owner said: \"").append(r.utterance == null ? "" : r.utterance.replaceAll("\\s+", " ").trim()).append("\"\n");
        out.append("- ").append(r.tool).append(' ').append(Grants.canonical(r.args));
        if (ok) out.append(" -> ").append(r.message);
        else if (r.partial) out.append(" -> partly failed: ").append(r.message);
        else if (r.maybeHappened) out.append(" -> may have happened: ").append(r.message);
        else out.append(" -> failed: ").append(r.message);
        out.append('\n');
        return out.toString().trim();
    }

    private static void appendScheduled(StringBuilder out, List<TimedCommands.Entry> scheduled) {
        if (scheduled == null) return;
        for (TimedCommands.Entry e : scheduled) {
            if (e == null) continue;
            out.append("- ").append(e.tool).append(' ').append(Grants.canonical(e.args))
                .append(" -> scheduled for ").append(TimedCommands.forTime(e.dueAt))
                .append(" (not run yet; do not run it yourself)\n");
        }
    }
}
