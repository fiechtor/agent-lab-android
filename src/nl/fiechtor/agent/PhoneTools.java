package nl.fiechtor.agent;

import java.util.*;

// Pure-Java catalog of the phone tools: names, areas, the Android access each needs and the
// wording of its confirmation. A new area is rows here plus its tools in DroidTools.
final class PhoneTools {
    static final String PREFIX = "phone_";
    static final String CALL_TAG = "agentlab-phone:v1";
    // Android's "All files access": a settings screen, not a runtime permission name.
    static final String ALL_FILES = "all-files";
    static final int MAX_RESULT = 50000;

    static final class Tool {
        final String name, area, description, question;
        final boolean write;
        final List<String> access, mainArgs;
        Tool(String droidName, String area, boolean write, String description, String question, String access, String... mainArgs) {
            this.name = PREFIX + droidName; this.area = area; this.write = write;
            this.description = description; this.question = question;
            this.access = Collections.singletonList(access);
            this.mainArgs = Arrays.asList(mainArgs);
        }
    }

    private static final String FILES = "Your files";

    static final Tool[] CATALOG = {
        files("browse_files", false, "List a folder on shared storage", "List this folder?", "path"),
        files("search_files", false, "Find files on shared storage by name", "Search your files?", "query", "path"),
        files("read_file", false, "Read a text file on shared storage", "Read this file?", "path"),
        files("write_file", true, "Create or change a file on shared storage", "Write this file?", "path", "content"),
        files("create_directory", true, "Create a folder on shared storage", "Create this folder?", "path"),
        files("move_file", true, "Move or rename a file or folder", "Move this file?", "source", "destination"),
        files("delete_file", true, "Delete a file or folder for good", "Delete this file?", "path")
    };

    private static Tool files(String name, boolean write, String description, String question, String... mainArgs) {
        return new Tool(name, FILES, write, description, question, ALL_FILES, mainArgs);
    }

    static Tool tool(String name) {
        if (name == null) return null;
        for (Tool t : CATALOG) if (t.name.equals(name)) return t;
        return null;
    }

    static boolean isPhone(String name) { return name != null && name.startsWith(PREFIX); }

    // The confirmation's title, worded for what this call will do. Arguments are the typed values
    // that will run, so the wording follows droid-mcp's own type checks.
    static String question(String name, Map<String,?> args) {
        Tool t = tool(name);
        if (t == null) return "Allow " + name + "?";
        Object rawMode = args.get("mode");
        String mode = rawMode == null ? "" : String.valueOf(rawMode).toLowerCase(Locale.ROOT);
        if (name.equals(PREFIX + "write_file")) {
            if (mode.equals("overwrite")) return "Overwrite this file?";
            if (mode.equals("append")) return "Add to this file?";
        }
        if (name.equals(PREFIX + "delete_file") && Boolean.TRUE.equals(args.get("recursive")))
            return "Delete this folder and everything in it?";
        if (name.equals(PREFIX + "move_file") && Boolean.TRUE.equals(args.get("overwrite")))
            return "Move, replacing what is at the destination?";
        return t.question;
    }

    // Refused before the owner is asked: a path with ".." reads as one place and means another.
    static String problem(Map<String,String> canonicalArgs) {
        for (String key : new String[]{"path", "source", "destination"}) {
            String value = canonicalArgs.get(key);
            if (value == null) continue;
            for (String part : Grants.decode(value).split("/"))
                if (part.equals("..")) return "The " + key + " may not contain \"..\"; give the full path.";
        }
        return null;
    }

    static String clip(String result) {
        if (result == null) return "";
        if (result.length() <= MAX_RESULT) return result;
        return result.substring(0, MAX_RESULT) + "\n[Cut off after " + MAX_RESULT + " characters; ask for less at a time.]";
    }
}
