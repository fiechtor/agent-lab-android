package nl.fiechtor.chatproto;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.method.LinkMovementMethod;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.util.Patterns;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;

import org.commonmark.ext.gfm.strikethrough.Strikethrough;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableCell;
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
import org.commonmark.node.ListItem;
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

// commonmark-java parse -> our own block views and Spannables. No WebView, no network fetch.
final class Markdown {
    private final MainActivity host;
    private final Parser parser;
    private final int screenWidth;

    Markdown(MainActivity host) {
        this.host = host;
        this.screenWidth = host.getResources().getDisplayMetrics().widthPixels;
        this.parser = Parser.builder()
            .extensions(Arrays.asList(
                TablesExtension.create(),
                StrikethroughExtension.create(),
                TaskListItemsExtension.create()))
            .build();
    }

    private static final class Style {
        boolean bold, italic, strike, inLink;
        Style copy() {
            Style s = new Style();
            s.bold = bold; s.italic = italic; s.strike = strike; s.inLink = inLink;
            return s;
        }
    }

    private static final class Ctx {
        final boolean columnTables;
        final String keyPrefix;
        int views, blocks;
        Ctx(boolean columnTables, String keyPrefix) {
            this.columnTables = columnTables;
            this.keyPrefix = keyPrefix == null ? "" : keyPrefix;
        }
    }

    // Render one reply. Returns null when there is nothing visible.
    View render(String source, boolean columnTables, String keyPrefix) {
        String prepared = chatText(source);
        if (prepared.trim().isEmpty()) return null;
        try {
            Node doc = parser.parse(prepared);
            LinearLayout box = new LinearLayout(host);
            box.setOrientation(LinearLayout.VERTICAL);
            Ctx ctx = new Ctx(columnTables, keyPrefix);
            blocks(doc, box, ctx, 0);
            if (box.getChildCount() == 0) return null;
            return box;
        } catch (Throwable e) {
            // On any failure, show the raw Markdown as plain text.
            TextView plain = Ui.text(host, prepared, Ui.WHITE, 15);
            plain.setLineSpacing(0, 1.15f);
            plain.setTextIsSelectable(true);
            return plain;
        }
    }

    private void blocks(Node parent, LinearLayout out, Ctx ctx, int depth) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNext()) {
            block(n, out, ctx, depth);
        }
    }

    private void block(Node n, LinearLayout out, Ctx ctx, int depth) {
        if (++ctx.views > 600) throw new IllegalStateException("too many views");
        if (depth > 24) throw new IllegalStateException("too deeply nested");
        if (n instanceof Paragraph) {
            TextView tv = paragraphView((Paragraph) n, ctx, depth);
            if (tv != null) add(out, tv, 0, 2, 0, 2);
        } else if (n instanceof Heading) {
            Heading h = (Heading) n;
            SpannableStringBuilder b = new SpannableStringBuilder();
            Style st = new Style();
            st.bold = true;
            inlineChildren(h, b, ctx, depth + 1, st);
            if (b.length() == 0) return;
            float sp = h.getLevel() == 1 ? 21 : h.getLevel() == 2 ? 18 : h.getLevel() == 3 ? 16 : 14.5f;
            TextView tv = textView(b, sp);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setPadding(0, Ui.dp(host, 7), 0, Ui.dp(host, 2));
            add(out, tv, 0, 2, 0, 2);
        } else if (n instanceof FencedCodeBlock || n instanceof IndentedCodeBlock) {
            String lang, literal;
            if (n instanceof FencedCodeBlock) {
                FencedCodeBlock f = (FencedCodeBlock) n;
                lang = Ui.clean(f.getInfo() == null ? "" : f.getInfo());
                if (lang.indexOf(' ') >= 0) lang = lang.substring(0, lang.indexOf(' '));
                literal = f.getLiteral();
            } else {
                lang = "code";
                literal = ((IndentedCodeBlock) n).getLiteral();
            }
            add(out, codeBlock(lang, literal, ctx), 0, 5, 0, 5);
        } else if (n instanceof BulletList || n instanceof OrderedList) {
            add(out, listBlock((ListBlock) n, ctx, depth), 0, 2, 0, 2);
        } else if (n instanceof BlockQuote) {
            add(out, quoteBlock((BlockQuote) n, ctx, depth), 0, 5, 0, 5);
        } else if (n instanceof ThematicBreak) {
            View line = new View(host);
            line.setBackgroundColor(Ui.LINE);
            add(out, line, 0, 8, 0, 8);
            ViewGroup.LayoutParams lp = line.getLayoutParams();
            if (lp != null) lp.height = Ui.dp(host, 1);
        } else if (n instanceof HtmlBlock) {
            String literal = ((HtmlBlock) n).getLiteral();
            TextView tv = Ui.text(host, literal == null ? "" : literal, Ui.WHITE, 13);
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setTextIsSelectable(true);
            tv.setPadding(Ui.dp(host, 8), Ui.dp(host, 7), Ui.dp(host, 8), Ui.dp(host, 7));
            tv.setBackground(Ui.roundStroke(Ui.PANEL, Ui.LINE, 7, host));
            add(out, tv, 0, 5, 0, 5);
        } else if (n instanceof TableBlock) {
            if (ctx.columnTables) columnTable((TableBlock) n, out, ctx, depth);
            else gridTable((TableBlock) n, out, ctx, depth);
        } else if (n instanceof CustomBlock) {
            blocks(n, out, ctx, depth + 1);
        } else if (n instanceof CustomNode) {
            // Unknown custom inline block: render its children if any.
            blocks(n, out, ctx, depth + 1);
        }
    }

    private TextView paragraphView(Node node, Ctx ctx, int depth) {
        SpannableStringBuilder b = new SpannableStringBuilder();
        inlineChildren(node, b, ctx, depth + 1, new Style());
        if (b.length() == 0) return null;
        return textView(b, 15);
    }

    private TextView textView(SpannableStringBuilder b, float sp) {
        TextView tv = Ui.text(host, "", Ui.WHITE, sp);
        tv.setText(b);
        tv.setLineSpacing(0, 1.16f);
        tv.setTextIsSelectable(true);
        tv.setMovementMethod(LinkMovementMethod.getInstance());
        tv.setHighlightColor(0x5533ffcc);
        return tv;
    }

    private View codeBlock(String lang, String rawLiteral, Ctx ctx) {
        String literal = rawLiteral == null ? "" : rawLiteral;
        if (literal.endsWith("\n")) literal = literal.substring(0, literal.length() - 1);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.roundStroke(0xff0e1314, Ui.LINE, 8, host));

        LinearLayout header = new LinearLayout(host);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dp(host, 9), Ui.dp(host, 5), Ui.dp(host, 6), Ui.dp(host, 4));
        TextView label = Ui.text(host, lang == null || lang.isEmpty() ? "code" : lang, Ui.MUTED, 11.5f);
        label.setTypeface(Typeface.MONOSPACE);
        header.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final String copied = literal;
        final String copyLabel = lang == null || lang.isEmpty() ? "code" : lang;
        TextView copy = Ui.chip(host, "Copy", false);
        copy.setTextSize(11.5f);
        copy.setPadding(Ui.dp(host, 8), Ui.dp(host, 3), Ui.dp(host, 8), Ui.dp(host, 3));
        copy.setOnClickListener(v -> Ui.copy(host, copyLabel, copied));
        header.addView(copy);
        box.addView(header);

        TextView tv = Ui.text(host, literal, Ui.WHITE, 12.5f);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(0, 1.12f);
        tv.setPadding(Ui.dp(host, 9), Ui.dp(host, 3), Ui.dp(host, 9), Ui.dp(host, 9));
        tv.setHorizontallyScrolling(true);
        HorizontalScrollView scroll = new HorizontalScrollView(host);
        scroll.setHorizontalScrollBarEnabled(true);
        scroll.addView(tv, new HorizontalScrollView.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(scroll);
        final String key = ctx.keyPrefix + ":code:" + (ctx.blocks++);
        scroll.setOnScrollChangeListener((v, scrollX, scrollY, oldX, oldY) -> host.setHscroll(key, scrollX));
        int saved = host.hscroll(key);
        if (saved > 0) scroll.post(() -> scroll.scrollTo(saved, 0));
        return box;
    }

    private void gridTable(TableBlock tableBlock, LinearLayout out, Ctx ctx, int depth) {
        List<org.commonmark.ext.gfm.tables.TableRow> rows = new ArrayList<>();
        collectRows(tableBlock, rows);
        if (rows.isEmpty()) return;
        TableLayout table = new TableLayout(host);
        table.setBackgroundColor(Ui.PANEL);
        int rowIndex = 0;
        int maxCell = Math.round(screenWidth * 0.6f);
        for (org.commonmark.ext.gfm.tables.TableRow row : rows) {
            TableRow tr = new TableRow(host);
            boolean headerRow = false;
            for (Node c = row.getFirstChild(); c != null; c = c.getNext()) {
                if (!(c instanceof TableCell)) continue;
                TableCell cell = (TableCell) c;
                if (cell.isHeader()) headerRow = true;
                SpannableStringBuilder b = new SpannableStringBuilder();
                Style st = new Style();
                st.bold = cell.isHeader();
                inlineChildren(cell, b, ctx, depth + 1, st);
                TextView tv = textView(b, 12.5f);
                tv.setPadding(Ui.dp(host, 9), Ui.dp(host, 7), Ui.dp(host, 9), Ui.dp(host, 7));
                tv.setMaxWidth(maxCell);
                tv.setMinWidth(Ui.dp(host, 64));
                if (cell.isHeader()) {
                    tv.setTypeface(Typeface.DEFAULT_BOLD);
                    tv.setBackgroundColor(0xff263032);
                } else {
                    tv.setBackgroundColor(rowIndex % 2 == 0 ? Ui.PANEL : Ui.PANEL2);
                }
                tr.addView(tv, new TableRow.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            if (tr.getChildCount() > 0) {
                table.addView(tr, new TableLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                if (!headerRow) rowIndex++;
            }
        }
        HorizontalScrollView scroll = new HorizontalScrollView(host);
        scroll.setBackground(Ui.roundStroke(Ui.PANEL, Ui.LINE, 7, host));
        scroll.addView(table, new HorizontalScrollView.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        add(out, scroll, 0, 5, 0, 5);
        final String key = ctx.keyPrefix + ":table:" + (ctx.blocks++);
        scroll.setOnScrollChangeListener((v, scrollX, scrollY, oldX, oldY) -> host.setHscroll(key, scrollX));
        int saved = host.hscroll(key);
        if (saved > 0) scroll.post(() -> scroll.scrollTo(saved, 0));
    }

    // Variant C: every table row as a list of "column: value" lines, no horizontal scroll.
    private void columnTable(TableBlock tableBlock, LinearLayout out, Ctx ctx, int depth) {
        List<org.commonmark.ext.gfm.tables.TableRow> rows = new ArrayList<>();
        collectRows(tableBlock, rows);
        if (rows.isEmpty()) return;
        List<String> headers = new ArrayList<>();
        int firstBody = 0;
        for (org.commonmark.ext.gfm.tables.TableRow row : rows) {
            boolean header = false;
            for (Node c = row.getFirstChild(); c != null; c = c.getNext()) {
                if (c instanceof TableCell && ((TableCell) c).isHeader()) header = true;
            }
            if (header) {
                headers.clear();
                for (Node c = row.getFirstChild(); c != null; c = c.getNext()) {
                    if (c instanceof TableCell) headers.add(plainText(c).trim());
                }
                firstBody = rows.indexOf(row) + 1;
                break;
            }
        }
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.roundStroke(Ui.PANEL2, Ui.LINE, 8, host));
        box.setPadding(Ui.dp(host, 10), Ui.dp(host, 8), Ui.dp(host, 10), Ui.dp(host, 8));
        int renderedRows = 0;
        for (int r = firstBody; r < rows.size(); r++) {
            org.commonmark.ext.gfm.tables.TableRow row = rows.get(r);
            List<TableCell> cells = new ArrayList<>();
            for (Node c = row.getFirstChild(); c != null; c = c.getNext()) {
                if (c instanceof TableCell) cells.add((TableCell) c);
            }
            if (cells.isEmpty()) continue;
            if (renderedRows > 0) {
                View sep = new View(host);
                sep.setBackgroundColor(Ui.LINE);
                add(box, sep, 0, 7, 0, 7);
                ViewGroup.LayoutParams lp = sep.getLayoutParams();
                if (lp != null) lp.height = Ui.dp(host, 1);
            }
            for (int i = 0; i < cells.size(); i++) {
                SpannableStringBuilder b = new SpannableStringBuilder();
                String label = i < headers.size() && !headers.get(i).isEmpty()
                    ? headers.get(i) : "Column " + (i + 1);
                int start = b.length();
                b.append(label).append(": ");
                int end = b.length();
                b.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                b.setSpan(new ForegroundColorSpan(Ui.GREEN), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                inlineChildren(cells.get(i), b, ctx, depth + 1, new Style());
                TextView tv = textView(b, 13.5f);
                tv.setPadding(0, Ui.dp(host, 2), 0, Ui.dp(host, 2));
                box.addView(tv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            renderedRows++;
        }
        if (renderedRows == 0) return;
        add(out, box, 0, 5, 0, 5);
    }

    private void collectRows(Node node, List<org.commonmark.ext.gfm.tables.TableRow> rows) {
        for (Node c = node.getFirstChild(); c != null; c = c.getNext()) {
            if (c instanceof org.commonmark.ext.gfm.tables.TableRow) rows.add((org.commonmark.ext.gfm.tables.TableRow) c);
            else collectRows(c, rows);
        }
    }

    private View listBlock(ListBlock list, Ctx ctx, int depth) {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        boolean ordered = list instanceof OrderedList;
        int number = ordered ? ((OrderedList) list).getStartNumber() : 1;
        for (Node n = list.getFirstChild(); n != null; n = n.getNext()) {
            if (!(n instanceof ListItem)) continue;
            ListItem item = (ListItem) n;
            TaskListItemMarker taskMarker = taskMarker(item);
            boolean task = taskMarker != null;
            boolean checked = task && taskMarker.isChecked();
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);
            String markerText = task ? (checked ? "☑" : "☐")
                : (ordered ? number + "." : "•");
            TextView marker = Ui.text(host, markerText, task && checked ? Ui.GREEN : Ui.MUTED, 15);
            marker.setLineSpacing(0, 1.16f);
            marker.setGravity(Gravity.TOP | Gravity.END);
            marker.setPadding(0, Ui.dp(host, 2), Ui.dp(host, 6), 0);
            int markerWidth = Ui.dp(host, ordered ? 25 : (task ? 24 : 16));
            row.addView(marker, new LinearLayout.LayoutParams(
                markerWidth, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout content = new LinearLayout(host);
            content.setOrientation(LinearLayout.VERTICAL);
            for (Node c = item.getFirstChild(); c != null; c = c.getNext()) {
                if (c instanceof TaskListItemMarker) continue;
                if (c instanceof Paragraph) {
                    TextView tv = paragraphView(c, ctx, depth + 1);
                    if (tv != null) add(content, tv, 0, 1, 0, 1);
                } else if (c instanceof ListBlock) {
                    add(content, listBlock((ListBlock) c, ctx, depth + 1), 0, 2, 0, 1);
                } else {
                    block(c, content, ctx, depth + 1);
                }
            }
            row.addView(content, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            add(box, row, 0, 1, 0, 1);
            if (ordered) number++;
        }
        return box;
    }

    private TaskListItemMarker taskMarker(ListItem item) {
        Node first = item.getFirstChild();
        if (first instanceof TaskListItemMarker) return (TaskListItemMarker) first;
        if (first instanceof Paragraph) {
            Node inner = first.getFirstChild();
            if (inner instanceof TaskListItemMarker) return (TaskListItemMarker) inner;
        }
        return null;
    }

    private View quoteBlock(BlockQuote quote, Ctx ctx, int depth) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBackground(Ui.round(0xff151b1c, 7, host));
        View bar = new View(host);
        bar.setBackgroundColor(0xff6d8780);
        row.addView(bar, new LinearLayout.LayoutParams(Ui.dp(host, 3), ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout content = new LinearLayout(host);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Ui.dp(host, 10), Ui.dp(host, 5), Ui.dp(host, 8), Ui.dp(host, 5));
        for (Node c = quote.getFirstChild(); c != null; c = c.getNext()) {
            block(c, content, ctx, depth + 1);
        }
        row.addView(content, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private void add(LinearLayout parent, View child, int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(host, left);
        lp.topMargin = Ui.dp(host, top);
        lp.rightMargin = Ui.dp(host, right);
        lp.bottomMargin = Ui.dp(host, bottom);
        parent.addView(child, lp);
    }

    private void inlineChildren(Node parent, SpannableStringBuilder b, Ctx ctx, int depth, Style st) {
        if (depth > 32) throw new IllegalStateException("too deeply nested inline");
        for (Node n = parent.getFirstChild(); n != null; n = n.getNext()) {
            inlineNode(n, b, ctx, depth + 1, st);
        }
    }

    private void inlineNode(Node n, SpannableStringBuilder b, Ctx ctx, int depth, Style st) {
        if (n instanceof Text) {
            appendText(b, ((Text) n).getLiteral(), st);
        } else if (n instanceof SoftLineBreak) {
            int s = b.length();
            b.append(' ');
            applyStyle(b, s, b.length(), st);
        } else if (n instanceof HardLineBreak) {
            int s = b.length();
            b.append('\n');
            applyStyle(b, s, b.length(), st);
        } else if (n instanceof Code) {
            int s = b.length();
            String lit = Ui.clean(((Code) n).getLiteral());
            b.append(lit);
            int e = b.length();
            applyStyle(b, s, e, st);
            if (e > s) {
                b.setSpan(new TypefaceSpan("monospace"), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                b.setSpan(new RelativeSizeSpan(0.94f), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                b.setSpan(new BackgroundColorSpan(0xff263032), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        } else if (n instanceof Emphasis) {
            Style next = st.copy();
            next.italic = true;
            inlineChildren(n, b, ctx, depth, next);
        } else if (n instanceof StrongEmphasis) {
            Style next = st.copy();
            next.bold = true;
            inlineChildren(n, b, ctx, depth, next);
        } else if (n instanceof Strikethrough) {
            Style next = st.copy();
            next.strike = true;
            inlineChildren(n, b, ctx, depth, next);
        } else if (n instanceof Link) {
            Link link = (Link) n;
            String url = allowedUrl(link.getDestination());
            int s = b.length();
            Style next = st.copy();
            next.inLink = url != null;
            inlineChildren(n, b, ctx, depth, next);
            int e = b.length();
            if (url != null && e > s) b.setSpan(new ProtoLinkSpan(url), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        } else if (n instanceof Image) {
            Image img = (Image) n;
            String alt = plainText(img).trim();
            String label = "image: " + (alt.isEmpty() ? "image" : alt);
            int s = b.length();
            b.append(label);
            int e = b.length();
            applyStyle(b, s, e, st);
            String url = allowedUrl(img.getDestination());
            if (url != null) {
                b.setSpan(new ProtoLinkSpan(url), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        } else if (n instanceof HtmlInline) {
            int s = b.length();
            b.append(Ui.clean(((HtmlInline) n).getLiteral()));
            applyStyle(b, s, b.length(), st);
        } else if (n instanceof TaskListItemMarker) {
            boolean checked = ((TaskListItemMarker) n).isChecked();
            int s = b.length();
            b.append(checked ? "☑ " : "☐ ");
            int e = b.length();
            b.setSpan(new ForegroundColorSpan(checked ? Ui.GREEN : Ui.MUTED), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        } else if (n instanceof CustomNode) {
            if (n.getFirstChild() != null) inlineChildren(n, b, ctx, depth, st);
        } else if (n.getFirstChild() != null) {
            inlineChildren(n, b, ctx, depth, st);
        }
    }

    private void appendText(SpannableStringBuilder b, String literal, Style st) {
        if (literal == null || literal.isEmpty()) return;
        int base = b.length();
        b.append(literal);
        applyStyle(b, base, b.length(), st);
        if (st.inLink) return;
        Matcher m = Patterns.WEB_URL.matcher(literal);
        while (m.find()) {
            int start = m.start();
            int end = m.end();
            while (end > start && ".,;:!?)]}".indexOf(literal.charAt(end - 1)) >= 0) end--;
            if (end <= start) continue;
            String url = literal.substring(start, end);
            if (allowedUrl(url) == null) continue;
            b.setSpan(new ProtoLinkSpan(url), base + start, base + end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private void applyStyle(SpannableStringBuilder b, int start, int end, Style st) {
        if (start >= end) return;
        if (st.bold) b.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (st.italic) b.setSpan(new StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (st.strike) b.setSpan(new StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private String allowedUrl(String raw) {
        if (raw == null) return null;
        String url = Ui.clean(raw);
        if (url.isEmpty()) return null;
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:")) {
            return url;
        }
        return null;
    }

    private String plainText(Node node) {
        StringBuilder b = new StringBuilder();
        plainTextInto(node, b);
        return b.toString();
    }

    private void plainTextInto(Node parent, StringBuilder b) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNext()) {
            if (n instanceof Text) b.append(((Text) n).getLiteral());
            else if (n instanceof Code) b.append(((Code) n).getLiteral());
            else if (n instanceof HtmlInline) b.append(((HtmlInline) n).getLiteral());
            else if (n instanceof SoftLineBreak || n instanceof HardLineBreak) b.append(' ');
            else if (n instanceof Image) plainTextInto(n, b);
            else plainTextInto(n, b);
        }
    }

    private final class ProtoLinkSpan extends ClickableSpan {
        final String url;
        ProtoLinkSpan(String url) { this.url = url; }
        @Override public void onClick(View widget) { Ui.showLink(host, url); }
        @Override public void updateDrawState(android.text.TextPaint ds) {
            ds.setColor(Ui.GREEN);
            ds.setUnderlineText(true);
        }
    }

    // ---- Reply text preparation: hide <speak> blocks, including an unclosed trailing one ----

    private static final Pattern TAG = Pattern.compile("(?is)<speak\\b[^>]*>|</speak\\s*>");
    private static final Pattern PARTIAL = Pattern.compile("(?is)<speak\\b[^>]*$");

    static String chatText(String reply) {
        if (reply == null) return "";
        List<int[]> code = codeRanges(reply);
        Matcher m = TAG.matcher(reply);
        List<int[]> remove = new ArrayList<>();
        int open = -1;
        while (m.find()) {
            if (inside(m.start(), code)) continue;
            if (m.group().startsWith("</")) {
                if (open >= 0) {
                    remove.add(new int[]{open, m.end()});
                    open = -1;
                }
            } else {
                open = m.start();
            }
        }
        if (open >= 0) remove.add(new int[]{open, reply.length()});
        Matcher partial = PARTIAL.matcher(reply);
        if (partial.find() && !inside(partial.start(), code)) {
            remove.add(new int[]{partial.start(), reply.length()});
        }
        if (remove.isEmpty()) return reply.trim();
        Collections.sort(remove, (a, b) -> Integer.compare(a[0], b[0]));
        StringBuilder out = new StringBuilder();
        int at = 0;
        for (int[] r : remove) {
            if (r[0] > at) out.append(reply, at, r[0]);
            if (r[1] > at) at = r[1];
        }
        if (at < reply.length()) out.append(reply, at, reply.length());
        return out.toString().trim();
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
}
