package nl.fiechtor.chatproto;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// One turn's ordered parts, filled by the replay events or built directly for the sample.
final class ChatModel {
    enum Status { PREPARING, RUNNING, WAITING, DONE, FAILED, REFUSED, NOT_RUN }

    static final class Part {
        final String id;
        String kind; // thinking, text, call
        String text = "";
        boolean ended;
        int seconds;
        boolean redacted;

        String tool = "";
        String args = "";
        String summary = "";
        String output = "";
        String reason = "";
        Status status = Status.PREPARING;

        Part(String id, String kind) {
            this.id = id;
            this.kind = kind;
        }

        boolean isCall() { return "call".equals(kind); }

        boolean terminal() {
            return status == Status.DONE || status == Status.FAILED
                || status == Status.REFUSED || status == Status.NOT_RUN;
        }
    }

    static final class Turn {
        final String id;
        boolean owner;
        String text = "";
        boolean error;
        String errorMessage = "";
        boolean stopped;
        final List<Part> parts = new ArrayList<>();

        Turn(String id, boolean owner) {
            this.id = id;
            this.owner = owner;
        }
    }

    final List<Turn> turns = new ArrayList<>();
    private final Map<String, Turn> turnsById = new HashMap<>();
    private final Map<String, Part> partsById = new HashMap<>();

    Turn addOwner(String id, String text) {
        Turn t = new Turn(id, true);
        t.text = text;
        turns.add(t);
        turnsById.put(id, t);
        return t;
    }

    Turn addAssistant(String id) {
        Turn t = new Turn(id, false);
        turns.add(t);
        turnsById.put(id, t);
        return t;
    }

    Turn turn(String id) {
        Turn t = turnsById.get(id);
        if (t == null) throw new IllegalStateException("no turn " + id);
        return t;
    }

    Part addPart(String turnId, String id, String kind) {
        Turn t = turn(turnId);
        Part p = new Part(id, kind);
        t.parts.add(p);
        partsById.put(id, p);
        return p;
    }

    Part part(String id) {
        Part p = partsById.get(id);
        if (p == null) throw new IllegalStateException("no part " + id);
        return p;
    }

    void reset() {
        turns.clear();
        turnsById.clear();
        partsById.clear();
    }

    boolean anyThinkingLive() {
        for (Turn t : turns) for (Part p : t.parts)
            if ("thinking".equals(p.kind) && !p.ended && !p.redacted) return true;
        return false;
    }

    Part liveCall() {
        for (int i = turns.size() - 1; i >= 0; i--) {
            Turn t = turns.get(i);
            for (int j = t.parts.size() - 1; j >= 0; j--) {
                Part p = t.parts.get(j);
                if (p.isCall() && !p.terminal()) return p;
            }
        }
        return null;
    }

    boolean anyTextLive() {
        for (Turn t : turns) for (Part p : t.parts)
            if ("text".equals(p.kind) && !p.ended) return true;
        return false;
    }
}
