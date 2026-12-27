package nl.fiechtor.agent;

import java.util.*;

// Pure-Java: the chat's / commands, one for each skill that is on in the session.
final class Slash {
    static final class Command {
        final String name, description;
        Command(String name, String description) { this.name = name; this.description = description; }
    }

    private Slash() {}

    // What to list while the owner types; empty once the name is complete and followed by text.
    static List<Command> matches(String typed, List<Command> all) {
        ArrayList<Command> out = new ArrayList<>();
        if (typed == null || all == null || !typed.startsWith("/") || typed.matches("(?s).*\\s.*")) return out;
        for (Command c : all) if (c.name.startsWith(typed.substring(1))) out.add(c);
        return out;
    }

    // "/name rest" as the engine expands it. Anything that names no skill of the session stays text.
    static String engineText(String text, List<Command> all) {
        if (text == null || all == null || !text.startsWith("/")) return text;
        String[] parts = text.substring(1).split("\\s+", 2);
        for (Command c : all) if (parts.length > 0 && c.name.equals(parts[0])) {
            String rest = parts.length > 1 ? parts[1].trim() : "";
            return "/skill:" + c.name + (rest.isEmpty() ? "" : " " + rest);
        }
        return text;
    }

    // The engine saves an expanded skill command; show what the owner typed.
    static String ownerText(String text) {
        final String open = "<skill name=\"", close = "\n</skill>";
        if (text == null || !text.startsWith(open)) return text;
        int quote = text.indexOf('"', open.length());
        if (quote < 0 || !text.startsWith("\" location=\"", quote)) return text;
        String command = "/" + text.substring(open.length(), quote);
        int end = text.indexOf(close + "\n\n", quote);
        if (end >= 0) return command + " " + text.substring(end + close.length() + 2);
        return text.endsWith(close) ? command : text;
    }
}
