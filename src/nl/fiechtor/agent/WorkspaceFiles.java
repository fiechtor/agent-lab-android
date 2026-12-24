package nl.fiechtor.agent;

import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

// Pure-Java file movement between the phone and a profile's app-private workspace:
// attachments and shared files into inbox/, outbox/ files to Documents/AgentLab/<profile>/.
// Never follows symlinks in the workspace and never writes outside the chosen roots.
final class WorkspaceFiles {
    static final String INBOX = "inbox", OUTBOX = "outbox";
    private static final int MAX_NAME_CHARS = 120, MAX_NAME_BYTES = 240;
    private static final Object DIR_LOCK = new Object();

    private WorkspaceFiles() {}

    static boolean allowedShareUri(String scheme, String authority, String packageName) {
        if (scheme == null || !"content".equalsIgnoreCase(scheme)) return false;
        if (authority == null || authority.isEmpty()) return false;
        if (packageName == null || packageName.isEmpty()) return false;
        String a = authority.toLowerCase(Locale.ROOT);
        String p = packageName.toLowerCase(Locale.ROOT);
        return !(a.equals(p) || a.startsWith(p + "."));
    }

    static String safeId(String id) {
        String s = id == null ? "" : id.replaceAll("[^A-Za-z0-9._-]", "_");
        return s.isEmpty() ? "default" : s;
    }

    static File workspaceDir(File filesDir, String profileId) {
        return new File(new File(new File(filesDir, "profiles"), safeId(profileId)), "workspace");
    }

    static String profileFolderName(String profileName) {
        String oneSegment = profileName == null ? null : profileName.replace('/', '_').replace('\\', '_');
        return safeName(oneSegment, "profile");
    }

    static String safeName(String raw, String fallback) {
        if (fallback == null || fallback.isEmpty()) fallback = "file";
        if (raw == null) return fallback;
        String s = raw;
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) s = s.substring(slash + 1);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7f || c == '/' || c == '\\' || c == ':' || c == '*' || c == '?'
                || c == '"' || c == '<' || c == '>' || c == '|') b.append('_');
            else b.append(c);
        }
        s = b.toString().trim();
        if (s.isEmpty() || ".".equals(s) || "..".equals(s)) return fallback;
        if (s.length() <= MAX_NAME_CHARS && s.getBytes(StandardCharsets.UTF_8).length <= MAX_NAME_BYTES) return s;
        return truncateName(s);
    }

    private static String truncateName(String s) {
        int dot = s.lastIndexOf('.');
        String ext = dot > 0 ? s.substring(dot) : "";
        if (ext.length() > 20 || ext.getBytes(StandardCharsets.UTF_8).length > 16) ext = "";
        String base = ext.isEmpty() ? s : s.substring(0, dot);
        int charBudget = Math.max(1, MAX_NAME_CHARS - ext.length());
        int byteBudget = Math.max(1, MAX_NAME_BYTES - ext.getBytes(StandardCharsets.UTF_8).length);
        StringBuilder b = new StringBuilder();
        int usedBytes = 0, usedChars = 0;
        for (int i = 0; i < base.length();) {
            int cp = base.codePointAt(i);
            String piece = new String(Character.toChars(cp));
            int bytes = piece.getBytes(StandardCharsets.UTF_8).length;
            if (usedChars + piece.length() > charBudget || usedBytes + bytes > byteBudget) break;
            b.append(piece);
            usedChars += piece.length();
            usedBytes += bytes;
            i += Character.charCount(cp);
        }
        if (b.length() == 0) return "file";
        return b.append(ext).toString();
    }

    static File inbox(File workspace) throws IOException {
        return ensureSubdir(workspace, INBOX);
    }

    static File outbox(File workspace) throws IOException {
        return ensureSubdir(workspace, OUTBOX);
    }

    private static File ensureSubdir(File workspace, String name) throws IOException {
        if (workspace == null) throw new IOException("The workspace is unavailable.");
        synchronized (DIR_LOCK) {
            if (!workspace.isDirectory() && !workspace.mkdirs()) throw new IOException("The workspace could not be created.");
            String root = workspace.getCanonicalPath();
            File dir = new File(workspace, name);
            if (Files.isSymbolicLink(dir.toPath())) throw new IOException("The " + name + " folder is a symlink.");
            if (dir.exists()) {
                if (dir.isDirectory()) {
                    String canon = dir.getCanonicalPath();
                    if (!inside(root, canon)) throw new IOException("The " + name + " folder is outside the workspace.");
                    return dir;
                }
                File moved = numberedFile(workspace, name + " (file)");
                Files.move(dir.toPath(), moved.toPath());
            }
            if (!dir.mkdir() && !dir.isDirectory()) throw new IOException("The " + name + " folder could not be created.");
            String canon = dir.getCanonicalPath();
            if (!inside(root, canon)) throw new IOException("The " + name + " folder is outside the workspace.");
            return dir;
        }
    }

    static File uniqueFile(File dir, String name) {
        return numberedFile(dir, name);
    }

    private static File numberedFile(File dir, String name) {
        File first = new File(dir, name);
        if (!exists(first)) return first;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 10000; i++) {
            File candidate = new File(dir, base + " (" + i + ")" + ext);
            if (!exists(candidate)) return candidate;
        }
        return new File(dir, base + "-" + System.nanoTime() + ext);
    }

    private static boolean reserve(File f) throws IOException {
        try {
            Files.createFile(f.toPath());
            return true;
        } catch (FileAlreadyExistsException e) {
            return false;
        }
    }

    private static File reserveUniqueFile(File dir, String name) throws IOException {
        for (int i = 0; i < 10000; i++) {
            String candidateName;
            if (i == 0) candidateName = name;
            else {
                int dot = name.lastIndexOf('.');
                String base = dot > 0 ? name.substring(0, dot) : name;
                String ext = dot > 0 ? name.substring(dot) : "";
                candidateName = base + " (" + i + ")" + ext;
            }
            File candidate = new File(dir, candidateName);
            if (reserve(candidate)) return candidate;
        }
        File fallback = new File(dir, name + "-" + System.nanoTime());
        if (!reserve(fallback)) throw new IOException("Could not reserve a file name.");
        return fallback;
    }

    private static boolean exists(File f) {
        return Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    static File copyIntoInbox(File workspace, String name, InputStream in) throws IOException {
        try {
            File inbox = inbox(workspace);
            File dest = reserveUniqueFile(inbox, safeName(name, "file"));
            try {
                AtomicFiles.copy(in, dest);
                return dest;
            } catch (IOException | RuntimeException e) {
                try { Files.deleteIfExists(dest.toPath()); } catch (IOException ignored) {}
                throw e;
            }
        } finally {
            try { in.close(); } catch (IOException ignored) {}
        }
    }

    static List<File> outboxFiles(File workspace) throws IOException {
        ArrayList<File> out = new ArrayList<>();
        if (workspace == null || !workspace.isDirectory()) return out;
        File outbox = new File(workspace, OUTBOX);
        if (!exists(outbox)) return out;
        if (Files.isSymbolicLink(outbox.toPath()))
            throw new IOException("The outbox is a symlink outside the workspace.");
        if (!outbox.isDirectory()) outbox = outbox(workspace);
        String root = workspace.getCanonicalPath();
        if (!inside(root, outbox.getCanonicalPath()))
            throw new IOException("The outbox is outside the workspace.");
        Files.walkFileTree(outbox.toPath(), new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile() && !attrs.isSymbolicLink()) out.add(file.toFile());
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });
        return out;
    }

    static File documentsDir(File documentsBase, String profileName) throws IOException {
        if (documentsBase == null) throw new IOException("Documents storage is unavailable.");
        File agentLab = new File(documentsBase, "AgentLab");
        if (Files.isSymbolicLink(agentLab.toPath()))
            throw new IOException("Refusing a symlinked shared Documents folder.");
        File dir = new File(agentLab, profileFolderName(profileName));
        if (Files.isSymbolicLink(dir.toPath()))
            throw new IOException("Refusing a symlinked profile Documents folder.");
        String root = documentsBase.getCanonicalPath();
        String canon = dir.getCanonicalPath();
        if (!inside(root, canon)) throw new IOException("The profile documents folder is outside Documents.");
        return new File(canon);
    }

    private static File ensureDir(File root, String... segments) throws IOException {
        String rootCanon = root.getCanonicalPath();
        File cur = root;
        for (String segment : segments) {
            if (segment == null || segment.isEmpty() || ".".equals(segment) || "..".equals(segment)
                || segment.indexOf('/') >= 0 || segment.indexOf('\\') >= 0)
                throw new IOException("Invalid shared folder name.");
            File next = new File(cur, segment);
            if (Files.isSymbolicLink(next.toPath()))
                throw new IOException("Refusing a symlinked folder in the shared files path.");
            if (Files.exists(next.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(next.toPath(), LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("A shared files path is not a folder.");
            } else {
                String intended = next.getCanonicalPath();
                if (!inside(rootCanon, intended))
                    throw new IOException("A shared files folder is outside the profile documents folder.");
                if (!next.mkdir() && !next.isDirectory())
                    throw new IOException("A shared files folder could not be created.");
            }
            String canon = next.getCanonicalPath();
            if (!inside(rootCanon, canon))
                throw new IOException("A shared files folder is outside the profile documents folder.");
            cur = next;
        }
        return cur;
    }

    private static boolean sameContents(File a, File b) throws IOException {
        try (InputStream inA = new BufferedInputStream(new FileInputStream(a));
             InputStream inB = new BufferedInputStream(new FileInputStream(b))) {
            byte[] bufA = new byte[8192], bufB = new byte[8192];
            while (true) {
                int nA = readFully(inA, bufA), nB = readFully(inB, bufB);
                if (nA != nB) return false;
                if (nA <= 0) return true;
                for (int i = 0; i < nA; i++) if (bufA[i] != bufB[i]) return false;
            }
        }
    }

    private static int readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) break;
            off += n;
        }
        return off;
    }

    static final class CopyResult {
        final int copied, failed;
        final String error;
        CopyResult(int copied, int failed, String error) {
            this.copied = copied; this.failed = failed; this.error = error;
        }
    }

    // Copies regular files from outbox/ beneath Documents/AgentLab/<profile>/, keeping folders.
    // Symlinks are skipped. A bad file is reported and does not stop the rest.
    static CopyResult copyOutboxResult(File workspace, File documentsBase, String profileName) throws IOException {
        List<File> files = outboxFiles(workspace);
        if (files.isEmpty()) return new CopyResult(0, 0, null);
        if (documentsBase == null) throw new IOException("Documents storage is unavailable.");
        if (!documentsBase.isDirectory()) Files.createDirectories(documentsBase.toPath());
        File target = ensureDir(documentsBase, "AgentLab", profileFolderName(profileName));
        String targetRoot = target.getCanonicalPath();
        Path outRoot = new File(workspace, OUTBOX).toPath();
        int copied = 0, failed = 0;
        String firstError = null;
        for (File src : files) {
            if (!Files.isRegularFile(src.toPath(), LinkOption.NOFOLLOW_LINKS)) continue;
            try {
                Path rel = outRoot.relativize(src.toPath());
                if (rel.isAbsolute() || rel.getNameCount() == 0) continue;
                String[] parts = new String[rel.getNameCount()];
                for (int i = 0; i < parts.length; i++) parts[i] = rel.getName(i).toString();
                File parent = target;
                for (int i = 0; i < parts.length - 1; i++) parent = ensureDir(parent, parts[i]);
                File dest = new File(parent, parts[parts.length - 1]);
                if (Files.isSymbolicLink(dest.toPath()))
                    throw new IOException("Refusing a symlinked file in the profile documents folder.");
                if (Files.exists(dest.toPath(), LinkOption.NOFOLLOW_LINKS)
                    && !Files.isRegularFile(dest.toPath(), LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("An outbox path conflicts with a folder in the profile documents folder.");
                String canon = dest.getCanonicalPath();
                if (!inside(targetRoot, canon)) throw new IOException("An outbox path tries to leave the profile documents folder.");
                boolean changed = !dest.isFile() || dest.length() != src.length() || dest.lastModified() != src.lastModified();
                if (!changed && sameContents(src, dest)) continue;
                long mtime = src.lastModified();
                try (InputStream in = new FileInputStream(src)) { AtomicFiles.copy(in, dest); }
                if (mtime > 0) dest.setLastModified(mtime);
                copied++;
            } catch (IOException | RuntimeException e) {
                failed++;
                if (firstError == null) firstError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
        }
        return new CopyResult(copied, failed, firstError);
    }

    static int copyOutbox(File workspace, File documentsBase, String profileName) throws IOException {
        return copyOutboxResult(workspace, documentsBase, profileName).copied;
    }

    private static boolean inside(String root, String candidate) {
        if (root == null || candidate == null) return false;
        if (candidate.equals(root)) return false;
        String prefix = root.endsWith(File.separator) ? root : root + File.separator;
        return candidate.startsWith(prefix);
    }
}
