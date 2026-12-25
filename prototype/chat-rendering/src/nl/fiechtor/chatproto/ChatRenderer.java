package nl.fiechtor.chatproto;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

// Draws one turn in variant A (lines), B (answer first) or C (cards).
final class ChatRenderer {
    private final MainActivity host;
    private final Markdown markdown;
    private final int screenWidth;

    ChatRenderer(MainActivity host, Markdown markdown) {
        this.host = host;
        this.markdown = markdown;
        this.screenWidth = host.getResources().getDisplayMetrics().widthPixels;
    }

    View renderTurn(ChatModel.Turn t, String variant, boolean showThinking) {
        if (t.owner) return ownerBubble(t, variant);
        if ("A".equals(variant)) return linesAssistant(t, showThinking);
        if ("B".equals(variant)) return answerFirstAssistant(t, showThinking);
        return cardsAssistant(t, showThinking);
    }

    private int dp(float v) { return Ui.dp(host, v); }

    private LinearLayout frame(int left, int top, int right, int bottom) {
        LinearLayout out = new LinearLayout(host);
        out.setOrientation(LinearLayout.VERTICAL);
        out.setPadding(dp(left), dp(top), dp(right), dp(bottom));
        out.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return out;
    }

    private void addFull(LinearLayout out, View v, int top, int bottom) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(top);
        lp.bottomMargin = dp(bottom);
        out.addView(v, lp);
    }

    // ---- Owner message bubble (all variants) ----

    private View ownerBubble(ChatModel.Turn t, String variant) {
        LinearLayout outer = frame(12, 3, 12, "B".equals(variant) ? 18 : 6);
        outer.setGravity(Gravity.END);
        TextView bubble = Ui.text(host, t.text == null ? "" : t.text, Ui.WHITE, 15);
        bubble.setLineSpacing(0, 1.15f);
        bubble.setTextIsSelectable(true);
        bubble.setPadding(dp(12), dp(9), dp(12), dp(9));
        bubble.setBackground(Ui.roundStroke(Ui.SELECTED, 0xff315345, 16, host));
        bubble.setMaxWidth(Math.round(screenWidth * 0.82f));
        outer.addView(bubble, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return outer;
    }

    // ---- Variant A: lines ----

    private View linesAssistant(ChatModel.Turn t, boolean showThinking) {
        LinearLayout out = frame(12, 2, 12, 6);
        renderStraightParts(out, t, showThinking, false);
        return out;
    }

    private void renderStraightParts(LinearLayout out, ChatModel.Turn t, boolean showThinking,
            boolean inGroup) {
        if (t.error) {
            addFull(out, errorView(t, true), 4, 4);
            return;
        }
        for (ChatModel.Part p : t.parts) addPartA(out, t, p, showThinking);
        if (t.stopped) addFull(out, stoppedView(), 4, 2);
    }

    private void addPartA(LinearLayout out, ChatModel.Turn t, ChatModel.Part p, boolean showThinking) {
        if ("thinking".equals(p.kind)) {
            View v = thinkingAB(p, showThinking);
            if (v != null) addFull(out, v, 2, 2);
        } else if ("text".equals(p.kind)) {
            if (p.text == null || p.text.trim().isEmpty()) return;
            View md = markdown.render(p.text, false, p.id);
            if (md == null) return;
            addFull(out, md, 4, 4);
            if (isLastAnswerPart(t, p)) addCopyMarkdown(out, p.text);
        } else if (p.isCall()) {
            addFull(out, callLine(p), 0, 0);
            if (host.isCallExpanded(p.id)) addFull(out, callDetail(p), 3, 5);
        }
    }

    private boolean isLastAnswerPart(ChatModel.Turn t, ChatModel.Part p) {
        if (!"text".equals(p.kind)) return false;
        int idx = t.parts.indexOf(p);
        for (int i = idx + 1; i < t.parts.size(); i++) {
            String k = t.parts.get(i).kind;
            if ("text".equals(k) || "call".equals(k)) return false;
        }
        return true;
    }

    private void addCopyMarkdown(LinearLayout out, String source) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        TextView copy = Ui.text(host, "Copy Markdown", Ui.GREEN, 11.5f);
        copy.setPadding(dp(6), dp(4), dp(6), dp(4));
        copy.setClickable(true);
        copy.setOnClickListener(v -> Ui.copy(host, "Markdown", source));
        row.addView(copy);
        addFull(out, row, 0, 2);
    }

    // ---- Thinking (A/B collapsed line, C live 3-line peek then collapsed line) ----

    private View thinkingAB(ChatModel.Part p, boolean showThinking) {
        if (!showThinking || p.redacted) return null;
        boolean hasText = p.text != null && !p.text.trim().isEmpty();
        if (p.ended && !hasText) return null;
        boolean expanded = host.isThinkingExpanded(p.id);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        String label = (expanded ? "▾ " : "▸ ")
            + (p.ended ? "Thought" : "Thinking… " + Math.max(0, p.seconds) + " s");
        TextView line = Ui.text(host, label, Ui.MUTED, 13);
        line.setPadding(dp(2), dp(5), dp(2), dp(5));
        line.setClickable(true);
        line.setOnClickListener(v -> host.toggleThinking(p.id));
        box.addView(line, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (expanded) {
            TextView body = Ui.text(host, hasText ? Ui.cleanResult(p.text) : "…", Ui.MUTED, 13);
            body.setLineSpacing(0, 1.15f);
            body.setTextIsSelectable(true);
            body.setPadding(dp(9), dp(7), dp(9), dp(7));
            body.setBackground(Ui.round(0xff141a1b, 6, host));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(1);
            lp.bottomMargin = dp(3);
            box.addView(body, lp);
        }
        return box;
    }

    private View thinkingC(ChatModel.Part p, boolean showThinking) {
        if (!showThinking || p.redacted) return null;
        boolean hasText = p.text != null && !p.text.trim().isEmpty();
        if (p.ended && !hasText) return null;
        boolean expanded = host.isThinkingExpanded(p.id);
        boolean live = !p.ended;
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        if (live && !expanded) {
            box.setBackground(Ui.round(0xff141a1b, 7, host));
            box.setPadding(dp(9), dp(6), dp(9), dp(7));
            TextView label = Ui.text(host, "Thinking… " + Math.max(0, p.seconds) + " s", Ui.MUTED, 12);
            box.addView(label);
            String tail = lastLines(p.text, 3);
            TextView body = Ui.text(host, tail.isEmpty() ? "…" : tail, Ui.MUTED, 12.5f);
            body.setLineSpacing(0, 1.15f);
            body.setPadding(0, dp(2), 0, 0);
            box.addView(body);
            box.setClickable(true);
            box.setOnClickListener(v -> host.toggleThinking(p.id));
            return box;
        }
        String label = expanded
            ? (live ? "▾ Thinking… " + Math.max(0, p.seconds) + " s" : "▾ Thought")
            : "▸ Thought";
        TextView line = Ui.text(host, label, Ui.MUTED, 13);
        line.setPadding(dp(2), dp(5), dp(2), dp(5));
        line.setClickable(true);
        line.setOnClickListener(v -> host.toggleThinking(p.id));
        box.addView(line, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (expanded) {
            TextView body = Ui.text(host, hasText ? Ui.cleanResult(p.text) : "…", Ui.MUTED, 13);
            body.setLineSpacing(0, 1.15f);
            body.setTextIsSelectable(true);
            body.setPadding(dp(9), dp(7), dp(9), dp(7));
            body.setBackground(Ui.round(0xff141a1b, 6, host));
            box.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return box;
    }

    private static String lastLines(String text, int count) {
        if (text == null || text.trim().isEmpty()) return "";
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) end--;
        int start = end;
        int lines = 0;
        for (int i = end - 1; i >= 0; i--) {
            if (text.charAt(i) == '\n') {
                lines++;
                if (lines >= count) { start = i + 1; break; }
            }
            start = i;
        }
        return Ui.cleanResult(text.substring(start, end));
    }

    // ---- Tool call line and expanded detail (A/B) ----

    private void appendSpan(SpannableStringBuilder b, String text, int color, boolean bold, boolean mono) {
        if (text == null || text.isEmpty()) return;
        int start = b.length();
        b.append(text);
        int end = b.length();
        if (bold) b.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (mono) b.setSpan(new TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private TextView callLine(ChatModel.Part p) {
        boolean expanded = host.isCallExpanded(p.id);
        SpannableStringBuilder b = new SpannableStringBuilder();
        appendSpan(b, expanded ? "▾ " : "▸ ", Ui.MUTED, false, false);
        appendSpan(b, Ui.symbol(p.status) + " " + Ui.word(p.status), Ui.statusColor(p.status), true, false);
        appendSpan(b, "  ", Ui.MUTED, false, false);
        appendSpan(b, Ui.clean(p.tool), Ui.WHITE, false, true);
        if (p.summary != null && !p.summary.trim().isEmpty()) {
            appendSpan(b, " · " + Ui.clean(p.summary), Ui.MUTED, false, false);
        }
        if (needsReasonOnLine(p) && p.reason != null && !p.reason.trim().isEmpty()) {
            appendSpan(b, " — " + Ui.firstLine(p.reason), Ui.statusColor(p.status), false, false);
        }
        TextView line = Ui.text(host, "", Ui.WHITE, 13.5f);
        line.setText(b);
        line.setLineSpacing(0, 1.15f);
        line.setPadding(dp(2), dp(5), dp(2), dp(5));
        line.setClickable(true);
        line.setOnClickListener(v -> host.toggleCall(p.id));
        if (p.status == ChatModel.Status.WAITING) {
            line.setBackground(Ui.round(0x181f1e14, 5, host));
        }
        return line;
    }

    private boolean needsReasonOnLine(ChatModel.Part p) {
        return p.status == ChatModel.Status.FAILED || p.status == ChatModel.Status.REFUSED
            || p.status == ChatModel.Status.NOT_RUN;
    }

    private View callDetail(ChatModel.Part p) {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.roundStroke(Ui.PANEL, Ui.LINE, 7, host));
        box.setPadding(dp(10), dp(8), dp(10), dp(8));
        if (p.status == ChatModel.Status.WAITING) {
            addSection(box, "Confirmation", "Waiting for your decision in the confirmation sheet.",
                Ui.AMBER, false);
        }
        String args = p.args == null || p.args.trim().isEmpty()
            ? (p.status == ChatModel.Status.PREPARING ? "(streaming…)" : "(no arguments)")
            : Ui.cleanResult(p.args);
        addSection(box, "Arguments", args, Ui.WHITE, true);
        if (needsReasonOnLine(p) && p.reason != null && !p.reason.trim().isEmpty()) {
            addSection(box, "Reason", Ui.cleanResult(p.reason), Ui.statusColor(p.status), false);
        }
        if (p.output != null && !p.output.isEmpty()) {
            addOutputSection(box, p, 8, 600);
        }
        return box;
    }

    private void addSection(LinearLayout box, String title, String value, int color, boolean mono) {
        TextView label = Ui.text(host, title, Ui.MUTED, 11);
        label.setPadding(0, dp(1), 0, dp(2));
        box.addView(label);
        TextView body = Ui.text(host, value == null ? "" : value, color, 12.5f);
        if (mono) body.setTypeface(Typeface.MONOSPACE);
        body.setLineSpacing(0, 1.12f);
        body.setTextIsSelectable(true);
        body.setPadding(0, 0, 0, dp(5));
        box.addView(body);
    }

    private void addOutputSection(LinearLayout box, ChatModel.Part p, int maxLines, int maxChars) {
        Preview preview = preview(p.output, maxLines, maxChars);
        addSection(box, "Output", preview.shown, Ui.WHITE, true);
        if (preview.truncated) {
            TextView all = Ui.text(host, "Show all (" + preview.totalLines + " lines)", Ui.GREEN, 12);
            all.setPadding(dp(2), dp(2), dp(2), dp(4));
            all.setClickable(true);
            all.setOnClickListener(v -> Ui.showOutput(host,
                Ui.clean(p.tool) + (p.summary.isEmpty() ? "" : " · " + Ui.clean(p.summary)), p.output));
            box.addView(all);
        }
    }

    private static final class Preview {
        String shown;
        boolean truncated;
        int totalLines;
    }

    private Preview preview(String raw, int maxLines, int maxChars) {
        Preview pr = new Preview();
        String text = Ui.cleanResult(raw);
        int totalLines = Ui.countLines(text);
        int limit = Math.min(text.length(), maxChars);
        int end = limit;
        int lines = 1;
        for (int i = 0; i < limit; i++) {
            if (text.charAt(i) == '\n') {
                if (lines >= maxLines) { end = i; break; }
                lines++;
            }
        }
        pr.shown = text.substring(0, Math.max(0, end));
        pr.totalLines = totalLines;
        pr.truncated = end < text.length();
        return pr;
    }

    // ---- Variant B: answer first ----

    private View answerFirstAssistant(ChatModel.Turn t, boolean showThinking) {
        LinearLayout out = frame(12, 2, 12, 18);
        if (t.error) {
            addFull(out, errorView(t, true), 4, 4);
            return out;
        }
        int lastCall = -1;
        for (int i = 0; i < t.parts.size(); i++) {
            if (t.parts.get(i).isCall()) lastCall = i;
        }
        if (lastCall < 0) {
            for (ChatModel.Part p : t.parts) addPartA(out, t, p, showThinking);
        } else {
            List<ChatModel.Part> group = new ArrayList<>();
            List<ChatModel.Part> after = new ArrayList<>();
            for (int i = 0; i < t.parts.size(); i++) {
                ChatModel.Part p = t.parts.get(i);
                if (i > lastCall && "text".equals(p.kind)) after.add(p);
                else group.add(p);
            }
            if (!group.isEmpty()) addFull(out, groupView(t, group, showThinking), 2, 8);
            for (ChatModel.Part p : after) addPartA(out, t, p, showThinking);
        }
        if (t.stopped) addFull(out, stoppedView(), 4, 2);
        return out;
    }

    private View groupView(ChatModel.Turn t, List<ChatModel.Part> parts, boolean showThinking) {
        int calls = 0, failed = 0, refused = 0, notRun = 0;
        boolean waiting = false, live = false;
        ChatModel.Part current = null;
        for (ChatModel.Part p : parts) {
            if (p.isCall()) {
                calls++;
                if (p.status == ChatModel.Status.WAITING) waiting = true;
                if (p.status == ChatModel.Status.FAILED) failed++;
                if (p.status == ChatModel.Status.REFUSED) refused++;
                if (p.status == ChatModel.Status.NOT_RUN) notRun++;
                if (!p.terminal()) { live = true; current = p; }
            } else if ("thinking".equals(p.kind) || "text".equals(p.kind)) {
                if (!p.ended) { live = true; current = p; }
            }
        }
        boolean attention = waiting || failed > 0 || refused > 0 || notRun > 0;
        Boolean override = host.groupOverride(t.id);
        boolean open = override != null ? override : attention;
        String prefix = open ? "▾ " : "▸ ";
        String summary;
        int color;
        if (waiting) {
            summary = "Waiting for you";
            if (failed > 0) summary += " · " + failed + " failed";
            if (refused > 0) summary += " · " + refused + " refused";
            if (notRun > 0) summary += " · " + notRun + " not run";
            summary += " · " + calls + (calls == 1 ? " step" : " steps");
            color = Ui.AMBER;
        } else if (live) {
            summary = "Working";
            if (current != null && current.isCall()) {
                summary += " · " + Ui.word(current.status) + " " + Ui.clean(current.tool);
            } else if (current != null && "thinking".equals(current.kind)) {
                summary += " · thinking";
            } else {
                summary += " · writing";
            }
            if (failed > 0) summary += " · " + failed + " failed";
            if (refused > 0) summary += " · " + refused + " refused";
            if (notRun > 0) summary += " · " + notRun + " not run";
            if (calls > 0) summary += " · " + calls + (calls == 1 ? " step" : " steps");
            color = (failed > 0 || refused > 0 || notRun > 0) ? Ui.RED : Ui.BLUE;
        } else {
            StringBuilder sb = new StringBuilder("Worked · ");
            sb.append(calls).append(calls == 1 ? " step" : " steps");
            if (failed > 0) sb.append(" · ").append(failed).append(" failed");
            if (refused > 0) sb.append(" · ").append(refused).append(" refused");
            if (notRun > 0) sb.append(" · ").append(notRun).append(" not run");
            summary = sb.toString();
            color = (failed > 0 || refused > 0 || notRun > 0) ? Ui.RED : Ui.MUTED;
        }
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.roundStroke(Ui.PANEL, Ui.LINE, 10, host));
        TextView header = Ui.text(host, prefix + summary, color, 13);
        header.setPadding(dp(10), dp(8), dp(10), dp(8));
        header.setClickable(true);
        header.setOnClickListener(v -> host.toggleGroup(t.id, open));
        box.addView(header, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (open) {
            LinearLayout content = new LinearLayout(host);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(dp(10), 0, dp(10), dp(8));
            for (ChatModel.Part p : parts) {
                if (p.isCall()) {
                    addFull(content, callLine(p), 0, 0);
                    if (host.isCallExpanded(p.id)) addFull(content, callDetail(p), 3, 4);
                } else if ("thinking".equals(p.kind)) {
                    View v = thinkingAB(p, showThinking);
                    if (v != null) addFull(content, v, 2, 2);
                } else if ("text".equals(p.kind)) {
                    if (p.text == null || p.text.trim().isEmpty()) continue;
                    View md = markdown.render(p.text, false, p.id);
                    if (md != null) addFull(content, md, 3, 3);
                }
            }
            box.addView(content);
        } else if (live && current != null) {
            LinearLayout content = new LinearLayout(host);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(dp(10), 0, dp(10), dp(8));
            if (current.isCall()) addFull(content, callLine(current), 0, 0);
            else if ("thinking".equals(current.kind)) {
                View v = thinkingAB(current, showThinking);
                if (v != null) content.addView(v);
            } else if ("text".equals(current.kind) && current.text != null && !current.text.trim().isEmpty()) {
                View md = markdown.render(current.text, false, current.id);
                if (md != null) content.addView(md);
            }
            box.addView(content);
        }
        LinearLayout wrapper = new LinearLayout(host);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.addView(box);
        return wrapper;
    }

    // ---- Variant C: bubbles and cards ----

    private View cardsAssistant(ChatModel.Turn t, boolean showThinking) {
        LinearLayout outer = frame(10, 3, 10, 10);
        outer.setGravity(Gravity.START);
        LinearLayout bubble = new LinearLayout(host);
        bubble.setOrientation(LinearLayout.VERTICAL);
        boolean err = t.error;
        bubble.setBackground(Ui.roundStroke(err ? 0xff241a1b : Ui.PANEL,
            err ? 0xff6f3a3a : Ui.LINE, 16, host));
        bubble.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.rightMargin = dp(26);
        outer.addView(bubble, blp);
        if (err) {
            bubble.addView(errorContent(t));
            return outer;
        }
        for (ChatModel.Part p : t.parts) addPartC(bubble, t, p, showThinking);
        if (t.stopped) addFull(bubble, stoppedView(), 4, 0);
        return outer;
    }

    private void addPartC(LinearLayout bubble, ChatModel.Turn t, ChatModel.Part p, boolean showThinking) {
        if ("thinking".equals(p.kind)) {
            View v = thinkingC(p, showThinking);
            if (v != null) addFull(bubble, v, 3, 4);
        } else if ("text".equals(p.kind)) {
            if (p.text == null || p.text.trim().isEmpty()) return;
            View md = markdown.render(p.text, true, p.id);
            if (md != null) addFull(bubble, md, 3, 3);
            if (isLastAnswerPart(t, p)) addCopyMarkdown(bubble, p.text);
        } else if (p.isCall()) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(3);
            lp.bottomMargin = dp(8);
            bubble.addView(callCard(p), lp);
        }
    }

    private View callCard(ChatModel.Part p) {
        LinearLayout card = new LinearLayout(host);
        card.setOrientation(LinearLayout.VERTICAL);
        int border = (p.status == ChatModel.Status.WAITING || p.status == ChatModel.Status.FAILED
            || p.status == ChatModel.Status.REFUSED) ? Ui.statusColor(p.status) : Ui.LINE;
        card.setBackground(Ui.roundStroke(0xff1c2325, border, 10, host));
        card.setPadding(dp(10), dp(8), dp(10), dp(8));
        SpannableStringBuilder h = new SpannableStringBuilder();
        appendSpan(h, Ui.symbol(p.status) + " " + Ui.word(p.status), Ui.statusColor(p.status), true, false);
        appendSpan(h, "  ", Ui.MUTED, false, false);
        appendSpan(h, Ui.clean(p.tool), Ui.WHITE, false, true);
        if (p.summary != null && !p.summary.trim().isEmpty()) {
            appendSpan(h, " · " + Ui.clean(p.summary), Ui.MUTED, false, false);
        }
        TextView header = Ui.text(host, "", Ui.WHITE, 13);
        header.setText(h);
        header.setLineSpacing(0, 1.15f);
        card.addView(header);
        if (p.args != null && !p.args.trim().isEmpty()) {
            addSection(card, "Arguments", Ui.cleanResult(p.args), Ui.WHITE, true);
        }
        if (needsReasonOnLine(p) && p.reason != null && !p.reason.trim().isEmpty()) {
            addSection(card, "Reason", Ui.cleanResult(p.reason), Ui.statusColor(p.status), false);
        }
        if (p.output != null && !p.output.isEmpty()) {
            addOutputSection(card, p, 6, 600);
        }
        return card;
    }

    // ---- Shared error and stopped views ----

    private View errorView(ChatModel.Turn t, boolean wrap) {
        if (!wrap) return errorContent(t);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.roundStroke(0xff241a1b, 0xff6f3a3a, 10, host));
        box.setPadding(dp(10), dp(8), dp(10), dp(9));
        box.addView(errorContent(t));
        return box;
    }

    private View errorContent(ChatModel.Turn t) {
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView label = Ui.text(host, "✗ Error", Ui.RED, 13);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(label);
        TextView msg = Ui.text(host, Ui.cleanResult(t.errorMessage), Ui.WHITE, 14);
        msg.setLineSpacing(0, 1.15f);
        msg.setTextIsSelectable(true);
        msg.setPadding(0, dp(3), 0, 0);
        box.addView(msg);
        return box;
    }

    private View stoppedView() {
        TextView tv = Ui.text(host, "■ Stopped by you", Ui.AMBER, 12);
        tv.setPadding(dp(2), dp(4), dp(2), dp(2));
        return tv;
    }
}
