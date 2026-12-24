package nl.fiechtor.agent;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

// Pure-Java quarantine for deleted profiles and sessions. A quarantined item is one
// directory holding a manifest and the moved payload. Nothing here follows symlinks:
// moves rename the entry itself and walks use NOFOLLOW_LINKS.
final class Quarantine {
    static final String KIND_PROFILE = "profile";
    static final String KIND_SESSION = "session";
    static final String KIND_SKILL = "skill";
    static final String KIND_EXTENSION = "extension";
    static final String MANIFEST = "manifest.properties";
    static final String PAYLOAD = "payload";
    private static final String EXTRA = "extra.";

    static final class Item {
        final String id;
        final File dir;
        final String kind, label, originalPath;
        final long time;
        final Properties manifest;
        Item(String id, File dir, Properties manifest) {
            this.id = id; this.dir = dir; this.manifest = manifest;
            this.kind = manifest.getProperty("kind", "");
            this.label = manifest.getProperty("label", "");
            this.originalPath = manifest.getProperty("originalPath", "");
            long t;
            try { t = Long.parseLong(manifest.getProperty("time", "0")); } catch (NumberFormatException e) { t = 0; }
            this.time = t;
        }
        String extra(String name) { return manifest.getProperty(EXTRA + name, ""); }
        // Every extra field, to quarantine the same item again after a failed restore.
        Map<String,String> extras() {
            LinkedHashMap<String,String> all = new LinkedHashMap<>();
            for (String key : manifest.stringPropertyNames())
                if (key.startsWith(EXTRA)) all.put(key.substring(EXTRA.length()), manifest.getProperty(key));
            return all;
        }
        File payload() { return new File(dir, PAYLOAD); }
    }

    private final File root;
    Quarantine(File root) { this.root = root; }

    Item put(File source, String kind, String label, Map<String,String> extra) throws IOException {
        return put(source, kind, label, extra, System.currentTimeMillis());
    }
    Item put(File source, String kind, String label, Map<String,String> extra, long now) throws IOException {
        String id = now + "-" + Long.toHexString(UUID.randomUUID().getMostSignificantBits() & 0xffffffffL);
        File dir = new File(root, id);
        if (!dir.mkdirs()) throw new IOException("Could not create quarantine entry.");
        Properties manifest = new Properties();
        manifest.setProperty("kind", kind);
        manifest.setProperty("label", label == null ? "" : label);
        manifest.setProperty("time", Long.toString(now));
        manifest.setProperty("originalPath", source.getAbsolutePath());
        if (extra != null) for (Map.Entry<String,String> entry : extra.entrySet())
            manifest.setProperty(EXTRA + entry.getKey(), entry.getValue() == null ? "" : entry.getValue());
        try {
            // The manifest goes first: a crash then leaves a listed entry, not an unreadable orphan.
            writeManifest(dir, manifest);
            boolean exists = source.exists() || Files.isSymbolicLink(source.toPath());
            if (!exists && !KIND_PROFILE.equals(kind))
                throw new IOException("Nothing to quarantine: " + source.getName());
            // A profile that was never opened still gets a restorable, empty entry.
            if (exists) move(source.toPath(), new File(dir, PAYLOAD).toPath());
            else if (!new File(dir, PAYLOAD).mkdirs()) throw new IOException("Could not create the quarantine entry.");
        } catch (IOException | RuntimeException e) {
            deleteTree(dir);
            throw e instanceof IOException ? (IOException) e : new IOException(e);
        }
        return new Item(id, dir, manifest);
    }

    List<Item> list() {
        ArrayList<Item> items = new ArrayList<>();
        File[] children = root.listFiles();
        if (children == null) return items;
        for (File child : children) {
            if (!Files.isDirectory(child.toPath(), LinkOption.NOFOLLOW_LINKS)) continue;
            File manifestFile = new File(child, MANIFEST);
            if (!Files.isRegularFile(manifestFile.toPath(), LinkOption.NOFOLLOW_LINKS)) continue;
            Properties manifest = new Properties();
            try (InputStream in = new FileInputStream(manifestFile)) {
                manifest.load(in);
            } catch (IOException e) {
                continue;
            }
            items.add(new Item(child.getName(), child, manifest));
        }
        items.sort((a, b) -> Long.compare(b.time, a.time));
        return items;
    }

    // Moves the payload back to where it came from, then removes the entry.
    void restore(Item item) throws IOException {
        File target = new File(item.originalPath);
        if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Already exists: " + target.getName());
        File payload = item.payload();
        if (!payload.exists() && !Files.isSymbolicLink(payload.toPath()))
            throw new IOException("Quarantined files are missing.");
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs())
            throw new IOException("Could not create the target folder.");
        move(payload.toPath(), target.toPath());
        Files.deleteIfExists(new File(item.dir, MANIFEST).toPath());
        Files.deleteIfExists(item.dir.toPath());
    }

    void purge(Item item) throws IOException { deleteTree(item.dir); }

    int purgeBefore(long cutoff) throws IOException {
        int purged = 0;
        for (Item item : list()) if (item.time < cutoff) { purge(item); purged++; }
        return purged;
    }

    long size() {
        final long[] total = {0};
        if (!root.isDirectory()) return 0;
        try {
            Files.walkFileTree(root.toPath(), new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (attrs.isRegularFile()) total[0] += attrs.size();
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            return total[0];
        }
        return total[0];
    }

    static void deleteTree(File file) throws IOException {
        Path path = file.toPath();
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(path, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024L * 1024) return String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static void writeManifest(File dir, Properties manifest) throws IOException {
        try (OutputStream out = new FileOutputStream(new File(dir, MANIFEST))) {
            manifest.store(out, null);
        }
    }
    // A rename only: an atomic move never falls back to a recursive copy, which could follow links.
    // Android's SELinux denies getFileStore on app data, so the file system is not inspected directly.
    private static void move(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            throw new IOException("Quarantine and its data must be on the same file system.", e);
        }
    }
}
