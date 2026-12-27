package nl.fiechtor.agent;

import java.text.DateFormat;
import java.util.*;

// Pure-Java notification wording and visibility decisions for running sessions.
final class SessionNotices {
    static final String STATUS_WORKING = "Working…";
    static final String STATUS_ROUTING = "Routing…";
    static final String STATUS_STOPPING = "Stopping…";
    static final String STATUS_CONFIRM = "Waiting for confirmation";
    static final String STATUS_QUEUED = "Waiting for a free slot";
    static final String STATUS_ASK = "Waiting for your answer";

    static final class Line {
        final String profile, status;
        Line(String profile, String status) { this.profile = profile; this.status = status; }
    }

    private SessionNotices() {}

    static String progressTitle(List<Line> lines) {
        if (lines == null || lines.isEmpty()) return "Agent Lab";
        if (lines.size() == 1) return lines.get(0).profile;
        return lines.size() + " sessions active";
    }

    static String progressText(List<Line> lines) {
        if (lines == null || lines.isEmpty()) return "";
        if (lines.size() == 1) return lines.get(0).status;
        StringBuilder out = new StringBuilder();
        for (Line line : lines) {
            if (out.length() > 0) out.append('\n');
            out.append(line.profile).append(" · ").append(line.status);
        }
        return out.toString();
    }

    static String stopLabel(int index, int count) {
        return count <= 1 ? "Stop" : "Stop " + (index + 1);
    }

    static String finishedTitle(String profileName) {
        return "Reply finished · " + safe(profileName);
    }

    static String finishedText(long startMs) {
        return "Started " + time(startMs);
    }

    static String failedTitle(String profileName) {
        return "Reply failed · " + safe(profileName);
    }

    static String signInTitle(String profileName) {
        return "Sign in again · " + safe(profileName);
    }

    static String signInText() { return "Tap to sign in again and retry."; }
    static String publicSignInText() { return "Sign in again"; }

    // The lock screen only sees this public version; the profile name and start stay hidden.
    static String publicTitle() { return "Agent Lab"; }
    static String publicText() { return "Reply finished"; }
    static String publicFailedText() { return "Reply failed"; }

    static String confirmTitle(String profileName) {
        return "Confirmation needed · " + safe(profileName);
    }

    static String confirmText() { return "Tap to open the session and answer."; }
    static String confirmPublicTitle() { return "Confirmation needed"; }

    static String bannerText(String profileName) {
        return safe(profileName) + " is waiting for confirmation";
    }

    static String bannerTextMultiple(int count) {
        return count + " sessions need your answer";
    }

    static String askTitle(String profileName) {
        return "The agent asks · " + safe(profileName);
    }

    static String askText() { return "Tap to open the session and answer."; }
    static String askPublicTitle() { return "The agent asks"; }
    static String askBannerText(String profileName) {
        return safe(profileName) + " has a question for you";
    }

    static boolean notifyFinished(boolean appVisible, boolean lookingAtSession) {
        return !(appVisible && lookingAtSession);
    }

    static boolean showConfirmationOutside(boolean appVisible, boolean lookingAtSession) {
        return !(appVisible && lookingAtSession);
    }

    static boolean showAskOutside(boolean appVisible, boolean lookingAtSession) {
        return !(appVisible && lookingAtSession);
    }

    static String time(long timeMs) {
        return DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(timeMs));
    }

    // A timed-command notification names the command, so a not-run or unknown outcome
    // says which command it was about as well as the profile and result.
    static String timedText(String profileName, String utterance, String message) {
        String profile = profileName == null ? "" : profileName.trim();
        String said = utterance == null ? "" : utterance.trim();
        String body = message == null ? "" : message.trim();
        StringBuilder out = new StringBuilder();
        if (!profile.isEmpty()) out.append(profile).append(" · ");
        if (!said.isEmpty()) out.append(said);
        if (!said.isEmpty() && !body.isEmpty()) out.append(" — ");
        out.append(body);
        return out.length() == 0 ? "Scheduled command" : out.toString();
    }

    private static String safe(String value) {
        return value == null || value.isEmpty() ? "Profile" : value;
    }
}
