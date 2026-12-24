package nl.fiechtor.agent;

import java.util.*;

// Pure-Java voice view and turn policy: when the screen stays on, when listening reopens,
// what a mic tap does, and which confirmations require a tap instead of a spoken answer.
final class VoiceTurns {
    enum View { CHAT, BAR, FULL }
    enum State { IDLE, LISTENING, THINKING, SPEAKING, CONFIRMING, ASKING }
    enum Tap { STOP_LISTENING, INTERRUPT_AND_LISTEN, LISTEN }

    private VoiceTurns() {}

    static boolean keepsScreenOn(View view) { return view == View.FULL; }

    // The full screen listens again after a spoken reply; the bar waits for a tap.
    static boolean autoListensAfterReply(View view) { return view == View.FULL; }

    static boolean readsReply(boolean spokenPrompt, boolean leftApp) {
        return spokenPrompt && !leftApp;
    }

    static View expand(View view) { return view == View.BAR ? View.FULL : view; }

    // "Show chat" returns from the full screen while keeping the voice bar alive.
    static View showChat(View view) { return view == View.FULL ? View.BAR : view; }

    static Tap onMicTap(State state) {
        if (state == State.LISTENING) return Tap.STOP_LISTENING;
        if (state == State.SPEAKING || state == State.THINKING) return Tap.INTERRUPT_AND_LISTEN;
        return Tap.LISTEN;
    }

    // A spoken confirmation waits on a tap while another app plays audio and always for
    // deletions, profile changes and command guard hits.
    static boolean tapRequired(boolean otherAudioPlaying, boolean deletion, boolean profileChange, boolean guardHit) {
        return otherAudioPlaying || deletion || profileChange || guardHit;
    }

    static boolean isDeletion(String tool) {
        if (tool == null) return false;
        if ((PhoneTools.PREFIX + "delete_file").equals(tool)) return true;
        String lower = tool.toLowerCase(Locale.ROOT);
        return lower.contains("delete") || lower.contains("remove") || lower.contains("unlink")
            || lower.equals("rmdir") || lower.startsWith("rm_");
    }

    static boolean changesProfile(String tool, Map<String,String> args) {
        if (tool != null) {
            String lower = tool.toLowerCase(Locale.ROOT);
            if (lower.contains("profile") || lower.contains("grant") || lower.contains("settings")) return true;
        }
        if (args != null) for (String key : args.keySet())
            if (key != null && (key.toLowerCase(Locale.ROOT).contains("profile")
                || key.equalsIgnoreCase("grants") || key.equalsIgnoreCase("grant"))) return true;
        return false;
    }

    // Only Wake Router and Agent Lab's own shortcuts start listening on a voice launch.
    static boolean startsListeningOnLaunch(Launch.Source source) {
        return source == Launch.Source.WAKE_ROUTER || source == Launch.Source.SHORTCUT;
    }
}
