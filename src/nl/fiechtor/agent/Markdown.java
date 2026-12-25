package nl.fiechtor.agent;

import org.commonmark.ext.gfm.strikethrough.Strikethrough;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.task.list.items.TaskListItemMarker;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.BulletList;
import org.commonmark.node.Code;
import org.commonmark.node.CustomBlock;
import org.commonmark.node.CustomNode;
import org.commonmark.node.Emphasis;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Link;
import org.commonmark.node.ListBlock;
import org.commonmark.node.Node;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.StrongEmphasis;
import org.commonmark.node.Text;
import org.commonmark.node.ThematicBreak;
import org.commonmark.parser.Parser;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Pure-Java Markdown parsing and untrusted-input rules for chat replies. commonmark-java parses;
// the Android view layer draws this model with its own views and Spannables. No HTML or images
// are ever interpreted or fetched.
final class Markdown {
    private static final int MAX_DEPTH = 24, MAX_VISUAL_NODES = 2000;
    private static final Parser PARSER = Parser.builder()
        .extensions(Arrays.asList(
            TablesExtension.create(),
            StrikethroughExtension.create(),
            TaskListItemsExtension.create()))
        .build();

    enum Kind { PARAGRAPH, HEADING, CODE, LIST, QUOTE, RULE, TABLE, HTML }

    static final class Span {
        final String text;
        final boolean bold, italic, strike, code;
        final String link;
        Span(String text, boolean bold, boolean italic, boolean strike, boolean code, String link) {
            this.text = text;
            this.bold = bold;
            this.italic = italic;
            this.strike = strike;
            this.code = code;
            this.link = link;
        }
    }

    static final class Inline {
        final List<Span> spans;
        Inline(List<Span> spans) { this.spans = Collections.unmodifiableList(spans); }
        String text() {
            StringBuilder b = new StringBuilder();
            for (Span s : spans) b.append(s.text);
            return b.toString();
        }
        boolean isEmpty() { return text().isEmpty(); }
    }

    static final class Cell {
        final Inline inline;
        final boolean header;
        Cell(Inline inline, boolean header) { this.inline = inline; this.header = header; }
    }

    static final class Row {
        final List<Cell> cells;
        Row(List<Cell> cells) { this.cells = Collections.unmodifiableList(cells); }
    }

    static final class Table {
        final List<Row> rows;
        Table(List<Row> rows) { this.rows = Collections.unmodifiableList(rows); }
    }

    static final class ListItem {
        final boolean task, checked;
        final int number;
        final List<Block> blocks;
        ListItem(boolean task, boolean checked, int number, List<Block> blocks) {
            this.task = task;
            this.checked = checked;
            this.number = number;
            this.blocks = Collections.unmodifiableList(blocks);
        }
    }

    static final class Block {
        final Kind kind;
        final int level;
        final Inline inline;
        final String language, code, literal;
        final boolean ordered;
        final int startNumber;
        final List<ListItem> items;
        final List<Block> children;
        final Table table;
        final String fingerprint;

        private Block(Kind kind, int level, Inline inline, String language, String code, String literal,
                boolean ordered, int startNumber, List<ListItem> items, List<Block> children, Table table) {
            this.kind = kind;
            this.level = level;
            this.inline = inline;
            this.language = language;
            this.code = code;
            this.literal = literal;
            this.ordered = ordered;
            this.startNumber = startNumber;
            this.items = items == null ? Collections.<ListItem>emptyList() : Collections.unmodifiableList(items);
            this.children = children == null ? Collections.<Block>emptyList() : Collections.unmodifiableList(children);
            this.table = table;
            this.fingerprint = fingerprint(this);
        }
        static Block paragraph(Inline inline) {
            return new Block(Kind.PARAGRAPH, 0, inline, null, null, null, false, 0, null, null, null);
        }
        static Block heading(int level, Inline inline) {
            return new Block(Kind.HEADING, level, inline, null, null, null, false, 0, null, null, null);
        }
        static Block code(String language, String code) {
            return new Block(Kind.CODE, 0, null, language == null ? "" : language, code == null ? "" : code,
                null, false, 0, null, null, null);
        }
        static Block list(boolean ordered, int startNumber, List<ListItem> items) {
            return new Block(Kind.LIST, 0, null, null, null, null, ordered, startNumber, items, null, null);
        }
        static Block quote(List<Block> children) {
            return new Block(Kind.QUOTE, 0, null, null, null, null, false, 0, null, children, null);
        }
        static Block rule() {
            return new Block(Kind.RULE, 0, null, null, null, null, false, 0, null, null, null);
        }
        static Block table(Table table) {
            return new Block(Kind.TABLE, 0, null, null, null, null, false, 0, null, null, table);
        }
        static Block html(String literal) {
            return new Block(Kind.HTML, 0, null, null, null, literal == null ? "" : literal,
                false, 0, null, null, null);
        }
    }

    private Markdown() {}

    // Parse a reply: hide <speak> blocks (including an unclosed trailing one), then commonmark
    // with GFM tables, strikethrough and task lists. Throws on excessive nesting or size; the view
    // catches every failure and shows plain text instead.
    static List<Block> parse(String markdown) {
        return parsePrepared(prepare(markdown));
    }

    static List<Block> parsePrepared(String prepared) {
        if (prepared == null) prepared = "";
        if (prepared.trim().isEmpty()) return Collections.emptyList();
        Node doc = PARSER.parse(prepared);
        ArrayList<Block> out = new ArrayList<>();
        Limits limits = new Limits();
        blocks(doc, out, 0, limits);
        return Collections.unmodifiableList(out);
    }

    private static final class Limits {
        int nodes;
        void visit(int depth) {
            if (depth > MAX_DEPTH) throw new IllegalStateException("Markdown is too deeply nested");
            if (++nodes > MAX_VISUAL_NODES) throw new IllegalStateException("Markdown has too many blocks");
        }
    }

    private static void blocks(Node parent, List<Block> out, int depth, Limits limits) {
        if (depth > MAX_DEPTH) throw new IllegalStateException("Markdown is too deeply nested");
        for (Node n = parent.getFirstChild(); n != null; n = n.getNext()) {
            if (n instanceof CustomBlock && !(n instanceof TableBlock)) {
                blocks(n, out, depth + 1, limits);
                continue;
            }
            Block b = block(n, depth, limits);
            if (b != null) out.add(b);
        }
    }

    private static Block block(Node n, int depth, Limits limits) {
        limits.visit(depth);
        if (n instanceof Paragraph) {
            Inline inline = inline(n, depth + 1, limits);
            return inline == null || inline.isEmpty() ? null : Block.paragraph(inline);
        }
        if (n instanceof Heading) {
            Inline inline = inline(n, depth + 1, limits);
            if (inline == null || inline.isEmpty()) return null;
            return Block.heading(((Heading) n).getLevel(), inline);
        }
        if (n instanceof FencedCodeBlock) {
            FencedCodeBlock f = (FencedCodeBlock) n;
            String lang = McpServers.clean(f.getInfo() == null ? "" : f.getInfo());
            int space = lang.indexOf(' ');
            if (space >= 0) lang = lang.substring(0, space);
            return Block.code(lang, codeLiteral(f.getLiteral()));
        }
        if (n instanceof IndentedCodeBlock) {
            return Block.code("", codeLiteral(((IndentedCodeBlock) n).getLiteral()));
        }
        if (n instanceof ListBlock) {
            return list((ListBlock) n, depth, limits);
        }
        if (n instanceof BlockQuote) {
            ArrayList<Block> children = new ArrayList<>();
            blocks(n, children, depth + 1, limits);
            return Block.quote(children);
        }
        if (n instanceof ThematicBreak) return Block.rule();
        if (n instanceof HtmlBlock) {
            String literal = ((HtmlBlock) n).getLiteral();
            return Block.html(McpServers.cleanResult(literal == null ? "" : literal));
        }
        if (n instanceof TableBlock) {
            ArrayList<Row> rows = new ArrayList<>();
            collectRows(n, rows, depth, limits);
            return rows.isEmpty() ? null : Block.table(new Table(rows));
        }
        return null;
    }

    private static String codeLiteral(String literal) {
        if (literal == null) return "";
        if (literal.endsWith("\n")) return literal.substring(0, literal.length() - 1);
        return literal;
    }

    private static Block list(ListBlock list, int depth, Limits limits) {
        boolean ordered = list instanceof OrderedList;
        int start = ordered ? ((OrderedList) list).getStartNumber() : 1;
        ArrayList<ListItem> items = new ArrayList<>();
        int number = start;
        for (Node n = list.getFirstChild(); n != null; n = n.getNext()) {
            if (!(n instanceof org.commonmark.node.ListItem)) continue;
            limits.visit(depth);
            org.commonmark.node.ListItem item = (org.commonmark.node.ListItem) n;
            TaskListItemMarker marker = taskMarker(item);
            ArrayList<Block> itemBlocks = new ArrayList<>();
            for (Node c = item.getFirstChild(); c != null; c = c.getNext()) {
                if (c instanceof TaskListItemMarker) continue;
                if (c instanceof CustomBlock && !(c instanceof TableBlock)) { blocks(c, itemBlocks, depth + 1, limits); continue; }
                Block b = block(c, depth + 1, limits);
                if (b != null) itemBlocks.add(b);
            }
            items.add(new ListItem(marker != null, marker != null && marker.isChecked(), ordered ? number : 0, itemBlocks));
            if (ordered) number++;
        }
        return Block.list(ordered, start, items);
    }

    private static TaskListItemMarker taskMarker(org.commonmark.node.ListItem item) {
        for (Node c = item.getFirstChild(); c != null; c = c.getNext()) {
            if (c instanceof TaskListItemMarker) return (TaskListItemMarker) c;
            if (c instanceof Paragraph) {
                for (Node p = c.getFirstChild(); p != null; p = p.getNext()) {
                    if (p instanceof TaskListItemMarker) return (TaskListItemMarker) p;
                }
            }
        }
        return null;
    }

    private static void collectRows(Node node, List<Row> rows, int depth, Limits limits) {
        if (depth > MAX_DEPTH) throw new IllegalStateException("Markdown is too deeply nested");
        for (Node c = node.getFirstChild(); c != null; c = c.getNext()) {
            if (c instanceof TableRow) {
                ArrayList<Cell> cells = new ArrayList<>();
                for (Node cell = c.getFirstChild(); cell != null; cell = cell.getNext()) {
                    if (!(cell instanceof TableCell)) continue;
                    limits.visit(depth + 1);
                    TableCell tc = (TableCell) cell;
                    Inline in = inline(cell, depth + 1, limits);
                    cells.add(new Cell(in == null ? emptyInline() : in, tc.isHeader()));
                }
                rows.add(new Row(cells));
            } else collectRows(c, rows, depth + 1, limits);
        }
    }

    private static Inline emptyInline() {
        return new Inline(Collections.<Span>emptyList());
    }

    // ---- Inline parsing ----

    private static final class Style {
        boolean bold, italic, strike, code, inLink;
        String link;
        Style copy() {
            Style s = new Style();
            s.bold = bold; s.italic = italic; s.strike = strike; s.code = code;
            s.inLink = inLink; s.link = link;
            return s;
        }
    }

    private static final class InlineBuilder {
        final ArrayList<Span> spans = new ArrayList<>();
        void add(String text, Style st) {
            if (text == null || text.isEmpty()) return;
            if (!spans.isEmpty()) {
                Span last = spans.get(spans.size() - 1);
                if (last.bold == st.bold && last.italic == st.italic && last.strike == st.strike
                        && last.code == st.code && same(last.link, st.link)) {
                    spans.set(spans.size() - 1, new Span(last.text + text, st.bold, st.italic, st.strike, st.code, st.link));
                    return;
                }
            }
            spans.add(new Span(text, st.bold, st.italic, st.strike, st.code, st.link));
        }
    }

    private static Inline inline(Node parent, int depth, Limits limits) {
        if (depth > MAX_DEPTH + 8) throw new IllegalStateException("Markdown is too deeply nested");
        InlineBuilder builder = new InlineBuilder();
        Style st = new Style();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNext()) {
            inlineNode(n, builder, depth + 1, st);
        }
        return builder.spans.isEmpty() ? null : new Inline(new ArrayList<>(builder.spans));
    }

    private static void inlineNode(Node n, InlineBuilder b, int depth, Style st) {
        if (depth > MAX_DEPTH + 8) throw new IllegalStateException("Markdown is too deeply nested");
        if (n instanceof Text) {
            appendText(b, ((Text) n).getLiteral(), st);
        } else if (n instanceof SoftLineBreak) {
            b.add(" ", st);
        } else if (n instanceof HardLineBreak) {
            b.add("\n", st);
        } else if (n instanceof Code) {
            Style next = st.copy();
            next.code = true;
            b.add(McpServers.clean(((Code) n).getLiteral()), next);
        } else if (n instanceof Emphasis) {
            Style next = st.copy();
            next.italic = true;
            children(n, b, depth + 1, next);
        } else if (n instanceof StrongEmphasis) {
            Style next = st.copy();
            next.bold = true;
            children(n, b, depth + 1, next);
        } else if (n instanceof Strikethrough) {
            Style next = st.copy();
            next.strike = true;
            children(n, b, depth + 1, next);
        } else if (n instanceof Link) {
            Link link = (Link) n;
            String url = safeUrl(link.getDestination());
            Style next = st.copy();
            if (url != null) {
                next.link = url;
                next.inLink = true;
            }
            children(n, b, depth + 1, next);
        } else if (n instanceof Image) {
            Image img = (Image) n;
            String alt = plainText(img).trim();
            String label = "image: " + (alt.isEmpty() ? "image" : alt);
            String url = safeUrl(img.getDestination());
            Style next = st.copy();
            if (url != null) next.link = url;
            b.add(label, next);
        } else if (n instanceof HtmlInline) {
            b.add(McpServers.clean(((HtmlInline) n).getLiteral()), st);
        } else if (n instanceof TaskListItemMarker) {
            // Rendered as a task-list marker by the list item, not inline again.
        } else if (n instanceof CustomNode || n.getFirstChild() != null) {
            children(n, b, depth + 1, st);
        }
    }

    private static void children(Node n, InlineBuilder b, int depth, Style st) {
        for (Node c = n.getFirstChild(); c != null; c = c.getNext()) inlineNode(c, b, depth + 1, st);
    }

    private static final Pattern BARE_URL = Pattern.compile(
        "(?i)(?:https?://|mailto:)[^\\s<>\"'`]+");

    private static void appendText(InlineBuilder b, String literal, Style st) {
        if (literal == null || literal.isEmpty()) return;
        if (st.link != null || st.inLink) {
            b.add(literal, st);
            return;
        }
        Matcher m = BARE_URL.matcher(literal);
        int at = 0;
        while (m.find()) {
            int start = m.start(), end = m.end();
            end = trimUrlEnd(literal, start, end);
            if (end <= start) continue;
            String url = safeUrl(literal.substring(start, end));
            if (url == null) continue;
            if (start > at) b.add(literal.substring(at, start), st);
            Style linked = st.copy();
            linked.link = url;
            b.add(literal.substring(start, end), linked);
            at = end;
        }
        if (at < literal.length()) b.add(literal.substring(at), st);
    }

    // Trailing sentence punctuation is not part of a bare URL; a closing parenthesis is kept
    // when it balances one inside the URL, as in https://x.example/a_(b).
    private static int trimUrlEnd(String text, int start, int end) {
        while (end > start) {
            char c = text.charAt(end - 1);
            if (".,;:!?".indexOf(c) >= 0) { end--; continue; }
            char opener = c == ')' ? '(' : c == ']' ? '[' : c == '}' ? '{' : 0;
            if (opener != 0) {
                int open = 0, close = 0;
                for (int i = start; i < end; i++) {
                    if (text.charAt(i) == opener) open++;
                    else if (text.charAt(i) == c) close++;
                }
                if (close > open) { end--; continue; }
            }
            break;
        }
        return end;
    }

    private static String plainText(Node node) {
        StringBuilder b = new StringBuilder();
        plainTextInto(node, b);
        return b.toString();
    }

    private static void plainTextInto(Node parent, StringBuilder b) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNext()) {
            if (n instanceof Text) b.append(((Text) n).getLiteral());
            else if (n instanceof Code) b.append(((Code) n).getLiteral());
            else if (n instanceof HtmlInline) b.append(((HtmlInline) n).getLiteral());
            else if (n instanceof SoftLineBreak || n instanceof HardLineBreak) b.append(' ');
            else if (n instanceof TaskListItemMarker) { /* marker is drawn by the list */ }
            else plainTextInto(n, b);
        }
    }

    // Only http, https and mailto are tappable. Invisible/bidi characters are stripped first.
    static String safeUrl(String raw) {
        if (raw == null) return null;
        String url = McpServers.clean(raw);
        if (url.isEmpty()) return null;
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:")) return url;
        return null;
    }

    private static boolean same(String a, String b) { return a == null ? b == null : a.equals(b); }

    // ---- <speak> preparation ----

    private static final Pattern SPEAK_TAG = Pattern.compile("(?is)<speak\\b[^>]*>|</speak\\s*>");
    private static final Pattern SPEAK_PARTIAL = Pattern.compile("(?is)<speak\\b[^>]*$");

    // The reply as shown in the chat: complete <speak> blocks are hidden; an unclosed trailing
    // <speak> (including a partial tag while streaming) is hidden too. Code spans are untouched.
    static String prepare(String reply) {
        if (reply == null) return "";
        List<int[]> code = codeRanges(reply);
        Matcher m = SPEAK_TAG.matcher(reply);
        List<int[]> remove = new ArrayList<>();
        List<Boolean> complete = new ArrayList<>();
        int open = -1, outerOpen = -1;
        boolean hadComplete = false;
        while (m.find()) {
            if (inside(m.start(), code)) continue;
            if (m.group().startsWith("</")) {
                if (open >= 0) {
                    int start = open;
                    // A reply that begins with an unclosed <speak> and opens another before
                    // closing hides the whole outer block; a prose mention after text stays.
                    if (outerOpen != open && blankBefore(reply, outerOpen)) start = outerOpen;
                    remove.add(new int[]{start, m.end()});
                    complete.add(Boolean.TRUE);
                    open = -1;
                    outerOpen = -1;
                    hadComplete = true;
                }
            } else {
                if (open < 0) outerOpen = m.start();
                open = m.start();
            }
        }
        if (open >= 0) {
            int start = outerOpen != open && blankBefore(reply, outerOpen) ? outerOpen : open;
            remove.add(new int[]{start, reply.length()});
            complete.add(Boolean.FALSE);
        }
        Matcher partial = SPEAK_PARTIAL.matcher(reply);
        if (partial.find() && !inside(partial.start(), code)) {
            remove.add(new int[]{partial.start(), reply.length()});
            complete.add(Boolean.FALSE);
        }
        if (remove.isEmpty()) return reply.trim();
        Collections.sort(remove, (a, b) -> Integer.compare(a[0], b[0]));
        StringBuilder out = new StringBuilder();
        int at = 0;
        for (int i = 0; i < remove.size(); i++) {
            int[] r = remove.get(i);
            if (r[0] > at) out.append(reply, at, r[0]);
            if (complete.get(i)) out.append(' ');
            if (r[1] > at) at = r[1];
        }
        if (at < reply.length()) out.append(reply, at, reply.length());
        String shown = out.toString().trim();
        if (shown.isEmpty() && hadComplete) return Voice.spokenText(reply);
        return shown;
    }

    private static boolean blankBefore(String text, int position) {
        for (int i = 0; i < position; i++) if (!Character.isWhitespace(text.charAt(i))) return false;
        return true;
    }

    private static boolean inside(int position, List<int[]> ranges) {
        for (int[] range : ranges) if (position >= range[0] && position < range[1]) return true;
        return false;
    }

    private static List<int[]> codeRanges(String text) {
        ArrayList<int[]> ranges = new ArrayList<>();
        int i = 0, n = text.length();
        while (i < n) {
            if (text.startsWith("```", i)) {
                int end = text.indexOf("```", i + 3);
                int stop = end < 0 ? n : end + 3;
                ranges.add(new int[]{i, stop});
                i = stop;
            } else if (text.charAt(i) == '`') {
                int end = text.indexOf('`', i + 1);
                if (end < 0) { i++; continue; }
                ranges.add(new int[]{i, end + 1});
                i = end + 1;
            } else i++;
        }
        return ranges;
    }

    // ---- Block fingerprints for incremental view reuse ----

    private static String fingerprint(Block b) {
        StringBuilder sb = new StringBuilder();
        append(sb, b.kind.name());
        append(sb, String.valueOf(b.level));
        append(sb, b.ordered ? "1" : "0");
        append(sb, String.valueOf(b.startNumber));
        appendInline(sb, b.inline);
        append(sb, b.language);
        append(sb, b.code);
        append(sb, b.literal);
        append(sb, String.valueOf(b.items.size()));
        for (ListItem item : b.items) {
            append(sb, (item.task ? "1" : "0") + (item.checked ? "1" : "0") + ":" + item.number);
            appendBlocks(sb, item.blocks);
        }
        appendBlocks(sb, b.children);
        if (b.table == null) append(sb, "-");
        else {
            append(sb, String.valueOf(b.table.rows.size()));
            for (Row row : b.table.rows) {
                append(sb, String.valueOf(row.cells.size()));
                for (Cell cell : row.cells) {
                    append(sb, cell.header ? "H" : "B");
                    appendInline(sb, cell.inline);
                }
            }
        }
        return sb.toString();
    }

    private static void appendBlocks(StringBuilder sb, List<Block> blocks) {
        append(sb, String.valueOf(blocks.size()));
        for (Block b : blocks) append(sb, b.fingerprint);
    }

    private static void appendInline(StringBuilder sb, Inline in) {
        if (in == null) { append(sb, "-"); return; }
        append(sb, String.valueOf(in.spans.size()));
        for (Span s : in.spans) {
            append(sb, (s.bold ? "b" : "") + (s.italic ? "i" : "") + (s.strike ? "s" : "")
                + (s.code ? "c" : "") + (s.link == null ? "" : "l" + s.link));
            append(sb, s.text);
        }
    }

    private static void append(StringBuilder sb, String value) {
        if (value == null) { sb.append("-1:"); return; }
        sb.append(value.length()).append(':').append(value).append('|');
    }
}
