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

    // Behind the lock screen counts as having left the app, before onStop says so.
    static boolean silent(boolean leftApp, boolean phoneLocked) { return leftApp || phoneLocked; }

    static View expand(View view) { return view == View.BAR ? View.FULL : view; }

    // "Show chat" returns from the full screen while keeping the voice bar alive.
    static View showChat(View view) { return view == View.FULL ? View.BAR : view; }

    // A routed result arriving while the next command is being listened for must not cut the mic.
    static boolean keepsListeningOnRoutedResult(boolean listening, boolean pendingListen,
            boolean waitingPermission, boolean downloadingModel) {
        return listening || pendingListen || waitingPermission || downloadingModel;
    }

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

    // Conservative voice approval for one concrete call: bash and tools the app does not know
    // (MCP and third-party extensions) need a tap, because their effects cannot be classified.
    static boolean tapRequiredForCall(boolean otherAudioPlaying, String tool, Map<String,String> args, boolean guardHit) {
        if (otherAudioPlaying || guardHit) return true;
        if (changesProfile(tool, args) || isDeletion(tool, args)) return true;
        if (tool != null && Grants.BASH.equals(tool)) return true;
        return tool == null || (PhoneTools.tool(tool) == null && Grants.tool(tool) == null);
    }

    private static final Set<String> DESTRUCTIVE = new HashSet<>(Arrays.asList(
        "delete", "remove", "rm", "rmdir", "unlink", "trash", "purge", "erase", "wipe",
        "destroy", "clear", "drop", "cancel", "overwrite"));

    private static boolean destructiveWord(String value) {
        if (value == null) return false;
        String spaced = value.replaceAll("([a-z0-9])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9]+", " ").trim();
        if (spaced.isEmpty()) return false;
        for (String token : spaced.split(" ")) {
            if (token.isEmpty()) continue;
            if (DESTRUCTIVE.contains(token)) return true;
            for (String word : DESTRUCTIVE) if (word.length() > 3 && token.startsWith(word)) return true;
        }
        return false;
    }

    private static boolean truthy(String value) {
        if (value == null) return false;
        String v = value.trim().toLowerCase(Locale.ROOT);
        return v.equals("true") || v.equals("1") || v.equals("yes") || v.equals("on");
    }

    private static boolean actionKey(String key) {
        if (key == null) return false;
        String lower = key.toLowerCase(Locale.ROOT);
        return lower.equals("action") || lower.equals("operation") || lower.equals("op")
            || lower.equals("method") || lower.equals("mode") || lower.equals("type") || lower.equals("kind");
    }

    static boolean isDeletion(String tool) { return isDeletion(tool, null); }

    static boolean isDeletion(String tool, Map<String,String> args) {
        if (destructiveWord(tool)) return true;
        if (args == null) return false;
        for (Map.Entry<String,String> e : args.entrySet()) {
            String key = e.getKey() == null ? "" : e.getKey();
            String value = e.getValue() == null ? "" : e.getValue();
            String lowerKey = key.toLowerCase(Locale.ROOT);
            if (lowerKey.equals("overwrite") && truthy(value)) return true;
            if (lowerKey.equals("mode") && value.trim().equalsIgnoreCase("overwrite")) return true;
            if (actionKey(key) && destructiveWord(value)) return true;
            if (destructiveWord(key) && truthy(value)) return true;
        }
        return false;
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

    // Only internal wake and Agent Lab's own shortcuts start listening on a voice launch.
    static boolean startsListeningOnLaunch(Launch.Source source) {
        return source == Launch.Source.WAKE || source == Launch.Source.SHORTCUT;
    }
}
