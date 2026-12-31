package nl.fiechtor.agent;

import android.app.Dialog;
import android.content.*;
import android.graphics.Typeface;
import android.view.*;
import android.widget.*;
import java.util.*;

// Draws the chat model and keeps its views across updates, so expanded steps, selections and
// sideways scrolling survive. Follows the bottom only while the owner is already there.
final class ChatViews {
    // A dialog cannot lay out an unlimited text, and the clipboard cannot carry one.
    private static final int VIEWER_MAX = 200000;

    private final MainActivity host;
    private final ScrollView scroll;
    private final LinearLayout list;
    private final IdentityHashMap<ChatModel.Item,ItemView> items = new IdentityHashMap<>();
    private ChatModel model;
    private boolean showThinking, follow = true;
    private Dialog viewer;

    ChatViews(MainActivity host, ScrollView scroll, LinearLayout list) {
        this.host = host;
        this.scroll = scroll;
        this.list = list;
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> follow = atBottom());
        View.OnLayoutChangeListener resized = (v, l, t, r, b, ol, ot, or, ob) -> {
            if (follow && b - t != ob - ot) scroll.post(this::toBottom);
        };
        list.addOnLayoutChangeListener(resized);
        scroll.addOnLayoutChangeListener(resized);
    }

    void follow() { follow = true; scroll.post(this::toBottom); }

    private boolean atBottom() { return scroll.getScrollY() + scroll.getHeight() >= list.getHeight() - host.dp(24); }
    private void toBottom() { if (follow) scroll.scrollTo(0, Math.max(0, list.getHeight() - scroll.getHeight())); }

    void show(ChatModel chat, boolean thinking) {
        if (chat != model) {
            model = chat;
            items.clear();
            list.removeAllViews();
            follow = true;
        }
        showThinking = thinking;
        ArrayList<View> views = new ArrayList<>();
        IdentityHashMap<ChatModel.Item,ItemView> kept = new IdentityHashMap<>();
        for (ChatModel.Item item : chat.items) {
            ItemView view = items.get(item);
            if (view == null) view = new ItemView(item);
            view.update();
            kept.put(item, view);
            views.add(view.root);
        }
        items.clear();
        items.putAll(kept);
        sync(list, views);
    }

    void closeViewer() {
        if (viewer != null) viewer.dismiss();
        viewer = null;
    }

    // Puts exactly these views into the box, leaving the ones already in place untouched.
    private static void sync(LinearLayout box, List<View> views) {
        Set<View> wanted = Collections.newSetFromMap(new IdentityHashMap<View,Boolean>());
        wanted.addAll(views);
        for (int i = box.getChildCount() - 1; i >= 0; i--)
            if (!wanted.contains(box.getChildAt(i))) box.removeViewAt(i);
        for (int i = 0; i < views.size(); i++) {
            View view = views.get(i);
            if (box.getChildAt(i) == view) continue;
            if (view.getParent() != null) ((ViewGroup) view.getParent()).removeView(view);
            box.addView(view, i);
        }
    }

    private static LinearLayout.LayoutParams block(int bottom) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.bottomMargin = bottom;
        return p;
    }

    private LinearLayout box(int color, int border) {
        LinearLayout card = host.column();
        host.pad(card, 14, 12);
        card.setBackground(host.shape(color, border, 12));
        card.setLayoutParams(block(host.dp(10)));
        return card;
    }

    private TextView plain(String value, int size, int color) {
        TextView t = host.text(value, size, color, false);
        t.setTextIsSelectable(true);
        t.setLineSpacing(host.dp(2), 1f);
        return t;
    }

    // A header the owner taps to open or close something. Opening must not jump to the bottom.
    private TextView toggle(Runnable action) {
        TextView t = host.text("", 13, host.MUTED, false);
        host.pad(t, 2, 6);
        t.setOnClickListener(v -> {
            follow = false;
            action.run();
            // Opening a line changes no item's version.
            for (ItemView item : items.values()) item.version = -1;
            show(model, showThinking);
        });
        return t;
    }

    private final class ItemView {
        final ChatModel.Item item;
        final LinearLayout root;
        private LinearLayout group, steps, answer, errors;
        private TextView header;
        private final IdentityHashMap<ChatModel.Part,PartView> parts = new IdentityHashMap<>();
        private int version = -1;
        private boolean expanded, thinking;

        ItemView(ChatModel.Item item) {
            this.item = item;
            if (item.kind != ChatModel.Item.TURN) {
                boolean owner = item.kind == ChatModel.Item.OWNER;
                if (item.progress) {
                    root = box(host.PANEL, host.LINE);
                    root.addView(plain(item.text, 13, host.MUTED));
                    return;
                }
                root = box(owner ? host.SUB : host.PANEL, owner ? 0 : host.LINE);
                int color = owner ? host.FG
                    : item.tone == ChatModel.Header.QUIET ? host.MUTED
                    : item.tone == ChatModel.Header.WAITING ? host.AMBER : host.RED;
                int labelColor = owner ? host.MUTED
                    : item.tone == ChatModel.Header.QUIET ? host.MUTED
                    : item.tone == ChatModel.Header.WAITING ? host.AMBER : host.RED;
                String label = owner ? "You" : (item.label == null || item.label.isEmpty() ? "Error" : item.label);
                root.addView(host.text(label, 12, labelColor, true));
                host.space(root, 7);
                root.addView(plain(item.text, 15, color));
                if (owner) ((LinearLayout.LayoutParams) root.getLayoutParams()).leftMargin = host.dp(24);
                return;
            }
            root = host.column();
            root.setLayoutParams(block(host.dp(6)));
            group = box(host.PANEL, host.LINE);
            host.pad(group, 12, 6);
            header = toggle(() -> item.expanded = !item.expanded);
            group.addView(header, block(0));
            steps = host.column();
            group.addView(steps, block(0));
            answer = host.column();
            errors = host.column();
            root.addView(group);
            root.addView(answer, block(0));
            root.addView(errors, block(0));
        }

        private TextView routeLine, routeDetails;
        private Map<?,?> shownRoute;

        // A collapsed Router line under a message the router looked at.
        private void updateRoute() {
            if (item.route == null) return;
            if (routeLine == null) {
                routeLine = toggle(() -> item.expanded = !item.expanded);
                routeDetails = plain("", 13, host.MUTED);
                ((LinearLayout) root).addView(routeLine);
                ((LinearLayout) root).addView(routeDetails);
            } else if (shownRoute == item.route && expanded == item.expanded) return;
            shownRoute = item.route;
            expanded = item.expanded;
            routeLine.setText((item.expanded ? "▾ " : "▸ ") + RouteTrace.title(item.route));
            routeDetails.setText(RouteTrace.details(item.route));
            routeDetails.setVisibility(item.expanded ? View.VISIBLE : View.GONE);
        }

        void update() {
            if (item.kind == ChatModel.Item.OWNER) updateRoute();
            if (item.kind != ChatModel.Item.TURN) return;
            if (version == item.version && expanded == item.expanded && thinking == showThinking) return;
            version = item.version;
            expanded = item.expanded;
            thinking = showThinking;
            List<ChatModel.Part> grouped = item.group();
            if (!showThinking) {
                ArrayList<ChatModel.Part> without = new ArrayList<>();
                for (ChatModel.Part p : grouped) if (p.kind != ChatModel.Part.THINKING) without.add(p);
                grouped = without;
            }
            group.setVisibility(grouped.isEmpty() ? View.GONE : View.VISIBLE);
            ChatModel.Header h = ChatModel.header(item, showThinking);
            header.setText((item.expanded ? "▾ " : "▸ ") + h.text);
            header.setTextColor(h.tone == ChatModel.Header.TROUBLE ? host.RED
                : h.tone == ChatModel.Header.WAITING ? host.AMBER : host.MUTED);
            sync(steps, item.expanded ? views(grouped, true) : new ArrayList<>());
            steps.setVisibility(item.expanded ? View.VISIBLE : View.GONE);
            sync(answer, views(item.answer(), false));
            ArrayList<View> failures = new ArrayList<>();
            for (int i = 0; i < item.errors.size(); i++) {
                View old = errors.getChildAt(i);
                if (old == null) {
                    LinearLayout card = box(host.PANEL, host.LINE);
                    card.addView(plain(item.errors.get(i), 15, host.RED));
                    old = card;
                }
                failures.add(old);
            }
            sync(errors, failures);
        }

        private List<View> views(List<ChatModel.Part> wanted, boolean grouped) {
            ArrayList<View> out = new ArrayList<>();
            for (ChatModel.Part part : wanted) {
                PartView view = parts.get(part);
                if (view == null) {
                    view = part.isCall() ? new CallView(part)
                        : part.kind == ChatModel.Part.THINKING ? new ThinkingView(part) : new TextPartView(part);
                    parts.put(part, view);
                }
                view.root.setTag(grouped ? "step" : null);
                view.update();
                out.add(view.root);
            }
            return out;
        }
    }

    private abstract class PartView {
        final ChatModel.Part part;
        final LinearLayout root = host.column();
        PartView(ChatModel.Part part) {
            this.part = part;
            root.setLayoutParams(block(host.dp(4)));
        }
        abstract void update();
    }

    // Reply text is Markdown, in and outside the group. MarkdownView throttles its own re-parsing.
    private final class TextPartView extends PartView {
        private final MarkdownView body = new MarkdownView(host);
        TextPartView(ChatModel.Part part) {
            super(part);
            root.addView(body, block(host.dp(6)));
        }
        void update() {
            // The same view moves into the group once a call follows the text.
            body.copyable(root.getTag() == null);
            body.setMarkdown(part.text());
        }
    }

    private final class ThinkingView extends PartView {
        private final TextView header = toggle(() -> part.expanded = !part.expanded);
        private final TextView body = plain("", 13, host.MUTED);
        private String shown;
        ThinkingView(ChatModel.Part part) {
            super(part);
            root.addView(header, block(0));
            root.addView(body, block(0));
        }
        void update() {
            header.setText((part.expanded ? "▾ " : "▸ ") + (part.ended ? "Thought" : "Thinking…"));
            body.setVisibility(part.expanded ? View.VISIBLE : View.GONE);
            if (part.expanded && !part.text().equals(shown)) body.setText(shown = part.text());
        }
    }

    private final class CallView extends PartView {
        private final TextView line = toggle(() -> part.expanded = !part.expanded);
        private final LinearLayout detail = host.column();
        private String args, output;
        CallView(ChatModel.Part part) {
            super(part);
            root.addView(line, block(0));
            root.addView(detail, block(0));
        }
        void update() {
            ChatModel.State state = part.state;
            String why = ChatModel.why(part);
            line.setText((part.expanded ? "▾ " : "▸ ") + state.symbol + " " + state.word + "  " + ChatModel.line(part)
                + (why.isEmpty() ? "" : "\n" + why));
            line.setTextColor(state == ChatModel.State.FAILED || state == ChatModel.State.REFUSED ? host.RED
                : state == ChatModel.State.WAITING || state == ChatModel.State.UNKNOWN ? host.AMBER : host.FG);
            detail.setVisibility(part.expanded ? View.VISIBLE : View.GONE);
            if (!part.expanded) return;
            StringBuilder all = new StringBuilder();
            for (Map.Entry<String,String> arg : part.args.entrySet())
                all.append(all.length() == 0 ? "" : "\n").append(arg.getKey()).append(": ").append(arg.getValue());
            String nextArgs = all.toString();
            if (nextArgs.equals(args) && part.output.equals(output)) return;
            args = nextArgs;
            output = part.output;
            detail.removeAllViews();
            section("Arguments", args);
            section("Output", output);
        }
        private void section(String label, String value) {
            if (value.isEmpty()) return;
            detail.addView(host.text(label, 11, host.MUTED, true));
            String preview = ChatModel.preview(value);
            TextView body = plain(preview, 12, host.MUTED);
            body.setTypeface(Typeface.MONOSPACE);
            detail.addView(body, block(host.dp(6)));
            if (preview.length() == value.length()) return;
            int lines = ChatModel.lines(value);
            TextView all = host.text("Show all (" + lines + (lines == 1 ? " line)" : " lines)"), 13, host.FG, true);
            host.pad(all, 2, 8);
            all.setOnClickListener(v -> open(part.tool + " · " + label.toLowerCase(Locale.ROOT), value));
            detail.addView(all, block(host.dp(4)));
        }
    }

    // Full screen, plain monospace, never Markdown.
    private void open(String title, String value) {
        closeViewer();
        Dialog dialog = new Dialog(host, android.R.style.Theme_Material_NoActionBar);
        LinearLayout page = host.column();
        page.setBackgroundColor(host.BG);
        page.setFitsSystemWindows(true);
        LinearLayout bar = host.row();
        host.pad(bar, 16, 12);
        host.expand(bar, host.text(title, 15, host.FG, true));
        String shown = value.length() <= VIEWER_MAX ? value
            : value.substring(0, VIEWER_MAX) + "\n[Cut off after " + VIEWER_MAX + " characters.]";
        host.marginLeft(bar, host.button("Copy", false, () -> {
            ((ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE))
                .setPrimaryClip(ClipData.newPlainText(title, shown));
            host.toast("Copied");
        }), 8);
        host.marginLeft(bar, host.button("Close", false, this::closeViewer), 8);
        page.addView(bar);
        ScrollView vertical = new ScrollView(host);
        TextView body = plain(shown, 12, host.FG);
        body.setTypeface(Typeface.MONOSPACE);
        host.pad(body, 16, 8);
        vertical.addView(body);
        page.addView(vertical, new LinearLayout.LayoutParams(-1, 0, 1));
        dialog.setContentView(page);
        dialog.show();
        viewer = dialog;
    }
}
