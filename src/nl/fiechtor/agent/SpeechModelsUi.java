package nl.fiechtor.agent;

import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.io.File;
import java.util.*;

// The speech model rows in Settings -> Voice & wake words: size first, download progress,
// delete, and what happens while the chosen model is missing or cannot load.
final class SpeechModelsUi {
    private static final class Row {
        final SpeechModels.Entry entry;
        final TextView status, button;
        final ProgressBar bar;
        Row(SpeechModels.Entry entry, TextView status, TextView button, ProgressBar bar) {
            this.entry = entry; this.status = status; this.button = button; this.bar = bar;
        }
    }

    private final MainActivity app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinkedHashMap<String,Row> rows = new LinkedHashMap<>();
    private TextView fallback;
    private int pollToken;
    private Runnable pollTask;

    SpeechModelsUi(MainActivity app) { this.app = app; }

    private File root() { return SpeechModels.root(app.getFilesDir()); }

    void section(LinearLayout form) {
        rows.clear();
        app.settingsUi.section(form, "Speech models");
        fallback = app.text("", 13, app.AMBER, false);
        fallback.setLineSpacing(app.dp(2), 1f);
        app.settingsUi.add(form, fallback);
        app.settingsUi.note(form, "Downloaded on this phone when you ask.",
            "Models are not bundled in the app. Each one is downloaded from sherpa-onnx's release, checked against its pinned SHA-256 and unpacked into the app's own folder. Audio stays on the phone.");
        for (final SpeechModels.Entry entry : SpeechModels.catalog()) {
            LinearLayout card = app.column();
            app.pad(card, 13, 12);
            card.setBackground(app.shape(app.PANEL, app.LINE, 11));
            LinearLayout top = app.row();
            LinearLayout col = app.column();
            col.addView(app.text(SpeechModels.entryLabel(entry), 15, app.FG, true));
            app.space(col, 2);
            TextView sub = app.text(SpeechModels.entrySummary(entry) + " · " + SpeechModels.sizeLine(entry), 12, app.MUTED, false);
            sub.setLineSpacing(app.dp(1), 1f);
            col.addView(sub);
            app.expand(top, col);
            final TextView button = app.button("", false, () -> act(entry));
            top.addView(button);
            card.addView(top);
            ProgressBar bar = new ProgressBar(app, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            bar.setVisibility(View.GONE);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
            bp.topMargin = app.dp(8);
            card.addView(bar, bp);
            TextView status = app.text("", 12, app.MUTED, false);
            status.setLineSpacing(app.dp(2), 1f);
            app.space(card, 4);
            card.addView(status);
            rows.put(entry.id, new Row(entry, status, button, bar));
            app.settingsUi.add(form, card);
        }
        refreshRows();
        startPolling();
    }

    void onResume() {
        if (onVoiceScreen() && !rows.isEmpty()) startPolling();
    }

    void onPause() { stopPolling(); }
    void destroy() { stopPolling(); rows.clear(); fallback = null; }

    private boolean onVoiceScreen() {
        return app.inSettings() && app.settingsUi.at("category:" + SettingsSearch.VOICE);
    }

    private void startPolling() {
        stopPolling();
        final int token = ++pollToken;
        final View frame = app.frame;
        pollTask = new Runnable() {
            public void run() {
                if (token != pollToken || app.isDestroyed() || app.frame != frame) return;
                if (!onVoiceScreen() || fallback == null) return;
                refreshRows();
                main.postDelayed(this, 500);
            }
        };
        main.postDelayed(pollTask, 500);
    }

    private void stopPolling() {
        pollToken++;
        if (pollTask != null) main.removeCallbacks(pollTask);
        pollTask = null;
    }

    private void refreshFallback() {
        if (fallback == null) return;
        Store.Profile profile = app.store.activeProfile();
        String language = profile == null ? Voice.DEFAULT_LANGUAGE : profile.voiceLanguage;
        String voice = profile == null ? "" : profile.voiceName;
        String engine = app.store.speechEngine;
        SpeechModels.Entry entry = SpeechModels.entryFor(engine, language, voice);
        boolean installed = entry != null && SpeechModels.installed(root(), entry);
        boolean failed = entry != null && SpeechModels.loadFailure(entry.id) != null;
        String notice = SpeechModels.fallbackNotice(engine, language, voice, installed, failed);
        fallback.setText(notice);
        fallback.setVisibility(notice.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void refreshRows() {
        ModelDownloads downloads = ModelDownloads.get(app);
        for (Row row : rows.values()) {
            SpeechModels.Entry entry = row.entry;
            ModelDownloads.Status job = downloads.statusFor(entry.id);
            boolean installed = SpeechModels.installed(root(), entry);
            boolean busy = job != null && job.busy();
            String failure = SpeechModels.loadFailure(entry.id);
            if (busy) {
                int state = job.state;
                String text;
                if (state == ModelDownloads.QUEUED) text = "Waiting to download…";
                else if (state == ModelDownloads.DOWNLOADING) {
                    text = "Downloading… " + job.percent + "%";
                    if (job.total > 0) text += " of " + SpeechModels.sizeLabel(job.total);
                } else if (state == ModelDownloads.INSTALLING) text = "Unpacking… " + job.percent + "%";
                else text = "Deleting…";
                row.status.setText(text);
                row.status.setTextColor(app.MUTED);
                row.bar.setVisibility(View.VISIBLE);
                row.bar.setIndeterminate(state == ModelDownloads.QUEUED || state == ModelDownloads.DELETING);
                row.bar.setProgress(Math.max(0, Math.min(100, job.percent)));
                row.button.setVisibility(View.GONE);
            } else {
                row.bar.setVisibility(View.GONE);
                row.button.setVisibility(View.VISIBLE);
                if (job != null && job.failed()) {
                    row.status.setText(job.error.isEmpty() ? "Download failed." : job.error);
                    row.status.setTextColor(app.RED);
                    row.button.setText(installed ? "Delete" : "Download");
                } else if (installed) {
                    if (failure != null) {
                        row.status.setText("Downloaded, but could not be loaded; Android's engine speaks instead.");
                        row.status.setTextColor(app.AMBER);
                    } else {
                        row.status.setText("Downloaded on this phone (" + SpeechModels.sizeLabel(entry.bytes) + ").");
                        row.status.setTextColor(app.GREEN);
                    }
                    row.button.setText("Delete");
                } else {
                    row.status.setText("Not downloaded.");
                    row.status.setTextColor(app.MUTED);
                    row.button.setText("Download");
                }
            }
        }
        refreshFallback();
    }

    private void act(final SpeechModels.Entry entry) {
        ModelDownloads downloads = ModelDownloads.get(app);
        if (downloads.busy(entry.id)) return;
        if (SpeechModels.installed(root(), entry)) {
            app.sheet(new AlertDialog.Builder(app).setTitle("Delete " + SpeechModels.entryLabel(entry) + "?")
                .setMessage("This frees " + SpeechModels.sizeLabel(entry.bytes)
                    + " on this phone. Android's engine speaks until it is downloaded again.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (d, w) -> {
                    SpeechModels.clearLoadFailure(entry.id);
                    downloads.delete(root(), entry.id);
                    refreshRows();
                }));
            return;
        }
        app.sheet(new AlertDialog.Builder(app).setTitle("Download " + SpeechModels.entryLabel(entry) + "?")
            .setMessage("Download " + SpeechModels.sizeLine(entry) + "? It is stored on this phone; audio stays on the phone.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Download", (d, w) -> {
                SpeechModels.clearLoadFailure(entry.id);
                downloads.start(entry.id, entry.url, entry.bytes, entry.sha256, root());
                refreshRows();
            }));
    }
}
