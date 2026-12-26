package nl.fiechtor.agent;

import android.app.KeyguardManager;
import android.content.*;
import android.os.Build;
import android.provider.Settings;

// Default delivery: starts MainActivity with the same internal wake contract as
// WakeRouterActivity while unlocked. A locked detection never touches MainActivity or queues
// anything; it only reaches the clearly marked locked entry-point placeholder below.
final class AndroidWakeSink implements WakeSink {
    private final Context app;
    private final WakeStore store;

    AndroidWakeSink(Context context, WakeStore store) {
        app = context.getApplicationContext();
        this.store = store;
    }

    @Override public void deliver(WakeStore.WakeWord word, String command, SpeakerFacts.Fact speaker, boolean lockedAtDetection) {
        if (word == null) return;
        boolean lockedNow = false;
        try {
            KeyguardManager km = (KeyguardManager) app.getSystemService(Context.KEYGUARD_SERVICE);
            lockedNow = km != null && km.isKeyguardLocked();
        } catch (RuntimeException ignored) {}
        if (lockedAtDetection || lockedNow) {
            lockedEntryPoint(word, command, speaker);
            return;
        }
        String prompt = WakeHandover.promptFor(word, command);
        if (word.profileId == null || word.profileId.trim().isEmpty()) {
            store.addDiagnostic("launch", "Wake word has no Agent Lab profile", word.phrase, null, null);
            return;
        }
        Intent launch = launchIntent(app, word, prompt);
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

    static Intent launchIntent(Context context, WakeStore.WakeWord word, String prompt) {
        Intent out = new Intent(context, MainActivity.class);
        out.setAction(Launch.ACTION_LAUNCH);
        out.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        out.putExtra(Launch.EXTRA_PROFILE_ID, word.profileId);
        if (prompt != null) out.putExtra(Launch.EXTRA_PROMPT, prompt);
        out.putExtra(Launch.EXTRA_MODE, word.mode);
        out.putExtra(Launch.EXTRA_TOKEN, LaunchAuth.token(context));
        out.putExtra(Launch.EXTRA_INTERNAL_WAKE, true);
        return out;
    }

    // LOCKED-ENTRY-POINT: the locked-phone router is built separately. Until then a locked
    // detection does nothing but log: no activity, no launch queue, no MainActivity.
    private void lockedEntryPoint(WakeStore.WakeWord word, String command, SpeakerFacts.Fact speaker) {
        store.addDiagnostic("launch", "Locked detection left for locked entry point", word.phrase, null, null);
    }
}
