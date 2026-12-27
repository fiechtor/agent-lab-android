package nl.fiechtor.agent;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.regex.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

// Pure-Java phone_web_search: DuckDuckGo's HTML page, and when that is blocked or gives nothing,
// Mwmbl and Wikipedia (English and Dutch). None needs a key or account. A block is reported, never
// worked around, and a search that found nothing is an error naming each source and why.
final class WebSearch {
    static final String DESCRIPTION = "Search the web. The query is sent to DuckDuckGo; if that is blocked or finds "
        + "nothing, it is also sent to Mwmbl and Wikipedia (English and Dutch). Returns titles, URLs and snippets with "
        + "the source of each; read a page with phone_fetch_webpage.";
    private static final String DUCKDUCKGO = "DuckDuckGo", MWMBL = "Mwmbl";
    // DuckDuckGo gets what droid-mcp sent; the others are told plainly who is asking.
    private static final String BROWSER_AGENT = "Mozilla/5.0 (Android; Mobile) AppleWebKit/537.36";
    private static final String OWN_AGENT = "AgentLab-web-search/1.0";
    private static final int TIMEOUT_MS = 10000, MAX_BYTES = 2 * 1024 * 1024;
    // Mwmbl without a key allows one request a second.
    private static final long MWMBL_GAP_MS = 1100;
    private static final Pattern UDDG = Pattern.compile("uddg=([^&]+)");
    private static final Object MWMBL_TURN = new Object();
    private static long mwmblNext;

    static final class Response {
        final int code;
        final String body;
        Response(int code, String body) { this.code = code; this.body = body; }
    }

    interface Fetcher { Response get(String url, String userAgent) throws IOException; }

    // Why one source gave nothing; the message is what the agent reads.
    private static final class Failed extends Exception {
        Failed(String why) { super(why); }
    }

    private interface Source { List<Map<String,Object>> search() throws IOException, Failed; }

    static Map<String,Object> search(Map<String,?> args) throws Exception {
        return search(args, WebSearch::fetch);
    }

    static Map<String,Object> search(Map<String,?> args, Fetcher web) throws Exception {
        Object rawQuery = args == null ? null : args.get("query");
        String query = rawQuery == null ? "" : rawQuery.toString();
        if (query.trim().isEmpty()) throw new Exception("query is required");
        Object rawLimit = args.get("limit");
        int limit = rawLimit instanceof Number ? Math.max(1, Math.min(50, ((Number) rawLimit).intValue())) : 5;
        String q = URLEncoder.encode(query, "UTF-8");
        Map<String,Object> failed = new LinkedHashMap<>();

        List<Map<String,Object>> results = ask(DUCKDUCKGO, () -> duckDuckGo(web, q), failed);
        if (results != null) return answer(query, take(Collections.singletonList(results), limit), failed);

        List<List<Map<String,Object>>> found = new ArrayList<>();
        List<Map<String,Object>> mwmbl = ask(MWMBL, () -> mwmbl(web, q), failed);
        if (mwmbl != null) found.add(mwmbl);
        for (String[] wiki : new String[][]{{"en", "Wikipedia (English)"}, {"nl", "Wikipedia (Dutch)"}}) {
            List<Map<String,Object>> pages = ask(wiki[1], () -> wikipedia(web, wiki[0], wiki[1], q, limit), failed);
            if (pages != null) found.add(pages);
        }
        if (!found.isEmpty()) return answer(query, take(found, limit), failed);

        StringBuilder why = new StringBuilder("Web search failed.");
        for (Map.Entry<String,Object> e : failed.entrySet()) why.append(' ').append(e.getKey()).append(": ").append(e.getValue()).append('.');
        throw new Exception(why.toString());
    }

    // The source's results, or null with the reason noted in failed.
    private static List<Map<String,Object>> ask(String name, Source source, Map<String,Object> failed) {
        String why;
        try {
            List<Map<String,Object>> results = source.search();
            if (!results.isEmpty()) return results;
            why = "no results";
        } catch (Failed e) {
            why = e.getMessage();
        } catch (SocketTimeoutException e) {
            why = "timeout";
        } catch (IOException e) {
            why = "network error (" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()) + ")";
        } catch (RuntimeException e) {
            why = "unreadable answer";
        }
        failed.put(name, why);
        return null;
    }

    private static Map<String,Object> answer(String query, List<Map<String,Object>> results, Map<String,Object> failed) {
        LinkedHashSet<String> sources = new LinkedHashSet<>();
        for (Map<String,Object> r : results) sources.add((String) r.get("source"));
        Map<String,Object> out = new LinkedHashMap<>();
        out.put("query", query);
        out.put("source", String.join(", ", sources));
        if (!failed.isEmpty()) out.put("failed", failed);
        out.put("results", results);
        out.put("result_count", results.size());
        return out;
    }

    // One from each source in turn, each address once.
    private static List<Map<String,Object>> take(List<List<Map<String,Object>>> lists, int limit) {
        List<Map<String,Object>> out = new ArrayList<>();
        Set<Object> seen = new HashSet<>();
        for (int i = 0, left = 1; left > 0 && out.size() < limit; i++) {
            left = 0;
            for (List<Map<String,Object>> list : lists) {
                if (i >= list.size()) continue;
                left++;
                if (out.size() < limit && seen.add(address((String) list.get(i).get("url")))) out.add(list.get(i));
            }
        }
        return out;
    }

    // Mwmbl writes addresses plain and ours are percent-encoded: compare them decoded.
    private static String address(String url) {
        try { return URLDecoder.decode(url.replace("+", "%2B"), "UTF-8"); }
        catch (UnsupportedEncodingException | IllegalArgumentException e) { return url; }
    }

    private static Map<String,Object> result(String title, String url, String snippet, String source) {
        Map<String,Object> r = new LinkedHashMap<>();
        r.put("title", title);
        r.put("url", url);
        r.put("snippet", snippet);
        r.put("source", source);
        return r;
    }

    // A blocked search answers 202 with a CAPTCHA page, which holds no results.
    private static List<Map<String,Object>> duckDuckGo(Fetcher web, String q) throws IOException, Failed {
        Response response = web.get("https://html.duckduckgo.com/html/?q=" + q, BROWSER_AGENT);
        if (response.code == 202 || response.code == 403) throw new Failed("blocked (HTTP " + response.code + ")");
        check(response);
        Document page = Jsoup.parse(response.body);
        List<Map<String,Object>> out = new ArrayList<>();
        for (Element found : page.select(".result")) {
            Element link = found.selectFirst(".result__a");
            if (link == null) continue;
            Element snippet = found.selectFirst(".result__snippet");
            String url = link.attr("href").trim();
            Matcher wrapped = UDDG.matcher(url);
            if (wrapped.find()) url = URLDecoder.decode(wrapped.group(1), "UTF-8");
            else if (url.startsWith("//")) url = "https:" + url;
            if (!url.isEmpty()) out.add(result(link.text().trim(), url, snippet == null ? "" : snippet.text().trim(), DUCKDUCKGO));
        }
        if (out.isEmpty() && (page.getElementById("challenge-form") != null || page.getElementById("anomaly-modal") != null))
            throw new Failed("blocked (CAPTCHA page)");
        return out;
    }

    private static List<Map<String,Object>> mwmbl(Fetcher web, String q) throws IOException, Failed {
        Response response;
        synchronized (MWMBL_TURN) {
            long wait = mwmblNext - System.nanoTime() / 1000000;
            if (wait > 0 && wait <= MWMBL_GAP_MS) {
                try { Thread.sleep(wait); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new Failed("interrupted"); }
            }
            try { response = web.get("https://api.mwmbl.org/api/v1/search/?s=" + q, OWN_AGENT); }
            finally { mwmblNext = System.nanoTime() / 1000000 + MWMBL_GAP_MS; }
        }
        check(response);
        List<Map<String,Object>> out = new ArrayList<>();
        for (Object item : (List<?>) Json.parse(response.body)) {
            Map<?,?> found = (Map<?,?>) item;
            Object url = found.get("url");
            if (url != null) out.add(result(joined(found.get("title")), url.toString(), joined(found.get("extract")), MWMBL));
        }
        return out;
    }

    // Mwmbl gives text as pieces, to mark the matching words.
    private static String joined(Object pieces) {
        StringBuilder out = new StringBuilder();
        if (pieces instanceof List) for (Object piece : (List<?>) pieces) {
            Object value = ((Map<?,?>) piece).get("value");
            if (value != null) out.append(value);
        }
        return out.toString().trim();
    }

    private static List<Map<String,Object>> wikipedia(Fetcher web, String language, String source, String q, int limit)
            throws IOException, Failed {
        String host = "https://" + language + ".wikipedia.org";
        Response response = web.get(host + "/w/api.php?action=query&list=search&format=json&srlimit=" + limit + "&srsearch=" + q,
            OWN_AGENT);
        check(response);
        Map<?,?> answer = (Map<?,?>) Json.parse(response.body);
        Object error = answer.get("error");
        if (error != null) {
            String code = String.valueOf(((Map<?,?>) error).get("code"));
            throw new Failed(code.equals("ratelimited") ? "limit reached" : "error " + code);
        }
        List<Map<String,Object>> out = new ArrayList<>();
        for (Object item : (List<?>) ((Map<?,?>) answer.get("query")).get("search")) {
            Map<?,?> found = (Map<?,?>) item;
            String title = String.valueOf(found.get("title"));
            String path = URLEncoder.encode(title.replace(' ', '_'), "UTF-8").replace("%2F", "/").replace("%3A", ":");
            out.add(result(title, host + "/wiki/" + path, Jsoup.parse(String.valueOf(found.get("snippet"))).text(), source));
        }
        return out;
    }

    private static void check(Response response) throws Failed {
        if (response.code == 429) throw new Failed("limit reached (HTTP 429)");
        if (response.code != 200) throw new Failed("HTTP " + response.code);
    }

    // The timeout also bounds reading, so a server that trickles cannot hold the call.
    private static Response fetch(String url, String userAgent) throws IOException {
        long deadline = System.nanoTime() + TIMEOUT_MS * 1000000L;
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestProperty("User-Agent", userAgent);
            int code = connection.getResponseCode();
            if (code != 200) return new Response(code, "");
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            try (InputStream in = connection.getInputStream()) {
                byte[] chunk = new byte[8192];
                for (int n; (n = in.read(chunk)) > 0; ) {
                    if (body.size() + n > MAX_BYTES) throw new IOException("answer too large");
                    if (System.nanoTime() > deadline) throw new SocketTimeoutException();
                    body.write(chunk, 0, n);
                }
            }
            return new Response(code, body.toString("UTF-8"));
        } finally {
            connection.disconnect();
        }
    }
}
