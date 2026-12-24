package nl.fiechtor.agent;

import java.io.File;
import java.io.IOException;
import java.util.*;

// Pure-Java per-session copies of the picked skills. The engine loads these, not the store: the
// session's read-only file tools may open them, scripts run without touching the guarded store,
// and a later version or removal does not change what a running session reads.
final class SkillCopies {
    final File dir;
    // One folder per copied skill, named after the skill.
    final ArrayList<String> paths = new ArrayList<>();
    final ArrayList<String> notices = new ArrayList<>();

    private SkillCopies(File dir) { this.dir = dir; }

    // Call off the UI thread. A skill that cannot be copied is left out with a notice.
    static SkillCopies make(List<String> sources, File dir) {
        SkillCopies out = new SkillCopies(dir);
        for (String source : sources) {
            File from = new File(source);
            File to = new File(dir, from.getName());
            try {
                Skills.copyTree(from, to);
                out.paths.add(to.getCanonicalPath());
            } catch (IOException e) {
                out.notices.add(notice(from.getName(), e.getMessage()));
            }
        }
        return out;
    }

    // Notices for the copies the engine did not load; loaded holds its "skill:<name>" commands.
    List<String> missing(Set<String> loaded) {
        ArrayList<String> out = new ArrayList<>();
        for (String path : paths) {
            String name = new File(path).getName();
            if (!loaded.contains("skill:" + name))
                out.add(notice(name, "the engine could not read its SKILL.md. Check the frontmatter."));
        }
        return out;
    }

    private static String notice(String name, String reason) {
        return "Skill " + McpServers.clean(name) + " failed to load, so this session starts without it: "
            + McpServers.clean(reason == null ? "it could not be copied." : reason);
    }

    void delete() {
        try { Quarantine.deleteTree(dir); } catch (IOException ignored) {}
    }
}
