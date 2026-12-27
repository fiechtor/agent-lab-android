package nl.fiechtor.agent;

import java.util.*;

public class ChatTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    static Map<String,Object> json(String text) {
        Map<String,Object> map = Json.object(text.replace('\'', '"'));
        check(map != null, "test JSON parses: " + text);
        return map;
    }
    static void send(ChatModel chat, String... events) { for (String e : events) chat.event(json(e)); }
    static String update(String body) { return "{'type':'message_update','assistantMessageEvent':{" + body + "}}"; }
    static ChatModel model() { return new ChatModel(t -> t.replace("sk-secret", "[redacted]")); }

    static String parts(List<ChatModel.Part> parts) {
        StringBuilder out = new StringBuilder();
        for (ChatModel.Part p : parts) out.append(out.length() == 0 ? "" : " | ")
            .append(p.isCall() ? p.tool + ":" + p.state : (p.kind == ChatModel.Part.THINKING ? "think:" : "text:") + p.text());
        return out.toString();
    }

    public static void main(String[] args) {
        ChatModel locked = new ChatModel(t -> t);
        locked.owner("hello");
        ChatModel.Item kept = locked.spokenOwner("turn on the lamp"), keptTurn = locked.routedTurn();
        ChatModel.Item gone = locked.spokenOwner("open the gate"), goneTurn = locked.routedTurn();
        locked.removeRouted(gone, goneTurn);
        check(locked.items.size() == 3 && locked.items.get(1) == kept && locked.items.get(2) == keptTurn,
            "a command that became restricted leaves the chat, the rest stays");
        locked.removeRouted(gone, goneTurn);
        locked.removeRouted(locked.items.get(0), null);
        check(locked.items.size() == 3, "removing twice or a typed message changes nothing");
        live();
        history();
        routed();
        System.out.println("ChatTest passed " + checks + " checks.");
    }

    static void live() {
        ChatModel chat = model();
        chat.owner("Plan my day");
        send(chat, "{'type':'message_start','message':{'role':'assistant','content':[]}}",
            update("'type':'thinking_start','contentIndex':0"),
            update("'type':'thinking_delta','contentIndex':0,'delta':'Look first.'"));
        ChatModel.Item turn = chat.openTurn();
        check(turn.thinkingNow(), "thinking is live");
        equal("Thinking…", ChatModel.header(turn, true).text, "header shows thinking");
        equal("Working…", ChatModel.header(turn, false).text, "hidden thinking is not named in the header");

        send(chat, update("'type':'text_start','contentIndex':1"),
            update("'type':'text_delta','contentIndex':1,'delta':'I will check.'"));
        equal("text:I will check.", parts(turn.answer()), "text stays outside until a call follows");
        check(!turn.thinkingNow(), "the next block ends thinking");

        send(chat, update("'type':'toolcall_start','contentIndex':2,'id':'a','toolName':'read'"),
            update("'type':'toolcall_start','contentIndex':3,'id':'b','toolName':'bash'"));
        equal("think:Look first. | text:I will check. | read:PREPARING | bash:PREPARING", parts(turn.group()),
            "text before a call moves into the group");
        equal("", parts(turn.answer()), "no answer yet");

        send(chat, "{'type':'message_end','message':{'role':'assistant','content':["
            + "{'type':'thinking','thinking':'Look first.'},{'type':'text','text':'I will check.'},"
            + "{'type':'toolCall','id':'a','name':'read','arguments':{'path':'notes.md'}},"
            + "{'type':'toolCall','id':'b','name':'bash','arguments':{'command':'echo sk-secret\\nls','timeout':5}}]}}");
        equal(4, turn.parts.size(), "the finished message does not add parts twice");
        ChatModel.Part a = turn.parts.get(2), b = turn.parts.get(3);
        equal("read · notes.md", ChatModel.line(a), "line shows the path");
        equal("bash · echo [redacted] …", ChatModel.line(b), "arguments are redacted");
        equal("5", b.args.get("timeout"), "other argument types are written out");

        send(chat, "{'type':'tool_execution_start','toolCallId':'a','toolName':'read','args':{'path':'notes.md'}}",
            "{'type':'tool_execution_start','toolCallId':'b','toolName':'bash','args':{'command':'ls'}}");
        chat.waiting("b", true);
        ChatModel.Header header = ChatModel.header(turn, true);
        equal("Waiting for you · bash", header.text, "header names waiting");
        equal(ChatModel.Header.WAITING, header.tone, "waiting tone");
        chat.waiting("b", false);
        equal(ChatModel.State.RUNNING, b.state, "running again");

        send(chat, "{'type':'tool_execution_update','toolCallId':'b','toolName':'bash','partialResult':{'content':[{'type':'text','text':'one'}]}}",
            "{'type':'tool_execution_update','toolCallId':'b','toolName':'bash','partialResult':{'content':[{'type':'text','text':'one two sk-secret'}]}}");
        equal("one two [redacted]", b.output, "partial output replaces and is redacted");

        // Results arrive in any order.
        send(chat, "{'type':'tool_execution_end','toolCallId':'b','toolName':'bash','isError':true,'result':{'content':[{'type':'text','text':'Refused: The owner denied this call.'}]}}",
            "{'type':'tool_execution_end','toolCallId':'a','toolName':'read','isError':true,'result':{'content':[{'type':'text','text':'ENOENT'},{'type':'image'}]}}");
        equal(ChatModel.State.REFUSED, b.state, "refused by prefix");
        equal("The owner denied this call.", ChatModel.why(b), "reason without the prefix");
        equal(ChatModel.State.FAILED, a.state, "failed otherwise");
        equal("ENOENT\n[image]", a.output, "images are named");
        chat.waiting("a", true);
        equal(ChatModel.State.FAILED, a.state, "a finished call cannot wait");

        send(chat, "{'type':'message_start','message':{'role':'assistant','content':[]}}",
            update("'type':'text_delta','contentIndex':0,'delta':'Done: sk-'"),
            update("'type':'text_delta','contentIndex':0,'delta':'secret'"),
            "{'type':'message_end','message':{'role':'assistant','content':[{'type':'text','text':'Done: sk-secret.'}]}}",
            "{'type':'agent_settled'}");
        equal("text:Done: [redacted].", parts(turn.answer()), "the final text is the answer, as finished");
        equal("Done: [redacted].", chat.lastReplyText(), "voice reads the last reply");
        check(chat.openTurn() == null && !turn.live, "settled");
        header = ChatModel.header(turn, true);
        equal("Worked · 2 steps · 1 failed · 1 refused", header.text, "header names failed and refused");
        equal(ChatModel.Header.TROUBLE, header.tone, "trouble tone");

        // Stopped while the reply streamed: the call never ran.
        chat.owner("Again");
        equal("", chat.lastReplyText(), "no reply after the owner's message yet");
        send(chat, update("'type':'toolcall_start','contentIndex':0,'id':'a','toolName':'bash'"),
            "{'type':'message_end','message':{'role':'assistant','errorMessage':'sk-secret broke','content':[]}}",
            "{'type':'agent_settled'}");
        ChatModel.Item second = chat.items.get(chat.items.size() - 1);
        check(second != turn, "a new turn after the owner");
        equal("bash:NOT_RUN", parts(second.group()), "a call with no result is not run");
        equal("Worked · 1 step · 1 not run", ChatModel.header(second, true).text, "header names not run");
        equal(Arrays.asList("[redacted] broke"), second.errors, "provider error on the turn");
        equal(ChatModel.State.FAILED, turn.parts.get(2).state, "a reused call id leaves the old turn alone");

        equal("a\nb\nc\nd\ne\nf\ng\nh", ChatModel.preview("a\nb\nc\nd\ne\nf\ng\nh\ni"), "eight lines at most");
        equal(600, ChatModel.preview(new String(new char[900]).replace('\0', 'x')).length(), "600 characters at most");
        equal(2, ChatModel.lines("a\nb\n"), "a final newline is not a line");
    }

    static void routed() {
        ChatModel chat = model();
        chat.owner("Explain this");
        send(chat, "{'type':'message_start','message':{'role':'assistant','content':[]}}",
            update("'type':'text_delta','contentIndex':0,'delta':'Working on it'"));
        ChatModel.Item live = chat.openTurn();
        // A routed command while the LLM reply is live does not settle that turn.
        ChatModel.Item owner = chat.spokenOwner("turn on the kitchen light");
        ChatModel.Item turn = chat.routedTurn();
        ChatModel.Part call = chat.routedCall(turn, "route-1", "mcp__ha__intent__HassTurnOn",
            map("name", "Kitchen light", "domain", Arrays.asList("light")));
        chat.routedCall(turn, call, ChatModel.State.WAITING, "", "");
        equal("Waiting for you · mcp__ha__intent__HassTurnOn", ChatModel.header(turn, true).text, "routed waiting header");
        check(chat.openTurn() == live, "routed command leaves the live LLM turn");
        chat.routedCall(turn, call, ChatModel.State.RUNNING, "", "");
        equal("Running mcp__ha__intent__HassTurnOn · Kitchen light", ChatModel.header(turn, true).text, "routed running header");
        chat.routedCall(turn, call, ChatModel.State.DONE, "Turned on Kitchen light.", "");
        chat.routedAnswer(turn, "Turned on Kitchen light.");
        equal("Routed · 1 step", ChatModel.header(turn, true).text, "routed done header");
        equal("mcp__ha__intent__HassTurnOn:DONE", parts(turn.group()), "routed call in group");
        equal("text:Turned on Kitchen light.", parts(turn.answer()), "routed result is the answer");
        equal("turn on the kitchen light", owner.text, "spoken command shown as owner message");
        equal("Working on it", chat.lastReplyText(), "routed owner and turn do not hide the live LLM reply");
        chat.routeNotice("Routing spoken command…");
        check(chat.hasRouteNotice() && chat.items.get(chat.items.size() - 1).text.contains("Routing"), "route progress notice shown");
        check(chat.items.get(chat.items.size() - 1).progress, "route notice is muted progress, not an error card");
        equal("Working on it", chat.lastReplyText(), "route progress notice does not hide the live LLM reply");
        chat.clearRouteNotice();
        check(!chat.hasRouteNotice(), "route progress notice cleared");
        send(chat, "{'type':'agent_settled'}");
        check(chat.openTurn() == null && !live.live, "LLM turn still settles later");

        // Reopened session rebuilds the routed exchange from the saved custom message details.
        ChatModel reopened = model();
        List<Object> entries = new ArrayList<>();
        entries.add(json("{'type':'message','id':'1','parentId':null,'message':{'role':'user','content':'hello'}}"));
        entries.add(json("{'type':'message','id':'2','parentId':'1','message':{'role':'assistant','content':[{'type':'text','text':'hi'}]}}"));
        entries.add(json("{'type':'custom_message','id':'3','parentId':'2','customType':'agentlab-route',"
            + "'content':'Spoken command already carried out','display':false,'details':{'utterance':'dim the bedroom to 30',"
            + "'calls':[{'callId':'route-2','tool':'mcp__ha__light__HassLightSet','args':{'name':'Bedroom light','brightness':30},"
            + "'state':'DONE','output':'Set Bedroom light to 30%.','reason':''}],'answer':'Set Bedroom light to 30%.'}}"));
        entries.add(json("{'type':'message','id':'4','parentId':'3','message':{'role':'user','content':'thanks'}}"));
        reopened.history(entries, "4");
        equal(5, reopened.items.size(), "two turns plus routed command and result and trailing owner");
        ChatModel.Item restoredOwner = reopened.items.get(2);
        ChatModel.Item restoredTurn = reopened.items.get(3);
        equal("dim the bedroom to 30", restoredOwner.text, "routed command restored");
        equal("Routed · 1 step", ChatModel.header(restoredTurn, true).text, "routed header restored");
        equal("mcp__ha__light__HassLightSet:DONE", parts(restoredTurn.group()), "routed calls restored");
        equal("text:Set Bedroom light to 30%.", parts(restoredTurn.answer()), "routed result restored");
        equal("Bedroom light", restoredTurn.parts.get(0).args.get("name"), "arguments restored");

        ChatModel timed = model();
        List<Object> timedEntries = new ArrayList<>();
        timedEntries.add(json("{'type':'message','id':'1','parentId':null,'message':{'role':'user','content':'hello'}}"));
        timedEntries.add(json("{'type':'custom_message','id':'2','parentId':'1','customType':'agentlab-route',"
            + "'content':'Scheduled command carried out','display':false,'details':{'utterance':'kitchen off at 19:00',"
            + "'timedResult':true,'calls':[{'callId':'timed-1','tool':'mcp__ha__intent__HassTurnOff',"
            + "'args':{'name':'Kitchen light'},'state':'DONE','output':'Turned off Kitchen light.','reason':''}],"
            + "'answer':'Turned off Kitchen light.'}}"));
        timed.history(timedEntries, "2");
        equal(3, timed.items.size(), "owner, scheduled notice and result turn");
        equal(ChatModel.Item.NOTICE, timed.items.get(1).kind, "timed result is a notice, not another owner message");
        equal("Scheduled", timed.items.get(1).label, "timed result has its own label");
        equal("kitchen off at 19:00", timed.items.get(1).text, "timed result notice names the command");
        equal(ChatModel.Header.QUIET, timed.items.get(1).tone, "successful timed result is muted");
        equal("Routed · 1 step", ChatModel.header(timed.items.get(2), true).text, "timed result turn header");
        equal("text:Turned off Kitchen light.", parts(timed.items.get(2).answer()), "timed result answer");
        ChatModel timedFailed = model();
        Map<String,Object> failedDetails = map("utterance", "kitchen off at 19:00", "timedResult", true,
            "calls", Arrays.asList(map("callId", "timed-2", "tool", "mcp__ha__intent__HassTurnOff",
                "args", map("name", "Kitchen light"), "state", "FAILED", "output", "Home Assistant failed", "reason", "Home Assistant failed")),
            "answer", "Home Assistant failed");
        timedFailed.routedTimedResult(failedDetails);
        equal(ChatModel.Header.TROUBLE, timedFailed.items.get(0).tone, "failed timed result is red trouble");
        Map<String,Object> unknownDetails = map("utterance", "kitchen off at 19:00", "timedResult", true,
            "maybeHappened", true,
            "calls", Arrays.asList(map("callId", "timed-3", "tool", "mcp__ha__intent__HassTurnOff",
                "args", map("name", "Kitchen light"), "state", "UNKNOWN", "output", "Outcome unknown", "reason", "Outcome unknown")),
            "answer", "Outcome unknown");
        ChatModel timedUnknown = model();
        timedUnknown.routedTimedResult(unknownDetails);
        equal(ChatModel.Header.WAITING, timedUnknown.items.get(0).tone, "unknown timed result is amber");
        Map<String,Object> partialDetails = map("utterance", "turn off the lights at 22:00", "timedResult", true,
            "partial", true,
            "calls", Arrays.asList(map("callId", "timed-4", "tool", "mcp__ha__intent__HassTurnOff",
                "args", map("area", "Kitchen"), "state", "FAILED", "output", "Partly failed: Hall light", "reason", "Partly failed: Hall light")),
            "answer", "Partly failed: Hall light");
        ChatModel timedPartial = model();
        timedPartial.routedTimedResult(partialDetails);
        equal(ChatModel.Header.WAITING, timedPartial.items.get(0).tone, "failed partial timed result is amber");
        ChatModel stopped = model();
        stopped.spokenOwner("turn on the fan");
        ChatModel.Item stoppedTurn = stopped.routedTurn();
        ChatModel.Part stoppedCall = stopped.routedCall(stoppedTurn, "r-stop", "mcp__ha__intent__HassTurnOn",
            map("name", "Fan"));
        stopped.routedCall(stoppedTurn, stoppedCall, ChatModel.State.NOT_RUN, Routing.NOT_RUN, Routing.NOT_RUN);
        stopped.routedAnswer(stoppedTurn, Routing.NOT_RUN);
        check(ChatModel.header(stoppedTurn, true).text.contains("1 not run"), "not-run restored call counted");
        check(ChatModel.why(stoppedCall).contains("Not run"), "not-run reason shown");

        ChatModel unknown = model();
        unknown.spokenOwner("turn on the lights");
        ChatModel.Item unknownTurn = unknown.routedTurn();
        ChatModel.Part unknownCall = unknown.routedCall(unknownTurn, "r-unknown", "mcp__ha__intent__HassTurnOn",
            map("name", "Kitchen light"));
        unknown.routedCall(unknownTurn, unknownCall, ChatModel.State.UNKNOWN, Routing.UNKNOWN_OUTCOME, Routing.UNKNOWN_OUTCOME);
        unknown.routedAnswer(unknownTurn, Routing.UNKNOWN_OUTCOME);
        check(ChatModel.header(unknownTurn, true).text.contains("1 unknown"), "unknown outcome call counted");
        check(ChatModel.header(unknownTurn, true).tone == ChatModel.Header.TROUBLE, "unknown outcome is trouble");
        check(ChatModel.why(unknownCall).contains("check before repeating"), "unknown outcome reason shown");
    }

    static Map<String,Object> map(Object... pairs) {
        LinkedHashMap<String,Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }

    static void history() {
        ChatModel chat = model();
        List<Object> entries = new ArrayList<>();
        String[] saved = {
            "{'type':'message','id':'1','parentId':null,'message':{'role':'user','content':'Old question'}}",
            "{'type':'message','id':'2','parentId':'1','message':{'role':'assistant','content':[{'type':'text','text':'Old answer'}]}}",
            "{'type':'message','id':'x','parentId':'2','message':{'role':'user','content':'Abandoned branch'}}",
            "{'type':'compaction','id':'3','parentId':'2','summary':'S','firstKeptEntryId':'3'}",
            "{'type':'message','id':'4','parentId':'3','message':{'role':'user','content':[{'type':'text','text':'Read it'}]}}",
            "{'type':'message','id':'5','parentId':'4','message':{'role':'assistant','content':["
                + "{'type':'thinking','thinking':'hm'},{'type':'thinking','thinking':'hidden','redacted':true},"
                + "{'type':'text','text':'Looking.'},{'type':'toolCall','id':'c1','name':'read','arguments':{'path':'sk-secret'}},"
                + "{'type':'toolCall','id':'c2','name':'mcp__s__t','arguments':{}},{'type':'toolCall','id':'c3','name':'write','arguments':{}}]}}",
            "{'type':'message','id':'6','parentId':'5','message':{'role':'toolResult','toolCallId':'c2','toolName':'mcp__s__t','isError':false,'content':[{'type':'text','text':'ok\\u200bay sk-secret'}]}}",
            "{'type':'message','id':'7','parentId':'6','message':{'role':'toolResult','toolCallId':'c1','toolName':'read','isError':true,'content':[{'type':'text','text':'Refused: no'}]}}",
            "{'type':'message','id':'8','parentId':'7','message':{'role':'assistant','content':[{'type':'text','text':'All done.'}]}}",
        };
        for (String s : saved) entries.add(json(s));
        chat.history(entries, "8");
        equal(4, chat.items.size(), "owner, turn, owner, turn");
        equal("Old question", chat.items.get(0).text, "compacted messages are still shown");
        equal("Read it", chat.items.get(2).text, "the abandoned branch is left out");
        ChatModel.Item turn = chat.items.get(3);
        equal("think:hm | text:Looking. | read:REFUSED | mcp__s__t:DONE | write:NOT_RUN", parts(turn.group()), "same parts as live");
        equal("text:All done.", parts(turn.answer()), "answer outside");
        equal("[redacted]", turn.parts.get(3).args.get("path"), "history arguments are redacted");
        equal("okay [redacted]", turn.parts.get(4).output, "history MCP results are cleaned and redacted");
        check(!turn.live && !turn.expanded && chat.openTurn() == null, "closed and collapsed");

        chat.history(entries, "2");
        equal(2, chat.items.size(), "another leaf, another branch");
        chat.history(entries, null);
        check(chat.isEmpty(), "no leaf, no chat");
    }
}
