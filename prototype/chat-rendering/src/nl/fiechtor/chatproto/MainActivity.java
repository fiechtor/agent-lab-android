package nl.fiechtor.chatproto;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// Throwaway prototype for issue #65: three chat rendering variants over one canned conversation.
public final class MainActivity extends Activity {
    private static final String[] VARIANTS = {"A", "B", "C"};
    private static final String[] VARIANT_LABELS = {"A · Lines", "B · Answer first", "C · Cards"};
    private static final String[] HINTS = {
        "Lines: replies full width, one line per call (tap to expand), thinking collapsed.",
        "Answer first: calls grouped per turn; live shows the current step; attention opens the group.",
        "Cards: bubbles for both, a card per call (arguments + first 6 output lines), table rows as column: value."
    };

    private int variantIndex;
    private boolean showThinking = true;
    private ChatModel model;
    private Markdown markdown;
    private ChatRenderer renderer;

    private ScrollView scroll;
    private LinearLayout chat;
    private TextView variantChip, thinkingToggle, replayButton, hintLine, statusLine;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private List<Sample.Step> timeline;
    private int stepIndex;
    private boolean active, paused;
    private long nextAt, remainingDelay;
    private Runnable pendingStep;
    private boolean firstRender = true;
    private boolean replayDone;

    private final Set<String> expandedThinking = new HashSet<>();
    private final Set<String> expandedCalls = new HashSet<>();
    private final Map<String, Boolean> groupOpen = new HashMap<>();
    private final Map<String, Integer> hScroll = new HashMap<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        int statusBar = 0, navBar = 0;
        int sbId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (sbId > 0) statusBar = getResources().getDimensionPixelSize(sbId);
        int nbId = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        if (nbId > 0) navBar = getResources().getDimensionPixelSize(nbId);
        root.setPadding(0, statusBar, 0, navBar);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(Ui.PANEL);
        header.setPadding(dp(8), dp(7), dp(8), dp(7));

        variantChip = Ui.chip(this, VARIANT_LABELS[0], true);
        variantChip.setOnClickListener(v -> {
            variantIndex = (variantIndex + 1) % VARIANTS.length;
            render();
        });
        header.addView(variantChip);

        thinkingToggle = Ui.chip(this, "Show thinking: on", true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = dp(6);
        thinkingToggle.setOnClickListener(v -> {
            showThinking = !showThinking;
            render();
        });
        header.addView(thinkingToggle, tlp);

        replayButton = Ui.chip(this, "Replay", false);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.leftMargin = dp(6);
        replayButton.setOnClickListener(v -> onReplayClick());
        header.addView(replayButton, rlp);
        root.addView(header);

        hintLine = Ui.text(this, HINTS[0], Ui.MUTED, 11.5f);
        hintLine.setLineSpacing(0, 1.1f);
        hintLine.setPadding(dp(11), dp(5), dp(11), dp(1));
        root.addView(hintLine);

        statusLine = Ui.text(this, "", Ui.MUTED, 11.5f);
        statusLine.setPadding(dp(11), dp(1), dp(11), dp(4));
        root.addView(statusLine);

        scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        scroll.setFillViewport(true);
        chat = new LinearLayout(this);
        chat.setOrientation(LinearLayout.VERTICAL);
        chat.setPadding(0, dp(2), 0, dp(16));
        scroll.addView(chat, new ScrollView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        markdown = new Markdown(this);
        renderer = new ChatRenderer(this, markdown);
        model = Sample.completed();
        render();
    }

    private int dp(float v) { return Ui.dp(this, v); }

    // ---- Replay ----

    private void onReplayClick() {
        if (active && !paused) {
            pauseReplay();
        } else if (active && paused) {
            resumeReplay();
        } else {
            startReplay();
        }
    }

    private void startReplay() {
        handler.removeCallbacksAndMessages(null);
        pendingStep = null;
        expandedThinking.clear();
        expandedCalls.clear();
        groupOpen.clear();
        hScroll.clear();
        model = new ChatModel();
        timeline = Sample.timeline(model);
        stepIndex = 0;
        active = true;
        paused = false;
        replayDone = false;
        remainingDelay = 0;
        chat.removeAllViews();
        scroll.scrollTo(0, 0);
        firstRender = false;
        render();
        scheduleNext(timeline.get(0).delayMs);
    }

    private void scheduleNext(long delay) {
        if (!active || paused || pendingStep != null) return;
        if (stepIndex >= timeline.size()) {
            active = false;
            paused = false;
            replayDone = true;
            render();
            return;
        }
        final Sample.Step step = timeline.get(stepIndex);
        nextAt = SystemClock.uptimeMillis() + Math.max(0, delay);
        pendingStep = () -> {
            pendingStep = null;
            if (!active || paused) return;
            step.action.run();
            stepIndex++;
            if (stepIndex >= timeline.size()) {
                active = false;
                paused = false;
                replayDone = true;
            }
            render();
            if (active) scheduleNext(timeline.get(stepIndex).delayMs);
        };
        handler.postDelayed(pendingStep, Math.max(0, delay));
    }

    private void pauseReplay() {
        if (!active) return;
        if (pendingStep != null) {
            remainingDelay = Math.max(0, nextAt - SystemClock.uptimeMillis());
            handler.removeCallbacks(pendingStep);
            pendingStep = null;
        }
        paused = true;
        render();
    }

    private void resumeReplay() {
        if (!active || !paused) return;
        paused = false;
        render();
        scheduleNext(remainingDelay);
    }

    // ---- Render ----

    private void render() {
        boolean atBottom = isAtBottom();
        updateHeader();
        updateChat();
        if (firstRender) {
            firstRender = false;
            scroll.post(() -> scroll.scrollTo(0, 0));
        } else if (atBottom) {
            scroll.post(() -> {
                View child = scroll.getChildAt(0);
                if (child == null) return;
                int y = Math.max(0, child.getHeight() - scroll.getHeight());
                scroll.scrollTo(0, y);
            });
        }
    }

    private boolean isAtBottom() {
        if (scroll == null || scroll.getHeight() == 0) return true;
        if (scroll.getChildCount() == 0) return true;
        View child = scroll.getChildAt(0);
        int max = child.getHeight() - scroll.getHeight();
        return max <= dp(24) || scroll.getScrollY() >= max - dp(24);
    }

    private void updateHeader() {
        String variant = VARIANTS[variantIndex];
        setChip(variantChip, VARIANT_LABELS[variantIndex], Ui.GREEN, Ui.GREEN, Ui.SELECTED);
        setChip(thinkingToggle, showThinking ? "Show thinking: on" : "Show thinking: off",
            showThinking ? Ui.GREEN : Ui.MUTED, showThinking ? Ui.GREEN : Ui.LINE,
            showThinking ? Ui.SELECTED : Ui.PANEL);
        if (paused) {
            setChip(replayButton, "Resume", Ui.AMBER, Ui.AMBER, Ui.PANEL);
        } else if (active) {
            setChip(replayButton, "Pause", Ui.GREEN, Ui.GREEN, Ui.SELECTED);
        } else {
            setChip(replayButton, "Replay", Ui.GREEN, Ui.LINE, Ui.PANEL);
        }
        hintLine.setText(HINTS[variantIndex]);
        statusLine.setText(statusText());
    }

    private void setChip(TextView v, String label, int textColor, int stroke, int fill) {
        v.setText(label);
        v.setTextColor(textColor);
        v.setBackground(Ui.roundStroke(fill, stroke, 14, this));
    }

    private String statusText() {
        if (!active && !paused && !replayDone) {
            return "Sample conversation · Replay streams it as timed events";
        }
        if (!active && !paused && replayDone) {
            return "Replay finished · tap Replay to run it again";
        }
        String status;
        if (model.anyThinkingLive() && !showThinking) {
            status = "Thinking…";
        } else {
            ChatModel.Part call = model.liveCall();
            if (call != null) {
                if (call.status == ChatModel.Status.WAITING) {
                    status = "Waiting for you · " + Ui.clean(call.tool);
                } else if (call.status == ChatModel.Status.RUNNING) {
                    status = "Running " + Ui.clean(call.tool) + "…";
                } else {
                    status = "Preparing " + Ui.clean(call.tool) + "…";
                }
            } else if (model.anyThinkingLive()) {
                status = "Thinking…";
            } else if (model.anyTextLive()) {
                status = "Writing reply…";
            } else {
                status = "Working…";
            }
        }
        return paused ? "Paused · " + status : status;
    }

    private void updateChat() {
        int count = model.turns.size();
        for (int i = 0; i < count; i++) {
            ChatModel.Turn t = model.turns.get(i);
            String sig = signature(t);
            View existing = i < chat.getChildCount() ? chat.getChildAt(i) : null;
            if (existing != null && sig.equals(existing.getTag())) continue;
            View nv = renderer.renderTurn(t, VARIANTS[variantIndex], showThinking);
            nv.setTag(sig);
            if (existing != null) {
                chat.removeViewAt(i);
                chat.addView(nv, i);
            } else {
                chat.addView(nv);
            }
        }
        while (chat.getChildCount() > count) {
            chat.removeViewAt(chat.getChildCount() - 1);
        }
    }

    private String signature(ChatModel.Turn t) {
        StringBuilder b = new StringBuilder();
        b.append(VARIANTS[variantIndex]).append('|').append(showThinking).append('|');
        if (t.owner) {
            b.append("owner|").append(t.text);
            return b.toString();
        }
        b.append(t.error).append('|').append(t.errorMessage).append('|').append(t.stopped);
        b.append('|').append(groupOpen.containsKey(t.id) ? groupOpen.get(t.id) : "auto");
        for (ChatModel.Part p : t.parts) {
            b.append('|').append(p.kind).append('~').append(p.id)
                .append('~').append(p.text).append('~').append(p.ended)
                .append('~').append(p.seconds).append('~').append(p.redacted)
                .append('~').append(p.status).append('~').append(p.tool)
                .append('~').append(p.args).append('~').append(p.summary)
                .append('~').append(p.output).append('~').append(p.reason)
                .append('~').append(expandedThinking.contains(p.id) ? 'T' : '-')
                .append(expandedCalls.contains(p.id) ? 'C' : '-');
        }
        return b.toString();
    }

    // ---- Renderer callbacks ----

    boolean isThinkingExpanded(String id) { return expandedThinking.contains(id); }

    void toggleThinking(String id) {
        if (!expandedThinking.remove(id)) expandedThinking.add(id);
        render();
    }

    boolean isCallExpanded(String id) { return expandedCalls.contains(id); }

    void toggleCall(String id) {
        if (!expandedCalls.remove(id)) expandedCalls.add(id);
        render();
    }

    Boolean groupOverride(String turnId) { return groupOpen.get(turnId); }

    void toggleGroup(String turnId, boolean currentlyOpen) {
        groupOpen.put(turnId, !currentlyOpen);
        render();
    }

    int hscroll(String key) {
        Integer v = hScroll.get(key);
        return v == null ? 0 : v;
    }

    void setHscroll(String key, int x) { hScroll.put(key, x); }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
