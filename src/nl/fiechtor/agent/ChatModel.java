package nl.fiechtor.agent;

import java.util.*;
import java.util.function.UnaryOperator;

// The chat as the owner sees it: their messages, the agent's turns as ordered parts, and app notices.
// Live events and saved session entries fill the same model. Pure Java; maps are decoded JSON.
final class ChatModel {
    static final String REFUSED = "Refused: ";

    enum State {
        PREPARING("…", "preparing"), RUNNING("…", "running"), WAITING("⏸", "waiting for you"),
        DONE("✓", "done"), FAILED("✗", "failed"), REFUSED("⊘", "refused"), NOT_RUN("–", "not run"),
        SCHEDULED("◷", "scheduled"), UNKNOWN("?", "outcome unknown");
        final String symbol, word;
        State(String symbol, String word) { this.symbol = symbol; this.word = word; }
        boolean terminal() { return ordinal() >= DONE.ordinal(); }
    }

    static final class Part {
        static final int TEXT = 0, THINKING = 1, CALL = 2;
        final int kind, message;
        boolean ended, expanded;
        // Text and thinking: what arrived, and the redacted form that is shown.
        private final StringBuilder raw = new StringBuilder();
        private String shown;
        String callId = "", tool = "", output = "", reason = "";
        LinkedHashMap<String,String> args = new LinkedHashMap<>();
        State state = State.PREPARING;
        private final UnaryOperator<String> redact;

        private Part(int kind, int message, UnaryOperator<String> redact) {
            this.kind = kind; this.message = message; this.redact = redact;
        }
        String text() {
            if (shown == null) shown = redact.apply(raw.toString());
            return shown;
        }
        private void set(String value) { raw.setLength(0); raw.append(value); shown = null; }
        private void append(String value) { raw.append(value); shown = null; }
        boolean isCall() { return kind == CALL; }
    }

    static final class Item {
        static final int OWNER = 0, TURN = 1, NOTICE = 2;
        final int kind;
        final String text;
        final ArrayList<Part> parts = new ArrayList<>();
        final ArrayList<String> errors = new ArrayList<>();
        boolean live, expanded, routed, progress;
        Map<?,?> route; // what the router did with this owner message
        // A notice can carry its own label and tone (quiet, waiting/amber or trouble/red).
        String label = "";
        int tone = Header.TROUBLE;
        // Raised on every change, so a view knows when to redraw.
        int version;

        private Item(int kind, String text) { this.kind = kind; this.text = text; }

        // Text after the last call is the answer. Everything else belongs in the group.
        List<Part> group() { return split(true); }
        List<Part> answer() { return split(false); }
        private List<Part> split(boolean group) {
            int last = -1;
            for (int i = 0; i < parts.size(); i++) if (parts.get(i).isCall()) last = i;
            ArrayList<Part> out = new ArrayList<>();
            for (int i = 0; i < parts.size(); i++) {
                Part p = parts.get(i);
                boolean inGroup = p.kind != Part.TEXT || i < last;
                if (inGroup == group && (p.isCall() || !p.text().trim().isEmpty())) out.add(p);
            }
            return out;
        }
        boolean thinkingNow() {
            if (!live || parts.isEmpty()) return false;
            Part p = parts.get(parts.size() - 1);
            return p.kind == Part.THINKING && !p.ended;
        }
    }

    // The group's one-line header, and how much it needs the owner's eye.
    static final class Header {
        static final int QUIET = 0, WAITING = 1, TROUBLE = 2;
        final String text;
        final int tone;
        private Header(String text, int tone) { this.text = text; this.tone = tone; }
    }

    static Header header(Item turn, boolean showThinking) {
        int calls = 0, failed = 0, refused = 0, notRun = 0, unknown = 0;
        Part waiting = null, current = null;
        for (Part p : turn.parts) {
            if (!p.isCall()) continue;
            calls++;
            if (p.state == State.FAILED) failed++;
            if (p.state == State.REFUSED) refused++;
            if (p.state == State.NOT_RUN) notRun++;
            if (p.state == State.UNKNOWN) unknown++;
            if (p.state == State.WAITING && waiting == null) waiting = p;
            if (!p.state.terminal()) current = p;
        }
        StringBuilder out = new StringBuilder();
        if (waiting != null) out.append("Waiting for you · ").append(waiting.tool);
        else if (turn.live || current != null) {
            if (current != null) out.append(current.state == State.PREPARING ? "Preparing " : "Running ").append(line(current));
            else if (showThinking && turn.thinkingNow()) out.append("Thinking…");
            else out.append(calls == 0 ? "Working…" : "Working · " + steps(calls));
        } else out.append(calls == 0 ? "Thought" : (turn.routed ? "Router · " : "Worked · ") + steps(calls));
        if (failed > 0) out.append(" · ").append(failed).append(" failed");
        if (refused > 0) out.append(" · ").append(refused).append(" refused");
        if (notRun > 0) out.append(" · ").append(notRun).append(" not run");
        if (unknown > 0) out.append(" · ").append(unknown).append(" unknown");
        int tone = waiting != null ? Header.WAITING : failed + refused + notRun + unknown > 0 ? Header.TROUBLE : Header.QUIET;
        return new Header(out.toString(), tone);
    }

    private static String steps(int n) { return n + (n == 1 ? " step" : " steps"); }

    private static final String[] MAIN_ARGS = {"command", "path", "query", "url", "question", "to", "recipient",
        "number", "phone_number", "title", "name"};

    // "read · notes/plan.md": the tool and the one argument that says what happens.
    static String line(Part call) {
        String value = null;
        for (String key : MAIN_ARGS) if ((value = call.args.get(key)) != null && !value.isEmpty()) break;
        if ((value == null || value.isEmpty()) && !call.args.isEmpty()) value = call.args.values().iterator().next();
        if (value == null || value.isEmpty()) return call.tool;
        return call.tool + " · " + clip(firstLine(value), 80);
    }

    // Why a failed or refused call ended that way, in one line.
    static String why(Part call) {
        if (call.state != State.FAILED && call.state != State.REFUSED && call.state != State.UNKNOWN
                && call.state != State.NOT_RUN) return "";
        String text = call.reason.startsWith(REFUSED) ? call.reason.substring(REFUSED.length()) : call.reason;
        return clip(firstLine(text.trim()), 160);
    }

    static String firstLine(String s) {
        int end = s.indexOf('\n');
        return end < 0 ? s : s.substring(0, end) + " …";
    }

    private static String clip(String s, int max) { return s.length() <= max ? s : s.substring(0, max) + "…"; }

    // What fits in the chat: at most this many lines and characters.
    static String preview(String s) {
        int end = 0, lines = 0;
        while (end < s.length() && end < 600) {
            if (s.charAt(end) == '\n' && ++lines == 8) break;
            end++;
        }
        return s.substring(0, end);
    }

    static int lines(String s) {
        int n = 1;
        for (int i = 0; i < s.length() - 1; i++) if (s.charAt(i) == '\n') n++;
        return n;
    }

    final ArrayList<Item> items = new ArrayList<>();
    private final UnaryOperator<String> redact;
    private Item turn;
    private Item routeNotice;
    private int message;
    // Parts of the assistant message that is streaming, by content index.
    private final HashMap<Integer,Part> streaming = new HashMap<>();

    ChatModel(UnaryOperator<String> redact) { this.redact = redact; }

    boolean isEmpty() { return items.isEmpty(); }

    private final ArrayList<Map<?,?>> routes = new ArrayList<>();

    void owner(String text) {
        settle();
        turn = null;
        items.add(new Item(Item.OWNER, text));
        attachRoutes();
    }

    void setRoutes(List<? extends Map<?,?>> saved) {
        routes.clear();
        routes.addAll(saved);
        attachRoutes();
    }

    void addRoute(Map<?,?> route) {
        routes.add(route);
        attachRoutes();
    }

    // How many messages with these words are already shown: the index the next one will have.
    int ownerCount(String text) {
        int n = 0;
        for (Item item : items) if (item.kind == Item.OWNER && item.text.trim().equals(text.trim())) n++;
        return n;
    }

    // A record belongs to the nth message with its words, since the same command is often repeated.
    private void attachRoutes() {
        for (Item item : items) item.route = null;
        for (Map<?,?> route : routes) {
            String said = string(route.get("utterance")).trim();
            int nth = route.get("nth") instanceof Number ? ((Number) route.get("nth")).intValue() : 0;
            for (Item item : items) {
                if (item.kind != Item.OWNER || !said.equals(item.text.trim()) || nth-- > 0) continue;
                item.route = route;
                break;
            }
        }
    }

    void notice(String text) { items.add(new Item(Item.NOTICE, text)); }

    // Shows routing progress in chat while metadata or the models are being checked.
    void routeNotice(String text) {
        clearRouteNotice();
        routeNotice = new Item(Item.NOTICE, text == null ? "" : text);
        routeNotice.progress = true;
        items.add(routeNotice);
    }

    void clearRouteNotice() {
        if (routeNotice == null) return;
        items.remove(routeNotice);
        routeNotice = null;
    }

    boolean hasRouteNotice() { return routeNotice != null; }

    // A routed spoken command is shown without settling the live LLM turn it may run beside.
    Item spokenOwner(String text) {
        Item item = new Item(Item.OWNER, text);
        item.routed = true;
        items.add(item);
        attachRoutes();
        return item;
    }

    Item routedTurn() {
        Item item = new Item(Item.TURN, "");
        item.routed = true;
        items.add(item);
        return item;
    }

    // A wake command that became restricted leaves nothing in the chat.
    void removeRouted(Item owner, Item turn) {
        for (Iterator<Item> it = items.iterator(); it.hasNext();) {
            Item item = it.next();
            if (item.routed && (item == owner || item == turn)) it.remove();
        }
    }

    Part routedCall(Item turn, String callId, String tool, Map<?,?> callArgs) {
        Part p = new Part(Part.CALL, message, redact);
        p.callId = callId == null ? "" : callId;
        p.tool = McpServers.clean(tool == null ? "" : tool);
        p.args = args(callArgs);
        p.state = State.PREPARING;
        turn.parts.add(p);
        turn.version++;
        return p;
    }

    void routedCall(Item turn, Part p, State state, String output, String reason) {
        if (turn == null || p == null) return;
        p.state = state == null ? State.DONE : state;
        p.output = output == null ? "" : output;
        p.reason = reason == null ? "" : reason;
        p.ended = true;
        turn.version++;
    }

    void routedAnswer(Item turn, String text) {
        if (turn == null) return;
        String value = text == null ? "" : text;
        if (value.isEmpty()) return;
        Part p = new Part(Part.TEXT, message, redact);
        p.set(value);
        p.ended = true;
        turn.parts.add(p);
        turn.version++;
    }

    // A timed result notice is muted when the command succeeded; red only for a real
    // failure/refusal/not-run, amber for an unknown or partial outcome.
    private static int timedTone(Map<?,?> details) {
        // An unknown or partial outcome is amber even when its call state is FAILED.
        if (Boolean.TRUE.equals(details.get("maybeHappened")) || Boolean.TRUE.equals(details.get("partial")))
            return Header.WAITING;
        boolean trouble = false, unknown = false;
        Object calls = details.get("calls");
        if (calls instanceof List) for (Object raw : (List<?>) calls) {
            Map<?,?> entry = map(raw);
            State state = State.DONE;
            try { state = State.valueOf(string(entry.get("state"))); } catch (IllegalArgumentException ignored) {}
            if (state == State.FAILED || state == State.REFUSED || state == State.NOT_RUN) trouble = true;
            if (state == State.UNKNOWN) unknown = true;
        }
        if (trouble) return Header.TROUBLE;
        return unknown ? Header.WAITING : Header.QUIET;
    }

    private void routedDetails(Map<?,?> details) {
        if (details == null || details.isEmpty()) return;
        String utterance = string(details.get("utterance"));
        if (utterance.isEmpty()) return;
        boolean timedResult = Boolean.TRUE.equals(details.get("timedResult"));
        if (timedResult) {
            Item notice = new Item(Item.NOTICE, utterance);
            notice.label = "Scheduled";
            notice.tone = timedTone(details);
            items.add(notice);
        } else spokenOwner(utterance);
        Item turn = routedTurn();
        Object calls = details.get("calls");
        if (calls instanceof List) for (Object raw : (List<?>) calls) {
            Map<?,?> entry = map(raw);
            String tool = string(entry.get("tool"));
            if (tool.isEmpty()) continue;
            Part p = routedCall(turn, string(entry.get("callId")), tool, map(entry.get("args")));
            State state = State.DONE;
            try { state = State.valueOf(string(entry.get("state"))); } catch (IllegalArgumentException ignored) {}
            routedCall(turn, p, state, string(entry.get("output")), string(entry.get("reason")));
        }
        routedAnswer(turn, string(details.get("answer")));
    }

    // A scheduled command's later result, shown without repeating the owner's message.
    void routedTimedResult(Map<?,?> details) { routedDetails(details); }

    // The turn that still receives parts, or null.
    Item openTurn() { return turn != null && turn.live ? turn : null; }

    private Item turn() {
        if (turn == null) {
            turn = new Item(Item.TURN, "");
            items.add(turn);
        }
        turn.live = true;
        return turn;
    }

    // The agent will not continue: a call without a result never ran.
    void settle() {
        streaming.clear();
        if (turn == null || !turn.live) return;
        for (Part p : turn.parts) {
            p.ended = true;
            if (p.isCall() && !p.state.terminal()) p.state = State.NOT_RUN;
        }
        turn.live = false;
        turn.version++;
    }

    // A call waits for a confirmation, an answer or an Android access, or stops waiting.
    void waiting(String callId, boolean waiting) {
        Part p = call(callId);
        if (p == null || p.state.terminal()) return;
        State next = waiting ? State.WAITING : State.RUNNING;
        if (p.state == next) return;
        p.state = next;
        turn.version++;
    }

    // Providers may reuse call ids, so only the current turn is searched, newest first.
    private Part call(String callId) {
        if (turn == null || callId == null || callId.isEmpty()) return null;
        for (int i = turn.parts.size() - 1; i >= 0; i--) {
            Part p = turn.parts.get(i);
            if (p.isCall() && callId.equals(p.callId)) return p;
        }
        return null;
    }

    // The newest reply's text, empty when the owner spoke last.
    String lastReplyText() {
        for (int i = items.size() - 1; i >= 0; i--) {
            Item item = items.get(i);
            if (item.kind == Item.OWNER) {
                if (item.routed) continue;
                return "";
            }
            if (item.kind != Item.TURN || item.routed) continue;
            StringBuilder out = new StringBuilder();
            int found = -1;
            for (int j = item.parts.size() - 1; j >= 0; j--) {
                Part p = item.parts.get(j);
                if (p.kind != Part.TEXT || p.text().isEmpty() || found >= 0 && p.message != found) continue;
                found = p.message;
                if (out.length() > 0) out.insert(0, '\n');
                out.insert(0, p.text());
            }
            return out.toString();
        }
        return "";
    }

    // One engine event. Returns true if the chat changed.
    boolean event(Map<?,?> e) {
        String type = string(e.get("type"));
        if ("message_start".equals(type)) {
            if ("assistant".equals(string(map(e.get("message")).get("role")))) { streaming.clear(); message++; }
            return false;
        }
        if ("message_update".equals(type)) return update(map(e.get("assistantMessageEvent")));
        if ("message_end".equals(type)) {
            Map<?,?> m = map(e.get("message"));
            if (!"assistant".equals(string(m.get("role")))) return false;
            complete(m);
            return true;
        }
        if (type.startsWith("tool_execution_")) return execution(type, e);
        if ("agent_settled".equals(type)) { settle(); return true; }
        return false;
    }

    private Part part(int index, int kind) {
        Part p = streaming.get(index);
        if (p != null && p.kind == kind) return p;
        Item item = turn();
        // A block is done once the next one starts; the engine says so only later.
        for (Part other : item.parts) if (!other.isCall()) other.ended = true;
        p = new Part(kind, message, redact);
        item.parts.add(p);
        streaming.put(index, p);
        return p;
    }

    private boolean update(Map<?,?> u) {
        String type = string(u.get("type"));
        int index = u.get("contentIndex") instanceof Number ? ((Number) u.get("contentIndex")).intValue() : 0;
        if (type.startsWith("text_") || type.startsWith("thinking_")) {
            int kind = type.startsWith("text_") ? Part.TEXT : Part.THINKING;
            Part p = part(index, kind);
            if (type.endsWith("_delta")) p.append(string(u.get("delta")));
            else if (type.endsWith("_end")) {
                if (u.get("content") instanceof String) p.set((String) u.get("content"));
                p.ended = true;
            }
        } else if ("toolcall_start".equals(type)) {
            Part p = part(index, Part.CALL);
            p.callId = string(u.get("id"));
            p.tool = McpServers.clean(string(u.get("toolName")));
        } else if ("toolcall_end".equals(type)) {
            call(part(index, Part.CALL), map(u.get("toolCall")));
        } else return false;
        turn.version++;
        return true;
    }

    private void call(Part p, Map<?,?> call) {
        if (call.get("id") != null) p.callId = string(call.get("id"));
        if (call.get("name") != null) p.tool = McpServers.clean(string(call.get("name")));
        if (call.get("arguments") != null) p.args = args(call.get("arguments"));
    }

    private LinkedHashMap<String,String> args(Object raw) {
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        for (Map.Entry<?,?> entry : map(raw).entrySet()) {
            Object value = entry.getValue();
            String text = value instanceof String ? (String) value : Grants.canonical(value);
            out.put(McpServers.clean(String.valueOf(entry.getKey())), McpServers.cleanResult(redact.apply(text)));
        }
        return out;
    }

    // The finished message replaces what streamed.
    private void complete(Map<?,?> m) {
        List<?> blocks = m.get("content") instanceof List ? (List<?>) m.get("content")
            : m.get("content") instanceof String
                ? Collections.singletonList((Object) block("text", (String) m.get("content"))) : Collections.emptyList();
        for (int i = 0; i < blocks.size(); i++) {
            Map<?,?> b = map(blocks.get(i));
            String type = string(b.get("type"));
            if ("text".equals(type)) part(i, Part.TEXT).set(string(b.get("text")));
            else if ("thinking".equals(type)) {
                part(i, Part.THINKING).set(Boolean.TRUE.equals(b.get("redacted")) ? "" : string(b.get("thinking")));
            } else if ("toolCall".equals(type)) call(part(i, Part.CALL), b);
        }
        for (Part p : streaming.values()) p.ended = true;
        streaming.clear();
        String error = string(m.get("errorMessage"));
        if (!error.isEmpty()) turn().errors.add(redact.apply(error));
        if (turn != null) turn.version++;
    }

    private static Map<String,Object> block(String type, String text) {
        LinkedHashMap<String,Object> out = new LinkedHashMap<>();
        out.put("type", type);
        out.put(type, text);
        return out;
    }

    private boolean execution(String type, Map<?,?> e) {
        String id = string(e.get("toolCallId"));
        Part p = call(id);
        if (p == null) {
            p = new Part(Part.CALL, message, redact);
            p.callId = id;
            turn().parts.add(p);
        }
        if (p.tool.isEmpty()) p.tool = McpServers.clean(string(e.get("toolName")));
        if (e.get("args") != null) p.args = args(e.get("args"));
        if ("tool_execution_start".equals(type)) p.state = State.RUNNING;
        else if ("tool_execution_update".equals(type)) p.output = output(p.tool, map(e.get("partialResult")));
        else result(p, e.get("result"), Boolean.TRUE.equals(e.get("isError")));
        turn.version++;
        return true;
    }

    private void result(Part p, Object result, boolean isError) {
        String text = result instanceof String ? shown(p.tool, (String) result) : output(p.tool, map(result));
        p.output = text;
        p.ended = true;
        p.state = !isError ? State.DONE : text.startsWith(REFUSED) ? State.REFUSED : State.FAILED;
        p.reason = isError ? text : "";
    }

    private String shown(String tool, String text) {
        String out = redact.apply(text);
        return tool.startsWith(McpServers.PREFIX) ? McpServers.cleanResult(out) : out;
    }

    private String output(String tool, Map<?,?> result) {
        Object content = result.get("content");
        if (content instanceof String) return shown(tool, (String) content);
        StringBuilder out = new StringBuilder();
        if (content instanceof List) for (Object raw : (List<?>) content) {
            Map<?,?> b = map(raw);
            String type = string(b.get("type"));
            if (!"text".equals(type) && !"image".equals(type)) continue;
            if (out.length() > 0) out.append('\n');
            out.append("image".equals(type) ? "[image]" : string(b.get("text")));
        }
        return shown(tool, out.toString());
    }

    // Saved entries in append order (get_entries). Only the branch that ends at leafId is shown,
    // including what compaction dropped from the model's context.
    void history(List<?> entries, String leafId) {
        items.clear();
        turn = null;
        routeNotice = null;
        streaming.clear();
        HashMap<String,Map<?,?>> byId = new HashMap<>();
        for (Object raw : entries) {
            Map<?,?> entry = map(raw);
            if (entry.get("id") instanceof String) byId.put((String) entry.get("id"), entry);
        }
        ArrayDeque<Map<?,?>> branch = new ArrayDeque<>();
        HashSet<Object> seen = new HashSet<>();
        Map<?,?> current = byId.get(leafId);
        while (current != null && seen.add(current.get("id"))) {
            branch.addFirst(current);
            current = byId.get(current.get("parentId"));
        }
        for (Map<?,?> entry : branch) {
            if ("custom_message".equals(entry.get("type"))) {
                if ("agentlab-route".equals(string(entry.get("customType"))))
                    routedDetails(map(entry.get("details")));
                continue;
            }
            if (!"message".equals(entry.get("type"))) continue;
            Map<?,?> m = map(entry.get("message"));
            String role = string(m.get("role"));
            if ("user".equals(role)) owner(Voice.ownerText(SessionReader.text(m.get("content"))));
            else if ("assistant".equals(role)) {
                streaming.clear();
                message++;
                complete(m);
            } else if ("toolResult".equals(role)) {
                Part p = call(string(m.get("toolCallId")));
                if (p == null) continue;
                result(p, m, Boolean.TRUE.equals(m.get("isError")));
                turn.version++;
            }
        }
        settle();
        attachRoutes();
        turn = null;
    }

    private static Map<?,?> map(Object value) { return value instanceof Map ? (Map<?,?>) value : Collections.emptyMap(); }
    private static String string(Object value) { return value instanceof String ? (String) value : ""; }
}
