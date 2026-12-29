package nl.fiechtor.agent;

import java.io.File;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.*;

// Fixed workspace limit for the engine's file tools. No grant or rule overrides it.
// Path parsing mirrors Pi's resolveToCwd: unicode-space normalization, leading @ stripped,
// ~ expansion, file:// URLs and lexical . / .. resolution relative to the profile workspace.
final class Workspace {
    static final String OUTSIDE = "Outside the workspace: the %s tool may only use paths inside this profile's workspace.";
    private static final String UNICODE_SPACES = "[\\u00A0\\u2000-\\u200A\\u202F\\u205F\\u3000]";

    static String check(String tool, Map<String,String> canonicalArgs, String cwd, String homeDir) {
        return check(tool, canonicalArgs, cwd, homeDir, Collections.<String>emptyList());
    }

    // readRoots are the session's own copies of its picked skills: read-only tools may use them too.
    static String check(String tool, Map<String,String> canonicalArgs, String cwd, String homeDir,
            Collection<String> readRoots) {
        if (!takesPath(tool)) return null;
        boolean required = requiredPath(tool);
        String raw = null;
        boolean has = canonicalArgs != null && canonicalArgs.containsKey("path");
        if (!has) {
            if (required) return "The " + tool + " tool needs a path inside this profile's workspace.";
            raw = ".";
        } else {
            String canonical = canonicalArgs.get("path");
            if (!isJsonString(canonical)) return "The path for the " + tool + " tool must be text inside this profile's workspace.";
            raw = Grants.decode(canonical);
            if (raw.isEmpty() && !required) raw = ".";
        }
        if (cwd == null || cwd.isEmpty()) return "The workspace is not ready, so the " + tool + " tool cannot run.";
        try {
            String lexical = resolve(raw, cwd, homeDir);
            String root = new File(cwd).getCanonicalPath();
            String candidate = new File(lexical).getCanonicalPath();
            boolean allowed = within(root, candidate);
            if (!allowed && readsOnly(tool)) for (String extra : readRoots)
                if (within(new File(extra).getCanonicalPath(), candidate)) allowed = true;
            if (!allowed) return String.format(OUTSIDE, tool);
        } catch (Exception e) {
            return "Outside the workspace: the " + tool + " path could not be resolved inside this profile's workspace.";
        }
        return null;
    }

    // Whether the call's path is inside one of these folders, such as the session's skill copies.
    static boolean inRoots(Map<String,String> canonicalArgs, String cwd, String homeDir, Collection<String> roots) {
        String canonical = canonicalArgs == null ? null : canonicalArgs.get("path");
        if (cwd == null || cwd.isEmpty() || !isJsonString(canonical)) return false;
        try {
            String candidate = new File(resolve(Grants.decode(canonical), cwd, homeDir)).getCanonicalPath();
            for (String root : roots) if (within(new File(root).getCanonicalPath(), candidate)) return true;
        } catch (Exception e) { return false; }
        return false;
    }

    static boolean takesPath(String tool) {
        return "read".equals(tool) || "write".equals(tool) || "edit".equals(tool)
            || "grep".equals(tool) || "find".equals(tool) || "ls".equals(tool);
    }

    static boolean readsOnly(String tool) {
        return "read".equals(tool) || "grep".equals(tool) || "find".equals(tool) || "ls".equals(tool);
    }

    static boolean requiredPath(String tool) {
        return "read".equals(tool) || "write".equals(tool) || "edit".equals(tool);
    }

    static boolean isJsonString(String value) {
        return value != null && value.length() >= 2 && value.charAt(0) == '"' && value.charAt(value.length() - 1) == '"';
    }

    // Returns the lexical absolute path Pi would use.
    static String resolve(String input, String cwd, String homeDir) {
        if (input == null) throw new IllegalArgumentException("Missing path.");
        if (input.indexOf('\0') >= 0) throw new IllegalArgumentException("Path contains a NUL byte.");
        String s = input.replaceAll(UNICODE_SPACES, " ");
        if (s.startsWith("@")) s = s.substring(1);
        if (s.startsWith("file://")) s = fileUrlPath(s);
        if (s.equals("~")) {
            if (homeDir == null || homeDir.isEmpty()) throw new IllegalArgumentException("Home directory is unavailable.");
            s = homeDir;
        } else if (s.startsWith("~/")) {
            if (homeDir == null || homeDir.isEmpty()) throw new IllegalArgumentException("Home directory is unavailable.");
            s = homeDir + "/" + s.substring(2);
        }
        String base = cwd == null || cwd.isEmpty() ? "/" : (cwd.startsWith("/") ? cwd : new File(cwd).getAbsolutePath());
        String full = s.startsWith("/") ? s : base + "/" + s;
        ArrayList<String> parts = new ArrayList<>();
        for (String part : full.split("/", -1)) {
            if (part.isEmpty() || ".".equals(part)) continue;
            if ("..".equals(part)) {
                if (!parts.isEmpty()) parts.remove(parts.size() - 1);
            } else parts.add(part);
        }
        StringBuilder out = new StringBuilder("/");
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) out.append('/');
            out.append(parts.get(i));
        }
        return out.toString();
    }

    private static String fileUrlPath(String value) {
        try {
            URI uri = new URI(value);
            if (!"file".equalsIgnoreCase(uri.getScheme())) throw new IllegalArgumentException("Not a file URL.");
            String host = uri.getHost();
            if (host != null && !host.isEmpty() && !"localhost".equalsIgnoreCase(host))
                throw new IllegalArgumentException("File URL host must be localhost or empty.");
            String path = uri.getPath();
            if (path == null || path.isEmpty()) throw new IllegalArgumentException("File URL has no path.");
            return path;
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid file URL.");
        }
    }

    static boolean within(String root, String candidate) {
        if (root == null || candidate == null) return false;
        if (candidate.equals(root)) return true;
        String prefix = root.endsWith("/") ? root : root + "/";
        return candidate.startsWith(prefix);
    }
}
