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
        live();
        history();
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
