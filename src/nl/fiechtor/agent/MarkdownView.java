package nl.fiechtor.agent;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.method.LinkMovementMethod;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

// One assistant reply as Markdown: commonmark-java parse (Markdown) -> our own block views and
// Spannables. This is the entry point the chat uses: MarkdownView.render(host, markdown), then
// setMarkdown(...) as a streamed reply grows. It re-parses at most every ~100 ms and rebuilds
// only blocks whose content changed, keeping unchanged views (and their scroll and selection).
// Nothing is ever interpreted as HTML or fetched as an image.
final class MarkdownView extends LinearLayout {
    private static final long REPARSE_MS = 100;

    private final MainActivity host;
    private final LinearLayout blocks;
    private final LinearLayout footer;
    private final TextView copyReply;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ArrayList<String> keys = new ArrayList<>();
    private final ArrayList<View> views = new ArrayList<>();
    private final Runnable parseRunnable = new Runnable() {
        @Override public void run() { scheduled = false; parseNow(); }
    };

    private String source = "";
    private String parsedSource = null;
    private boolean hasSource;
    private boolean scheduled;
    private boolean copyable = true;
    private long lastParseMs;

    MarkdownView(MainActivity host) {
        super(host);
        this.host = host;
        setOrientation(VERTICAL);
        blocks = new LinearLayout(host);
        blocks.setOrientation(VERTICAL);
        addView(blocks, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        footer = new LinearLayout(host);
        footer.setOrientation(HORIZONTAL);
        footer.setGravity(Gravity.END);
        copyReply = chip("Copy reply", false);
        copyReply.setOnClickListener(v -> copy("reply", source));
        footer.addView(copyReply);
        addView(footer, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        footer.setVisibility(GONE);
    }

    static MarkdownView render(MainActivity host, String markdown) {
        MarkdownView view = new MarkdownView(host);
        view.setMarkdown(markdown);
        return view;
    }

    // Text inside a turn's group has no Copy reply: it is not the reply.
    void copyable(boolean value) {
        copyable = value;
        footer.setVisibility(copyable && !source.trim().isEmpty() ? VISIBLE : GONE);
    }

    void setMarkdown(String markdown) {
        String next = markdown == null ? "" : markdown;
        if (hasSource && next.equals(source)) return;
        hasSource = true;
        source = next;
        footer.setVisibility(copyable && !source.trim().isEmpty() ? VISIBLE : GONE);
        scheduleParse();
    }

    private void scheduleParse() {
        long now = SystemClock.uptimeMillis();
        long wait = lastParseMs == 0 ? 0 : REPARSE_MS - (now - lastParseMs);
        if (wait <= 0) {
            handler.removeCallbacks(parseRunnable);
            scheduled = false;
            parseNow();
        } else if (!scheduled) {
            scheduled = true;
            handler.postDelayed(parseRunnable, wait);
        }
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        handler.removeCallbacks(parseRunnable);
        scheduled = false;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (hasSource && !source.equals(parsedSource) && !scheduled) scheduleParse();
    }

    private void parseNow() {
        lastParseMs = SystemClock.uptimeMillis();
        if (!hasSource) return;
        parsedSource = source;
        String prepared;
        try { prepared = Markdown.prepare(source); }
        catch (Throwable e) { prepared = source; }
        footer.setVisibility(prepared.trim().isEmpty() ? GONE : VISIBLE);
        List<Markdown.Block> parsed;
        String fallback = null;
        try { parsed = Markdown.parsePrepared(prepared); }
        catch (Throwable e) { parsed = null; fallback = prepared; }
        if (fallback == null && parsed.isEmpty()) fallback = "…";
        if (fallback != null) {
            ArrayList<String> newKeys = new ArrayList<>();
            newKeys.add("fallback:" + fallback);
            sync(newKeys, new ArrayList<Markdown.Block>(), fallback);
        } else {
            ArrayList<String> newKeys = new ArrayList<>();
            for (Markdown.Block block : parsed) newKeys.add(block.fingerprint);
            sync(newKeys, parsed, null);
        }
    }

    private void sync(ArrayList<String> newKeys, List<Markdown.Block> newBlocks, String fallback) {
        ArrayList<View> oldViews = new ArrayList<>(views);
        int oldSize = keys.size(), newSize = newKeys.size();
        MarkdownDiff.Plan plan = MarkdownDiff.plan(keys, newKeys);
        int prefix = plan.prefix, suffix = plan.suffix;
        for (int i = oldSize - suffix - 1; i >= prefix; i--) blocks.removeView(oldViews.get(i));
        ArrayList<View> merged = new ArrayList<>();
        for (int i = 0; i < prefix; i++) merged.add(oldViews.get(i));
        for (int i = prefix; i < newSize - suffix; i++) {
            View v = fallback != null ? plainTextView(fallback) : viewForBlock(newBlocks.get(i));
            blocks.addView(v, Math.min(i, blocks.getChildCount()));
            merged.add(v);
        }
        for (int i = oldSize - suffix; i < oldSize; i++) merged.add(oldViews.get(i));
        keys.clear();
        keys.addAll(newKeys);
        views.clear();
        views.addAll(merged);
    }

    private View plainTextView(String text) {
        TextView tv = textView(text, 15, host.FG, false);
        tv.setLineSpacing(0, 1.15f);
        tv.setTextIsSelectable(true);
        return padded(tv, 0, 2, 0, 2);
    }

    private View viewForBlock(Markdown.Block block) {
        switch (block.kind) {
            case PARAGRAPH:
                return padded(inlineView(block.inline, 15, false), 0, 2, 0, 2);
            case HEADING: {
                float sp = block.level == 1 ? 21 : block.level == 2 ? 18 : block.level == 3 ? 16 : 14.5f;
                TextView tv = inlineView(block.inline, sp, true);
                tv.setTypeface(Typeface.DEFAULT_BOLD);
                tv.setPadding(0, host.dp(7), 0, host.dp(2));
                return padded(tv, 0, 2, 0, 2);
            }
            case CODE:
                return padded(codeBlock(block.language, block.code), 0, 5, 0, 5);
            case LIST:
                return padded(listBlock(block), 0, 2, 0, 2);
            case QUOTE:
                return padded(quoteBlock(block), 0, 5, 0, 5);
            case RULE: {
                View line = new View(host);
                line.setBackgroundColor(host.LINE);
                return padded(line, 0, 8, 0, 8, host.dp(1));
            }
            case TABLE:
                return padded(tableBlock(block), 0, 5, 0, 5);
            case HTML:
                return padded(htmlBlock(block.literal), 0, 5, 0, 5);
            default:
                return new View(host);
        }
    }

    private View padded(View v, int l, int t, int r, int b) {
        return padded(v, l, t, r, b, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private View padded(View v, int l, int t, int r, int b, int height) {
        LinearLayout wrapper = new LinearLayout(host);
        wrapper.setOrientation(VERTICAL);
        wrapper.setPadding(host.dp(l), host.dp(t), host.dp(r), host.dp(b));
        wrapper.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));
        return wrapper;
    }

    private TextView inlineView(Markdown.Inline inline, float sp, boolean forceBold) {
        TextView tv = textView("", sp, host.FG, false);
        tv.setText(buildInline(inline, forceBold));
        tv.setLineSpacing(0, 1.16f);
        tv.setTextIsSelectable(true);
        tv.setMovementMethod(LinkMovementMethod.getInstance());
        tv.setHighlightColor(0x5533ffcc);
        return tv;
    }

    private CharSequence buildInline(Markdown.Inline inline, boolean forceBold) {
        SpannableStringBuilder b = new SpannableStringBuilder();
        if (inline == null) return b;
        for (Markdown.Span s : inline.spans) {
            int start = b.length();
            b.append(s.text);
            int end = b.length();
            if (start >= end) continue;
            boolean bold = s.bold || forceBold;
            if (bold && s.italic) b.setSpan(new StyleSpan(Typeface.BOLD_ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            else if (bold) b.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            else if (s.italic) b.setSpan(new StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (s.strike) b.setSpan(new StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (s.code) {
                b.setSpan(new TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                b.setSpan(new RelativeSizeSpan(0.94f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                b.setSpan(new BackgroundColorSpan(host.SUB), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (s.link != null) b.setSpan(new LinkSpan(s.link), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return b;
    }

    private final class LinkSpan extends ClickableSpan {
        final String url;
        LinkSpan(String url) { this.url = url; }
        @Override public void onClick(View widget) { showLink(url); }
        @Override public void updateDrawState(android.text.TextPaint ds) {
            ds.setColor(host.FG);
            ds.setUnderlineText(true);
        }
    }

    private void showLink(final String url) {
        host.sheet(new AlertDialog.Builder(host)
            .setTitle("Link")
            .setMessage(url)
            .setPositiveButton("Open", (d, w) -> {
                try { host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
                catch (Throwable e) { host.toast("No app could open this link"); }
            })
            .setNeutralButton("Copy", (d, w) -> copy("link", url))
            .setNegativeButton("Close", null));
    }

    private void copy(String label, String value) {
        ClipboardManager cm = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, value == null ? "" : value));
        host.toast("Copied " + label);
    }

    private View codeBlock(String language, String literal) {
        String lang = language == null || language.isEmpty() ? "code" : language;
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(VERTICAL);
        box.setBackground(host.shape(host.SUB, host.LINE, 8));

        LinearLayout header = new LinearLayout(host);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(host.dp(9), host.dp(5), host.dp(6), host.dp(4));
        TextView label = textView(lang, 11.5f, host.MUTED, false);
        label.setTypeface(Typeface.MONOSPACE);
        header.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView copy = chip("Copy", false);
        copy.setTextSize(11.5f);
        copy.setPadding(host.dp(8), host.dp(3), host.dp(8), host.dp(3));
        final String copied = literal == null ? "" : literal;
        copy.setOnClickListener(v -> copy("code", copied));
        header.addView(copy);
        box.addView(header, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView body = textView(copied, 12.5f, host.FG, false);
        body.setTypeface(Typeface.MONOSPACE);
        body.setTextIsSelectable(true);
        body.setLineSpacing(0, 1.12f);
        body.setPadding(host.dp(9), host.dp(3), host.dp(9), host.dp(9));
        body.setHorizontallyScrolling(true);
        HorizontalScrollView scroll = new HorizontalScrollView(host);
        scroll.setHorizontalScrollBarEnabled(true);
        scroll.addView(body, new HorizontalScrollView.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private View listBlock(Markdown.Block block) {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(VERTICAL);
        for (Markdown.ListItem item : block.items) {
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.TOP);
            String markerText = item.task ? (item.checked ? "\u2611" : "\u2610")
                : (block.ordered ? item.number + "." : "\u2022");
            int markerColor = item.task && item.checked ? host.GREEN : host.MUTED;
            TextView marker = textView(markerText, 15, markerColor, false);
            marker.setLineSpacing(0, 1.16f);
            marker.setGravity(Gravity.TOP | Gravity.END);
            marker.setPadding(0, host.dp(2), host.dp(6), 0);
            int markerWidth = host.dp(block.ordered ? 25 : (item.task ? 24 : 16));
            row.addView(marker, new LinearLayout.LayoutParams(markerWidth, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout content = new LinearLayout(host);
            content.setOrientation(VERTICAL);
            for (Markdown.Block child : item.blocks) {
                View v = viewForBlock(child);
                content.addView(v, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            row.addView(content, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout rowWrap = new LinearLayout(host);
            rowWrap.setOrientation(VERTICAL);
            rowWrap.setPadding(0, host.dp(1), 0, host.dp(1));
            rowWrap.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            box.addView(rowWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return box;
    }

    private View quoteBlock(Markdown.Block block) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(HORIZONTAL);
        row.setBackground(host.shape(host.PANEL, 0, 7));
        View bar = new View(host);
        bar.setBackgroundColor(host.LINE);
        row.addView(bar, new LinearLayout.LayoutParams(host.dp(3), ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout content = new LinearLayout(host);
        content.setOrientation(VERTICAL);
        content.setPadding(host.dp(10), host.dp(5), host.dp(8), host.dp(5));
        for (Markdown.Block child : block.children) {
            View v = viewForBlock(child);
            content.addView(v, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        row.addView(content, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private View tableBlock(Markdown.Block block) {
        TableLayout table = new TableLayout(host);
        // Fills the frame when the text is narrower, and scrolls sideways when it is wider.
        table.setStretchAllColumns(true);
        int maxCell = Math.round(host.getResources().getDisplayMetrics().widthPixels * 0.6f);
        for (Markdown.Row row : block.table.rows) {
            TableRow tr = new TableRow(host);
            for (Markdown.Cell cell : row.cells) {
                TextView tv = inlineView(cell.inline, 12.5f, cell.header);
                tv.setPadding(host.dp(9), host.dp(7), host.dp(9), host.dp(7));
                tv.setMaxWidth(maxCell);
                tv.setMinWidth(host.dp(64));
                if (cell.header) {
                    tv.setTypeface(Typeface.DEFAULT_BOLD);
                    tv.setBackgroundColor(host.SUB);
                }
                tr.addView(tv, new TableRow.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            if (tr.getChildCount() > 0) {
                if (table.getChildCount() > 0) {
                    View rule = new View(host);
                    rule.setBackgroundColor(host.LINE);
                    table.addView(rule, new TableLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, host.dp(1)));
                }
                table.addView(tr, new TableLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        }
        HorizontalScrollView scroll = new HorizontalScrollView(host);
        scroll.setBackground(host.shape(host.PANEL, host.LINE, 7));
        // The padding keeps the border clear of the cells; the outline rounds their corners.
        scroll.setPadding(host.dp(1), host.dp(1), host.dp(1), host.dp(1));
        scroll.setClipToOutline(true);
        scroll.setFillViewport(true);
        scroll.addView(table, new HorizontalScrollView.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private View htmlBlock(String literal) {
        TextView tv = textView(literal == null ? "" : literal, 13, host.FG, false);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setPadding(host.dp(8), host.dp(7), host.dp(8), host.dp(7));
        tv.setBackground(host.shape(host.PANEL, host.LINE, 7));
        return tv;
    }

    private TextView textView(String value, float sp, int color, boolean bold) {
        TextView t = new TextView(host);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private TextView chip(String label, boolean active) {
        TextView t = textView(label, 12.5f, active ? host.FG : host.MUTED, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(host.dp(10), host.dp(4), host.dp(10), host.dp(4));
        t.setBackground(host.shape(active ? host.SUB : host.PANEL, active ? host.FG : host.LINE, 14));
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }
}
