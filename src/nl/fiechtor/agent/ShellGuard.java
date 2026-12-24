package nl.fiechtor.agent;

import java.io.File;
import java.io.IOException;
import java.util.*;

// Pure-Java cc-safety-net policy for the shell guard. Protected paths are app records,
// the current profile's sessions and engine files, other profiles, quarantine and shared storage.
final class ShellGuard {
    private ShellGuard() {}

    static File guardRoot(File filesDir) {
        return new File(filesDir, "guard");
    }

    // One directory per profile so two sessions of different profiles never overwrite each other's policy.
    static File policyDir(File filesDir, String profileId) {
        return new File(guardRoot(filesDir), WorkspaceFiles.safeId(profileId));
    }

    static File policyFile(File filesDir, String profileId) {
        return new File(policyDir(filesDir, profileId), "policy.json");
    }

    static List<String> denyPaths(File appDataDir, File filesDir, String packageName, String profileId) throws IOException {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        String dataRoot = appDataDir.getCanonicalPath();
        ArrayList<String> roots = new ArrayList<>();
        roots.add(dataRoot);
        if (packageName != null && !packageName.isEmpty()) {
            addRoot(roots, "/data/data/" + packageName);
            addRoot(roots, "/data/user/0/" + packageName);
        }
        ArrayList<String> rel = new ArrayList<>();
        rel.add("shared_prefs");
        rel.add("databases");
        rel.add("files/guard");
        rel.add("files/quarantine");
        String current = WorkspaceFiles.safeId(profileId);
        rel.add("files/profiles/" + current + "/sessions");
        rel.add("files/profiles/" + current + "/home/.pi/agent");
        // Another profile's whole directory (workspace, sessions and engine files) is protected.
        File profiles = new File(filesDir, "profiles");
        String[] names = profiles.list();
        if (names != null) {
            TreeSet<String> other = new TreeSet<>();
            for (String name : names) if (!name.equals(current) && new File(profiles, name).isDirectory()) other.add(name);
            for (String name : other) rel.add("files/profiles/" + name);
        }
        for (String root : roots) {
            for (String path : rel) out.add(new File(root, path).getPath().replace('\\', '/'));
        }
        // Keep the files directory itself covered if it is not under appDataDir (desktop tests use that).
        String filesRoot = filesDir.getCanonicalPath();
        String underData = new File(dataRoot, "files").getCanonicalPath();
        if (!filesRoot.equals(underData)) {
            out.add(new File(filesRoot, "guard").getPath().replace('\\', '/'));
            out.add(new File(filesRoot, "quarantine").getPath().replace('\\', '/'));
            out.add(new File(filesRoot, "profiles/" + current + "/sessions").getPath().replace('\\', '/'));
            out.add(new File(filesRoot, "profiles/" + current + "/home/.pi/agent").getPath().replace('\\', '/'));
            if (names != null) {
                TreeSet<String> other = new TreeSet<>();
                for (String name : names) if (!name.equals(current) && new File(profiles, name).isDirectory()) other.add(name);
                for (String name : other) out.add(new File(filesRoot, "profiles/" + name).getPath().replace('\\', '/'));
            }
        }
        for (String shared : new String[]{"/sdcard", "/storage", "/storage/emulated", "/storage/self",
                "/mnt/sdcard", "/mnt/media_rw", "/mnt/runtime", "/mnt/user", "/data/media"})
            out.add(shared);
        return new ArrayList<>(out);
    }

    private static void addRoot(List<String> roots, String root) {
        if (!roots.contains(root)) roots.add(root);
    }

    static String policyJson(File appDataDir, File filesDir, String packageName, String profileId) throws IOException {
        List<String> paths = denyPaths(appDataDir, filesDir, packageName, profileId);
        StringBuilder b = new StringBuilder();
        b.append("{\n  \"version\": 1,\n  \"secret_protection\": {\n    \"deny_paths\": [\n");
        for (int i = 0; i < paths.size(); i++) {
            b.append("      ").append(quote(paths.get(i)));
            if (i + 1 < paths.size()) b.append(',');
            b.append('\n');
        }
        b.append("    ]\n  }\n}\n");
        return b.toString();
    }

    private static String quote(String value) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
