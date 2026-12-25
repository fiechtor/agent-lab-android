package nl.fiechtor.agent;

import java.util.*;

public class MarkdownTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual),
            message + " (expected " + expected + ", got " + actual + ")");
    }

    public static void main(String[] args) {
        blocks();
        inlineRules();
        untrustedInput();
        speakPreparation();
        limitsAndFingerprints();
        System.out.println("MarkdownTest: " + checks + " checks passed.");
    }

    static List<Markdown.Block> parse(String text) { return Markdown.parse(text); }

    static Markdown.Block first(List<Markdown.Block> blocks, Markdown.Kind kind) {
        for (Markdown.Block b : blocks) if (b.kind == kind) return b;
        throw new AssertionError("missing block " + kind + " in " + blocks.size());
    }

    static String text(Markdown.Inline inline) { return inline == null ? "" : inline.text(); }

    static Markdown.Span linkSpan(Markdown.Inline inline, String link) {
        if (inline == null) return null;
        for (Markdown.Span s : inline.spans) if (link.equals(s.link)) return s;
        return null;
    }

    static List<Markdown.Span> allSpans(List<Markdown.Block> blocks) {
        ArrayList<Markdown.Span> out = new ArrayList<>();
        collectSpans(blocks, out);
        return out;
    }

    static void collectSpans(List<Markdown.Block> blocks, List<Markdown.Span> out) {
        for (Markdown.Block b : blocks) {
            if (b.inline != null) out.addAll(b.inline.spans);
            if (b.items != null) for (Markdown.ListItem item : b.items) collectSpans(item.blocks, out);
            if (b.children != null) collectSpans(b.children, out);
            if (b.table != null) for (Markdown.Row row : b.table.rows)
                for (Markdown.Cell cell : row.cells) out.addAll(cell.inline.spans);
        }
    }

    static void blocks() {
        List<Markdown.Block> doc = parse(
            "# Title\n\nParagraph &amp; text\n\n## Sub\n\n- one\n- two\n\n3. third\n4. fourth\n\n"
            + "- [x] done\n- [ ] open\n\n> quote\n> line\n\n---\n\n```python\nprint('hi')\n```\n\n"
            + "    indented\n\n| A | B |\n|---|---|\n| 1 | 2 |\n\n<div>raw</div>\n");
        check(doc.size() >= 11, "all block kinds parsed: " + doc.size());
        Markdown.Block h1 = doc.get(0);
        equal(Markdown.Kind.HEADING, h1.kind, "heading kind");
        equal(1, h1.level, "h1 level");
        equal("Title", text(h1.inline), "heading text");
        Markdown.Block para = doc.get(1);
        equal(Markdown.Kind.PARAGRAPH, para.kind, "paragraph kind");
        equal("Paragraph & text", text(para.inline), "entity decoded in text");
        Markdown.Block lists = first(doc, Markdown.Kind.LIST);
        equal(false, lists.ordered, "bullet list unordered");
        equal(2, lists.items.size(), "two bullets");
        equal("one", text(lists.items.get(0).blocks.get(0).inline), "first bullet text");
        boolean foundOrdered = false, foundTask = false;
        for (Markdown.Block b : doc) {
            if (b.kind == Markdown.Kind.LIST && b.ordered) {
                foundOrdered = true;
                equal(3, b.startNumber, "ordered list start");
                equal(3, b.items.get(0).number, "first ordered number");
                equal(4, b.items.get(1).number, "second ordered number");
            }
            if (b.kind == Markdown.Kind.LIST && b.items.get(0).task) {
                foundTask = true;
                check(b.items.get(0).checked, "checked task item");
                check(!b.items.get(1).checked, "unchecked task item");
                equal("done", text(b.items.get(0).blocks.get(0).inline), "task text has no duplicate marker");
            }
        }
        check(foundOrdered && foundTask, "ordered and task lists parsed");
        Markdown.Block quote = first(doc, Markdown.Kind.QUOTE);
        equal(1, quote.children.size(), "quote has one paragraph");
        equal("quote line", text(quote.children.get(0).inline), "quote soft break");
        Markdown.Block rule = first(doc, Markdown.Kind.RULE);
        check(rule != null, "thematic break parsed");
        Markdown.Block code = first(doc, Markdown.Kind.CODE);
        equal("python", code.language, "fenced language");
        equal("print('hi')", code.code, "fenced code literal");
        boolean indented = false;
        for (Markdown.Block b : doc) if (b.kind == Markdown.Kind.CODE && b.code.equals("indented")) indented = true;
        check(indented, "indented code parsed");
        Markdown.Block table = first(doc, Markdown.Kind.TABLE);
        equal(2, table.table.rows.size(), "table rows");
        equal(2, table.table.rows.get(0).cells.size(), "table columns");
        check(table.table.rows.get(0).cells.get(0).header, "header cell flagged");
        equal("A", text(table.table.rows.get(0).cells.get(0).inline), "header text");
        equal("2", text(table.table.rows.get(1).cells.get(1).inline), "body cell text");
        Markdown.Block html = first(doc, Markdown.Kind.HTML);
        equal("<div>raw</div>", html.literal, "html block kept literal");
    }

    static void inlineRules() {
        List<Markdown.Block> doc = parse(
            "**bold** *italic* ~~gone~~ `code` [site](https://example.com/a) "
            + "and https://bare.example/x. Plus <b>raw</b>.");
        Markdown.Inline inline = doc.get(0).inline;
        equal("bold italic gone code site and https://bare.example/x. Plus <b>raw</b>.", text(inline),
            "inline plain text");
        Markdown.Span bold = null, italic = null, strike = null, code = null;
        for (Markdown.Span s : inline.spans) {
            if ("bold".equals(s.text) && s.bold) bold = s;
            if ("italic".equals(s.text) && s.italic) italic = s;
            if ("gone".equals(s.text) && s.strike) strike = s;
            if ("code".equals(s.text) && s.code) code = s;
        }
        check(bold != null && italic != null && strike != null && code != null, "inline styles parsed");
        check(linkSpan(inline, "https://example.com/a") != null, "explicit https link is a link");
        check(linkSpan(inline, "https://bare.example/x") != null, "bare https url is a link");
        check(linkSpan(inline, "https://example.com/a") != null, "punctuation trimmed from bare url?");
        boolean html = false;
        for (Markdown.Span s : inline.spans) if (s.text.contains("<b>raw</b>")) html = true;
        check(html, "html inline is literal text");

        List<Markdown.Block> mixed = parse("**bold *both*** `x`");
        Markdown.Inline mi = mixed.get(0).inline;
        boolean both = false;
        for (Markdown.Span s : mi.spans) if (s.bold && s.italic) both = true;
        check(both, "nested bold and italic combine");
    }

    static void untrustedInput() {
        for (String scheme : new String[]{"javascript:alert(1)", "data:text/html,x", "file:///etc/passwd", "vbscript:msgbox"}) {
            List<Markdown.Block> doc = parse("[click](" + scheme + ")");
            Markdown.Inline in = doc.get(0).inline;
            equal("click", text(in), "unsafe link label stays text");
            check(linkSpan(in, scheme) == null, "unsafe scheme is not tappable: " + scheme);
            boolean anyLink = false;
            for (Markdown.Span s : in.spans) if (s.link != null) anyLink = true;
            check(!anyLink, "no link span for unsafe scheme: " + scheme);
        }
        for (String safe : new String[]{"http://example.com", "https://example.com/x", "mailto:a@example.com"}) {
            List<Markdown.Block> doc = parse("[x](" + safe + ")");
            check(linkSpan(doc.get(0).inline, safe) != null, "allowed scheme tappable: " + safe);
        }
        // Invisible and bidi characters are stripped from link targets.
        List<Markdown.Block> bidi = parse("[x](https://example.com/\u202Eabc\u200Bz)");
        Markdown.Span linked = null;
        for (Markdown.Span s : bidi.get(0).inline.spans) if (s.link != null) linked = s;
        check(linked != null, "bidi link still tappable after cleaning");
        equal("https://example.com/abcz", linked.link, "bidi and zero-width stripped from target");
        // Images are never fetched: a literal label and only a sanitized tappable target.
        List<Markdown.Block> image = parse("![chart](https://example.com/c.png?d=secret)");
        Markdown.Inline ii = image.get(0).inline;
        equal("image: chart", text(ii), "image shown as literal label");
        check(linkSpan(ii, "https://example.com/c.png?d=secret") != null, "safe image address is a link");
        List<Markdown.Block> badImage = parse("![x](javascript:alert(1))");
        equal("image: x", text(badImage.get(0).inline), "unsafe image stays text");
        for (Markdown.Span s : allSpans(badImage)) check(s.link == null, "unsafe image target not linked");
        // Bare javascript text is never linked.
        List<Markdown.Block> plain = parse("javascript:alert(1) and http://ok.example/a");
        Markdown.Inline pi = plain.get(0).inline;
        check(linkSpan(pi, "http://ok.example/a") != null, "bare http linked");
        boolean js = false;
        for (Markdown.Span s : pi.spans) if (s.link != null && s.link.startsWith("javascript")) js = true;
        check(!js, "bare javascript not linked");
        // Raw HTML blocks and inline HTML are shown as text, not interpreted.
        List<Markdown.Block> html = parse("Hello <script>alert(1)</script> <img src=x>");
        equal("Hello <script>alert(1)</script> <img src=x>", text(html.get(0).inline), "html inline literal");
    }

    static void speakPreparation() {
        equal("Sure.", Markdown.prepare("Sure.\n<speak>I saved it.</speak>"), "complete speak block hidden");
        equal("I saved it.", Markdown.prepare("<speak>I saved it.</speak>"), "only speak block falls back to spoken words");
        equal("Hello.", Markdown.prepare("Hello. <speak>not closed yet"), "unclosed trailing speak hidden");
        equal("Hello.", Markdown.prepare("Hello. <speak"), "partial trailing speak tag hidden");
        equal("Hello.", Markdown.prepare("Hello. <SPEAK class=\"x\">still going"), "unclosed speak with attributes hidden");
        equal("Use `<speak>` and ```<speak>x```.", Markdown.prepare("Use `<speak>` and ```<speak>x```."),
            "speak in code untouched");
        equal("I said <speak> in prose, then", Markdown.prepare("I said <speak> in prose, then <speak>Real words.</speak>"),
            "lone prose tag before a real block stays");
        equal("", Markdown.prepare(""), "empty reply");
        equal("", Markdown.prepare(null), "null reply");
        check(parse("Before <speak>hidden</speak> After").get(0).inline.text().contains("hidden") == false,
            "parsed document hides speak too");
    }

    static void limitsAndFingerprints() {
        List<Markdown.Block> a = parse("# One\n\nTwo **three**");
        List<Markdown.Block> b = parse("# One\n\nTwo **three**");
        equal(a.get(0).fingerprint, b.get(0).fingerprint, "same block same fingerprint");
        equal(a.get(1).fingerprint, b.get(1).fingerprint, "same inline same fingerprint");
        check(!a.get(1).fingerprint.equals(parse("Two **four**").get(0).fingerprint), "changed block changes fingerprint");

        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 40; i++) deep.append("> ");
        deep.append("too deep");
        boolean threw = false;
        try { parse(deep.toString()); } catch (IllegalStateException e) { threw = true; }
        check(threw, "deep nesting rejected for plain-text fallback");

        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 900; i++) many.append("Paragraph ").append(i).append("\n\n");
        threw = false;
        try { parse(many.toString()); } catch (IllegalStateException e) { threw = true; }
        check(threw, "too many blocks rejected for plain-text fallback");

        List<Markdown.Block> empty = parse("   ");
        equal(0, empty.size(), "blank has no blocks");
    }
}
