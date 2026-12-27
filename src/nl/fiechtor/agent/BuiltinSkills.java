package nl.fiechtor.agent;

import java.util.*;

// Pure-Java: the app's own using-<toolkit> skills (assets/skills/). One is on exactly when the
// profile has a tool of its area, and a session gets only the lines about tools it has.
final class BuiltinSkills {
    // Reserved for the app: no skill from anywhere else may start with it.
    static final String PREFIX = "using-";

    private static final Map<String,String> AREAS = new LinkedHashMap<>();
    static {
        AREAS.put("Workspace files", "using-workspace");
        AREAS.put("Shell", "using-shell");
        AREAS.put("Asking", "using-asking");
        AREAS.put("Todo list", "using-todo");
        AREAS.put("Sessions", "using-sessions");
        AREAS.put("Alarms", "using-alarms");
        AREAS.put("Location", "using-location");
        AREAS.put("Phone control", "using-phone-control");
        AREAS.put("Web", "using-web");
        AREAS.put("Your files", "using-files");
        AREAS.put("Notifications", "using-notifications");
        AREAS.put("Calendar", "using-calendar");
        AREAS.put("Contacts", "using-contacts");
        AREAS.put("SMS", "using-sms");
    }

    private BuiltinSkills() {}

    static String nameFor(String area) { return AREAS.get(area); }

    // The names of the skills that are on for these tools, in catalog order.
    static List<String> on(Collection<String> tools) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (Grants.Tool t : Grants.CATALOG)
            if (tools.contains(t.name) && AREAS.containsKey(t.area)) out.add(AREAS.get(t.area));
        return new ArrayList<>(out);
    }

    static String asset(String name) { return "skills/" + name + "/" + Skills.SKILL_FILE; }

    // Drops every line that names, in backticks, a tool that is not among these.
    static String render(String template, Collection<String> tools) {
        StringBuilder out = new StringBuilder();
        for (String line : template.split("\n")) {
            boolean keep = true;
            for (Grants.Tool t : Grants.CATALOG)
                if (!tools.contains(t.name) && line.contains("`" + t.name + "`")) keep = false;
            if (keep) out.append(line).append('\n');
        }
        return out.toString();
    }

    static void checkNotReserved(String name) {
        if (name != null && name.startsWith(PREFIX))
            throw new IllegalArgumentException("Skill names starting with \"" + PREFIX + "\" are kept for the app's own skills. Rename it.");
    }
}
