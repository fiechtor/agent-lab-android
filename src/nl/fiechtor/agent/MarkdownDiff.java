package nl.fiechtor.agent;

import java.util.List;

// Which top-level blocks a MarkdownView update keeps. Unchanged prefix and suffix blocks are
// reused; only the middle range is rebuilt, so streaming changes only the last changed block.
final class MarkdownDiff {
    static final class Plan {
        final int prefix, suffix;
        Plan(int prefix, int suffix) { this.prefix = prefix; this.suffix = suffix; }
        int oldMiddleEnd(int oldSize) { return oldSize - suffix; }
        int newMiddleEnd(int newSize) { return newSize - suffix; }
    }

    private MarkdownDiff() {}

    static Plan plan(List<String> oldKeys, List<String> newKeys) {
        int oldSize = oldKeys.size(), newSize = newKeys.size();
        int prefix = 0;
        while (prefix < oldSize && prefix < newSize && oldKeys.get(prefix).equals(newKeys.get(prefix))) prefix++;
        int suffix = 0;
        while (suffix < oldSize - prefix && suffix < newSize - prefix
                && oldKeys.get(oldSize - 1 - suffix).equals(newKeys.get(newSize - 1 - suffix))) suffix++;
        return new Plan(prefix, suffix);
    }
}
