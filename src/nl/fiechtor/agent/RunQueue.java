package nl.fiechtor.agent;

import java.util.*;

// Pure-Java limit on how many sessions may run at once, counting those waiting for a confirmation.
// A prompt on a session beyond the limit waits, in arrival order, until a running session finishes.
final class RunQueue {
    static final int MAX_RUNNING = 3;
    enum Result { STARTED, QUEUED }

    private final LinkedHashSet<String> running = new LinkedHashSet<>();
    private final ArrayDeque<String> waiting = new ArrayDeque<>();

    Result request(String key) {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("Session key missing.");
        if (running.contains(key) || waiting.contains(key)) throw new IllegalStateException("Session is already active.");
        if (running.size() < MAX_RUNNING) {
            running.add(key);
            return Result.STARTED;
        }
        waiting.add(key);
        return Result.QUEUED;
    }

    // A running session finished or was stopped; returns the next waiting session to start, if any.
    String finish(String key) {
        if (key == null || !running.remove(key)) return null;
        String next = waiting.poll();
        if (next != null) running.add(next);
        return next;
    }

    // Removes a prompt that was waiting for its turn. Running sessions are removed with finish().
    boolean cancelWaiting(String key) {
        if (key == null) return false;
        return waiting.remove(key);
    }

    boolean isRunning(String key) { return key != null && running.contains(key); }
    boolean isWaiting(String key) { return key != null && waiting.contains(key); }
    int runningCount() { return running.size(); }
    int waitingCount() { return waiting.size(); }
    List<String> runningKeys() { return new ArrayList<>(running); }
    List<String> waitingKeys() { return new ArrayList<>(waiting); }
}
