package nl.fiechtor.agent;

import java.io.File;
import java.nio.file.Files;
import java.util.*;

public final class RouteTraceTest {
    private static int checks;
    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) throws Exception {
        File profiles = Files.createTempDirectory("trace").toFile();
        File profile = new File(profiles, "p1");
        Map<String,Object> t = RouteTrace.start("turn on the light", "typed", 1000);
        t.put("outcome", RouteTrace.MODEL);
        t.put("reason", "router_handed_to_llm");
        t.put("ms", 1200L);
        LinkedHashMap<String,Object> answers = new LinkedHashMap<>();
        answers.put("gate", Json.object("{\"choice\":\"command\",\"probabilities\":{\"command\":0.42}}"));
        answers.put("brightness", Json.object("{\"value\":40}"));
        t.put("decision", RouteTrace.call("d-model", 800, new DecisionsClient.Reply(answers, null, 200)));
        t.put("extraction", RouteTrace.call("e-model", 900,
            new DecisionsClient.Reply(new LinkedHashMap<String,Object>(), "HTTP 500: broken", 500)));
        RouteTrace.append(profile, "s1", t);

        List<Map<String,Object>> saved = RouteTrace.session(profile, "s1");
        check(saved.size() == 1, "saved");
        String details = RouteTrace.details(saved.get(0));
        check(RouteTrace.title(saved.get(0)).equals("Router · handed to the model"), "title");
        check(details.contains("not sure enough"), "reason in words: " + details);
        check(details.contains("Decision model d-model, 0.8 s"), "model and time: " + details);
        check(details.contains("gate: command (0.42)"), "choice with confidence: " + details);
        check(details.contains("brightness: 40"), "value: " + details);
        check(details.contains("HTTP 500: broken"), "error: " + details);
        check(RouteTrace.report(saved).contains("turn on the light"), "report");

        Map<String,Object> later = RouteTrace.start("", "wake", 5000);
        later.put("outcome", RouteTrace.REFUSED);
        RouteTrace.append(new File(profiles, "p2"), "locked", later);
        check(RouteTrace.recent(profiles, 10).get(0).get("source").equals("wake"), "newest first");
        check(RouteTrace.recent(profiles, 1).size() == 1, "limit");

        ChatModel chat = new ChatModel(s -> s);
        chat.setRoutes(saved);
        chat.owner("something else");
        chat.owner("turn on the light");
        chat.owner("turn on the light");
        check(chat.items.get(0).route == null && chat.items.get(1).route != null
            && chat.items.get(2).route == null, "one record marks one message");
        Map<String,Object> again = new LinkedHashMap<>(saved.get(0));
        again.put("nth", chat.ownerCount("turn on the light") - 1);
        chat.setRoutes(Collections.singletonList(again));
        check(chat.items.get(1).route == null && chat.items.get(2).route != null, "a repeated command gets its own record");

        for (int i = 0; i < RouteTrace.MAX_PER_SESSION + 3; i++) RouteTrace.append(profile, "s1", t);
        check(RouteTrace.session(profile, "s1").size() == RouteTrace.MAX_PER_SESSION, "capped");
        RouteTrace.delete(profile, "s1");
        check(RouteTrace.session(profile, "s1").isEmpty(), "deleted");
        RouteTrace.clear(profiles);
        check(RouteTrace.recent(profiles, 10).isEmpty(), "cleared");
        System.out.println("RouteTraceTest: " + checks + " checks passed.");
    }
}
