package nl.fiechtor.agent;

import android.app.KeyguardManager;
import android.content.*;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.provider.Settings;

// Default delivery: unlocked detections start MainActivity with token-trusted wake extras;
// locked detections go to SessionManager.wakeCommand with real speaker/lock facts, or chime
// only when nothing followed the wake phrase.
final class AndroidWakeSink implements WakeSink {
    private final Context app;
    private final WakeStore store;

    AndroidWakeSink(Context context, WakeStore store) {
        app = context.getApplicationContext();
        this.store = store;
    }

    @Override public void deliver(WakeStore.WakeWord word, String command, SpeakerFacts.Fact speaker, boolean lockedAtDetection) {
        if (word == null) return;
        boolean lockedNow = keyguardLockedNow();
        WakeDeliveryPolicy.Action action = WakeDeliveryPolicy.action(lockedAtDetection, lockedNow, command);
        if (action == WakeDeliveryPolicy.Action.CHIME) {
            store.addDiagnostic("launch", "Locked detection with no command; chime only", word.phrase, null, null);
            chime();
            return;
        }
        if (action == WakeDeliveryPolicy.Action.WAKE_COMMAND) {
            WakeGuard.Facts facts = new WakeGuard.Facts(lockedAtDetection,
                WakeDeliveryPolicy.guardSpeaker(speaker), SessionManager.INSTANCE::phoneLockedNow);
            SessionManager.INSTANCE.wakeCommand(app, word.profileId, command, facts);
            store.addDiagnostic("launch", "Locked wake command delivered", word.phrase, null, null);
            return;
        }
        String prompt = WakeHandover.promptFor(word, command);
        if (word.profileId == null || word.profileId.trim().isEmpty()) {
            store.addDiagnostic("launch", "Wake word has no Agent Lab profile", word.phrase, null, null);
            return;
        }
        Intent launch = launchIntent(app, word, prompt, speaker, lockedAtDetection);
        boolean overlay = Settings.canDrawOverlays(app);
        if (overlay) {
            try {
                app.startActivity(launch);
                store.addDiagnostic("launch", "Launch requested", word.phrase, null, null);
                return;
            } catch (RuntimeException e) {
                store.addDiagnostic("launch", "Launch failed: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), word.phrase, null, null);
            }
        } else {
            store.addDiagnostic("launch", "Background launch needs display over other apps; showing notification", word.phrase, null, null);
        }
        WakeNotifier.detected(app, word.phrase, launch);
    }

    private boolean keyguardLockedNow() {
        try {
            KeyguardManager km = (KeyguardManager) app.getSystemService(Context.KEYGUARD_SERVICE);
            if (km == null) return true;
            return km.isKeyguardLocked() || km.isDeviceLocked();
        } catch (RuntimeException e) {
            return true;
        }
    }

    static Intent launchIntent(Context context, WakeStore.WakeWord word, String prompt) {
        return launchIntent(context, word, prompt, SpeakerFacts.Fact.NOT_TRAINED, false);
    }

    static Intent launchIntent(Context context, WakeStore.WakeWord word, String prompt,
            SpeakerFacts.Fact speaker, boolean lockedAtDetection) {
        Intent out = new Intent(context, MainActivity.class);
        out.setAction(Launch.ACTION_LAUNCH);
        out.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        out.putExtra(Launch.EXTRA_PROFILE_ID, word.profileId);
        if (prompt != null) out.putExtra(Launch.EXTRA_PROMPT, prompt);
        out.putExtra(Launch.EXTRA_MODE, word.mode);
        out.putExtra(Launch.EXTRA_TOKEN, LaunchAuth.token(context));
        out.putExtra(Launch.EXTRA_INTERNAL_WAKE, true);
        out.putExtra(Launch.EXTRA_WAKE_SPEAKER, WakeDeliveryPolicy.speakerExtra(speaker));
        out.putExtra(Launch.EXTRA_WAKE_LOCKED_AT_DETECTION, lockedAtDetection);
        return out;
    }

    private void chime() {
        ToneGenerator tone = null;
        try {
            tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 40);
            if (tone.startTone(ToneGenerator.TONE_PROP_BEEP, 140)) {
                final ToneGenerator playing = tone;
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                    try { playing.stopTone(); } catch (RuntimeException ignored) {}
                    try { playing.release(); } catch (RuntimeException ignored) {}
                }, 240);
                return;
            }
        } catch (RuntimeException ignored) {}
        if (tone != null) try { tone.release(); } catch (RuntimeException ignored) {}
    }
}
