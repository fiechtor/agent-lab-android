package nl.fiechtor.agent;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.*;

public class WebSearchTest {
    private static int checks;

    private static final String DDG_PAGE = "<div class='result'><a class='result__a' href='//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.org%2Fa&rut=1'>A title</a>"
        + "<a class='result__snippet'>About A</a></div><div class='result'><a class='result__a' href='https://example.org/b'>B</a></div>";
    private static final String CAPTCHA = "<form id='challenge-form'><div id='anomaly-modal' class='anomaly-modal__box'></div></form>";
    private static final String MWMBL_JSON = "[{\"url\":\"https://en.wikipedia.org/wiki/Eiffel_Tower\",\"title\":[{\"value\":\"Eiffel\"},{\"value\":\" Tower\"}],\"extract\":[{\"value\":\"A tower\"}]},"
        + "{\"url\":\"https://example.org/m\",\"title\":[{\"value\":\"M\"}],\"extract\":[]}]";
    private static final String EN_JSON = "{\"query\":{\"search\":[{\"title\":\"Eiffel Tower\",\"snippet\":\"The <span>Eiffel</span> &amp; more\"}]}}";
    private static final String NL_JSON = "{\"query\":{\"search\":[{\"title\":\"Eiffeltoren\",\"snippet\":\"Een toren\"}]}}";
    private static final String NO_PAGES = "{\"query\":{\"search\":[]}}";

    public static void main(String[] args) throws Exception {
        duckDuckGo();
        fallback();
        allFail();
        System.out.println("WebSearchTest: " + checks + " checks passed");
    }

    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        checks++;
    }

    private static void equal(Object expected, Object actual, String name) {
        check(Objects.equals(expected, actual), name + ": expected " + expected + " got " + actual);
    }

    // Answers by host: a String is a 200 body, an Integer a status, an IOException is thrown.
    private static final class Web implements WebSearch.Fetcher {
        final Object duckDuckGo, mwmbl, en, nl;
        final List<String> urls = new ArrayList<>();
        Web(Object duckDuckGo, Object mwmbl, Object en, Object nl) {
            this.duckDuckGo = duckDuckGo; this.mwmbl = mwmbl; this.en = en; this.nl = nl;
        }
        public WebSearch.Response get(String url, String userAgent) throws IOException {
            urls.add(url);
            Object answer = url.startsWith("https://html.duckduckgo.com/") ? duckDuckGo
                : url.startsWith("https://api.mwmbl.org/") ? mwmbl : url.startsWith("https://en.") ? en : nl;
            if (answer instanceof IOException) throw (IOException) answer;
            if (answer instanceof Integer) return new WebSearch.Response((Integer) answer, "");
            return new WebSearch.Response(200, (String) answer);
        }
    }

    private static Map<String,Object> query(String query, Integer limit) {
        Map<String,Object> args = new HashMap<>();
        args.put("query", query);
        if (limit != null) args.put("limit", limit);
        return args;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> results(Map<String,Object> out) { return (List<Map<String,Object>>) out.get("results"); }

    private static void duckDuckGo() throws Exception {
        Web web = new Web(DDG_PAGE, null, null, null);
        Map<String,Object> out = WebSearch.search(query("a & b", null), web);
        equal("DuckDuckGo", out.get("source"), "source");
        equal(null, out.get("failed"), "nothing failed");
        equal(2, out.get("result_count"), "count");
        equal("https://example.org/a", results(out).get(0).get("url"), "redirect unwrapped");
        equal("A title", results(out).get(0).get("title"), "title");
        equal("About A", results(out).get(0).get("snippet"), "snippet");
        equal(Collections.singletonList("https://html.duckduckgo.com/html/?q=a+%26+b"), web.urls, "only DuckDuckGo gets the query");
        equal(1, results(WebSearch.search(query("a", 1), web)).size(), "limit");
    }

    private static void fallback() throws Exception {
        for (Object blocked : new Object[]{202, CAPTCHA, "<div class='no-results'>none</div>", new SocketTimeoutException()}) {
            Web web = new Web(blocked, MWMBL_JSON, EN_JSON, NL_JSON);
            Map<String,Object> out = WebSearch.search(query("eiffel", 10), web);
            String why = blocked instanceof Integer ? "blocked (HTTP 202)" : blocked == CAPTCHA ? "blocked (CAPTCHA page)"
                : blocked instanceof IOException ? "timeout" : "no results";
            equal(Collections.singletonMap("DuckDuckGo", why), out.get("failed"), "DuckDuckGo reason");
            equal("Mwmbl, Wikipedia (Dutch)", out.get("source"), "backup sources");
            equal(3, out.get("result_count"), "same address once");
            equal("Eiffel Tower", results(out).get(0).get("title"), "Mwmbl title joined");
            equal("https://nl.wikipedia.org/wiki/Eiffeltoren", results(out).get(1).get("url"), "one from each in turn");
            equal(4, web.urls.size(), "each backup asked once");
        }
        Map<String,Object> out = WebSearch.search(query("eiffel", null), new Web(202, 429, EN_JSON, NO_PAGES));
        equal("Wikipedia (English)", out.get("source"), "Wikipedia alone");
        equal("The Eiffel & more", results(out).get(0).get("snippet"), "markup removed");
        equal("https://en.wikipedia.org/wiki/Eiffel_Tower", results(out).get(0).get("url"), "page address");
        @SuppressWarnings("unchecked") Map<String,Object> failed = (Map<String,Object>) out.get("failed");
        equal("limit reached (HTTP 429)", failed.get("Mwmbl"), "Mwmbl limit");
        equal("no results", failed.get("Wikipedia (Dutch)"), "empty Dutch");
        Map<String,Object> twice = WebSearch.search(query("c++", null), new Web(202,
            "[{\"url\":\"https://en.wikipedia.org/wiki/C++\"},{\"url\":\"https://example.org/100%\"}]",
            "{\"query\":{\"search\":[{\"title\":\"C++\",\"snippet\":\"\"}]}}", NO_PAGES));
        equal(2, twice.get("result_count"), "encoded and plain address are one page");
    }

    private static void allFail() throws Exception {
        try {
            WebSearch.search(query("x", null), new Web(202, "[]", new SocketTimeoutException(),
                "{\"error\":{\"code\":\"ratelimited\"}}"));
            check(false, "nothing found is an error");
        } catch (Exception e) {
            equal("Web search failed. DuckDuckGo: blocked (HTTP 202). Mwmbl: no results. Wikipedia (English): timeout. "
                + "Wikipedia (Dutch): limit reached.", e.getMessage(), "each source and why");
        }
        try {
            WebSearch.search(query("x", null), new Web(500, "<html>", new IOException("no route"), NO_PAGES));
            check(false, "broken sources are an error");
        } catch (Exception e) {
            equal("Web search failed. DuckDuckGo: HTTP 500. Mwmbl: unreadable answer. Wikipedia (English): network error (no route). "
                + "Wikipedia (Dutch): no results.", e.getMessage(), "other reasons");
        }
        try {
            WebSearch.search(query(" ", null), new Web(null, null, null, null));
            check(false, "blank query");
        } catch (Exception e) {
            equal("query is required", e.getMessage(), "blank query");
        }
    }
}
