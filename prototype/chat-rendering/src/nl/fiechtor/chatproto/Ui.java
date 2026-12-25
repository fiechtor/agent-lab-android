package nl.fiechtor.chatproto;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

// Shared colours, view helpers, link dialog, clipboard and full-screen tool output viewer.
final class Ui {
    static final int BG = 0xff111415, PANEL = 0xff191e20, PANEL2 = 0xff1c2325, LINE = 0xff30393b;
    static final int WHITE = 0xffeef3f1, MUTED = 0xffa0aeac, GREEN = 0xffa7e9ca, INK = 0xff142b21;
    static final int RED = 0xffffb3ae, AMBER = 0xffffd58a, BLUE = 0xff9ecbff, SELECTED = 0xff21362c;

    private Ui() {}

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
            c.getResources().getDisplayMetrics()));
    }

    static GradientDrawable round(int color, int radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    static GradientDrawable roundStroke(int color, int stroke, int radiusDp, Context c) {
        GradientDrawable d = round(color, radiusDp, c);
        d.setStroke(Math.max(1, dp(c, 1)), stroke);
        return d;
    }

    static TextView text(Context c, String s, int color, float sp) {
        TextView v = new TextView(c);
        v.setText(s);
        v.setTextColor(color);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setLineSpacing(0, 1.12f);
        v.setBackgroundColor(Color.TRANSPARENT);
        return v;
    }

    static TextView chip(Context c, String label, boolean active) {
        TextView v = text(c, label, active ? GREEN : MUTED, 12.5f);
        v.setGravity(Gravity.CENTER);
        v.setPadding(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6));
        v.setBackground(roundStroke(active ? SELECTED : PANEL, active ? GREEN : LINE, 14, c));
        v.setClickable(true);
        v.setFocusable(true);
        return v;
    }

    static void copy(Context c, String label, String value) {
        ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, value == null ? "" : value));
        Toast.makeText(c, "Copied " + label, Toast.LENGTH_SHORT).show();
    }

    static void showLink(Activity a, String url) {
        new AlertDialog.Builder(a)
            .setTitle("Link")
            .setMessage(url)
            .setPositiveButton("Open", (d, w) -> {
                try {
                    a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Throwable e) {
                    Toast.makeText(a, "No app could open this link", Toast.LENGTH_SHORT).show();
                }
            })
            .setNeutralButton("Copy", (d, w) -> copy(a, "link", url))
            .setNegativeButton("Close", null)
            .show();
    }

    // Full-screen monospace output viewer, with Copy and Close. Caps what it lays out.
    static void showOutput(Activity a, String title, String raw) {
        String text = cleanResult(raw);
        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(a, 12), dp(a, 12), dp(a, 12), dp(a, 12));

        LinearLayout header = new LinearLayout(a);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView = text(a, clean(title), WHITE, 15);
        titleView.setTypeface(Typeface.MONOSPACE);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView copy = chip(a, "Copy", true);
        copy.setOnClickListener(v -> copy(a, "output", raw));
        header.addView(copy);
        TextView close = chip(a, "Close", false);
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        closeLp.leftMargin = dp(a, 6);
        close.setOnClickListener(v -> dialog.dismiss());
        header.addView(close, closeLp);
        root.addView(header);

        TextView lineCount = text(a, countLines(text) + " lines · " + text.length() + " characters", MUTED, 11.5f);
        lineCount.setPadding(0, dp(a, 6), 0, dp(a, 6));
        root.addView(lineCount);

        String shown = text;
        if (shown.length() > 200000) {
            shown = shown.substring(0, 200000) + "\n\n… truncated for display; full text is "
                + text.length() + " characters";
        }
        TextView body = text(a, shown, WHITE, 12.5f);
        body.setTypeface(Typeface.MONOSPACE);
        body.setTextIsSelectable(true);
        body.setLineSpacing(0, 1.15f);
        ScrollView scroll = new ScrollView(a);
        scroll.setBackgroundColor(PANEL);
        scroll.setPadding(dp(a, 10), dp(a, 10), dp(a, 10), dp(a, 10));
        scroll.addView(body, new ScrollView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dialog.setContentView(root);
        dialog.show();
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(BG));
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        }
    }

    static int countLines(String s) {
        if (s == null || s.isEmpty()) return 0;
        int n = 1;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == '\n') n++;
        return n;
    }

    static String firstLine(String s) {
        if (s == null) return "";
        String value = clean(s);
        int nl = value.indexOf('\n');
        return nl < 0 ? value : value.substring(0, nl).trim();
    }

    // McpServers.clean: strip control, bidi and other invisible characters.
    static String clean(String text) { return clean(text, false); }

    static String cleanResult(String text) { return clean(text, true); }

    static String clean(String text, boolean keepLines) {
        if (text == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < text.length(); ) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            if (keepLines && (c == '\n' || c == '\t')) { b.appendCodePoint(c); continue; }
            int type = Character.getType(c);
            if (type == Character.FORMAT || type == Character.SURROGATE) continue;
            if (type == Character.CONTROL || type == Character.LINE_SEPARATOR
                || type == Character.PARAGRAPH_SEPARATOR) b.append(' ');
            else b.appendCodePoint(c);
        }
        return b.toString().trim();
    }

    static String symbol(ChatModel.Status s) {
        if (s == null) return "·";
        switch (s) {
            case PREPARING: return "⋯";
            case RUNNING: return "◌";
            case WAITING: return "◷";
            case DONE: return "✓";
            case FAILED: return "✗";
            case REFUSED: return "⊘";
            case NOT_RUN: return "–";
            default: return "·";
        }
    }

    static String word(ChatModel.Status s) {
        if (s == null) return "";
        switch (s) {
            case PREPARING: return "preparing";
            case RUNNING: return "running";
            case WAITING: return "waiting for you";
            case DONE: return "done";
            case FAILED: return "failed";
            case REFUSED: return "refused";
            case NOT_RUN: return "not run";
            default: return "";
        }
    }

    static int statusColor(ChatModel.Status s) {
        if (s == null) return MUTED;
        switch (s) {
            case RUNNING: return BLUE;
            case WAITING: return AMBER;
            case DONE: return GREEN;
            case FAILED: return RED;
            case REFUSED: return RED;
            case NOT_RUN: return AMBER;
            default: return MUTED;
        }
    }

    static SpannableStringBuilder styled(String text, int color, boolean bold, boolean mono) {
        SpannableStringBuilder b = new SpannableStringBuilder(text);
        if (text.isEmpty()) return b;
        if (bold) b.setSpan(new StyleSpan(Typeface.BOLD), 0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (mono) b.setSpan(new TypefaceSpan("monospace"), 0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new ForegroundColorSpan(color), 0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return b;
    }

    static BackgroundColorSpan bg(int color) { return new BackgroundColorSpan(color); }
}
