package nl.fiechtor.agent;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

// Pure-Java index of a profile's saved sessions. The engine writes the JSONL files;
// this keeps the title the app showed when the session was first used. Files the
// index does not know are still listed, by their own modification time.
final class SessionIndex {
    static final class Session {
        final File file;
        final String title;
        final long lastUsed;
        Session(File file, String title, long lastUsed) { this.file = file; this.title = title; this.lastUsed = lastUsed; }
        String displayTitle() { return title == null || title.isEmpty() ? "Untitled session" : title; }
    }

    private final LinkedHashMap<String, String> titles = new LinkedHashMap<>();
    private final LinkedHashMap<String, Long> times = new LinkedHashMap<>();

    static SessionIndex load(File file) {
        SessionIndex index = new SessionIndex();
        if (file == null || !file.isFile()) return index;
        Properties props = new Properties();
        try (InputStream in = new FileInputStream(file)) {
            props.load(in);
        } catch (IOException e) {
            return index;
        }
        for (String key : props.stringPropertyNames()) {
            if (!key.startsWith("time.")) continue;
            String name = key.substring("time.".length());
            try { index.times.put(name, Long.parseLong(props.getProperty(key))); } catch (NumberFormatException ignored) {}
            index.titles.put(name, props.getProperty("title." + name, ""));
        }
        return index;
    }

    void touch(String fileName, String title, long time) {
        String previous = titles.get(fileName);
        if (title != null && !title.isEmpty() && (previous == null || previous.isEmpty())) titles.put(fileName, title);
        Long indexed = times.get(fileName);
        times.put(fileName, indexed == null ? time : Math.max(indexed, time));
    }

    // Puts a restored session back with its original last-used time, not the time it was deleted.
    void restoreAt(String fileName, String title, long lastUsed) {
        if (title != null && !title.isEmpty()) titles.put(fileName, title);
        times.put(fileName, lastUsed);
    }

    void forget(String fileName) { titles.remove(fileName); times.remove(fileName); }

    // Lists the session files under the directory, newest first. Symlinks are skipped.
    List<Session> scan(final File sessionDir) {
        final ArrayList<File> files = new ArrayList<>();
        if (sessionDir != null && sessionDir.isDirectory()) {
            try {
                Files.walkFileTree(sessionDir.toPath(), new SimpleFileVisitor<Path>() {
                    @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) {
                        if (attrs.isRegularFile() && path.getFileName().toString().endsWith(".jsonl"))
                            files.add(path.toFile());
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (IOException ignored) {}
        }
        ArrayList<Session> sessions = new ArrayList<>();
        for (File file : files) {
            String name = file.getName();
            Long indexed = times.get(name);
            long used = Math.max(indexed == null ? 0 : indexed, file.lastModified());
            sessions.add(new Session(file, titles.getOrDefault(name, ""), used));
        }
        sessions.sort((a, b) -> Long.compare(b.lastUsed, a.lastUsed));
        return sessions;
    }

    // Saves only entries that still have a file under the directory, newest first order is irrelevant.
    void save(File file) throws IOException {
        Properties props = new Properties();
        for (Map.Entry<String, Long> entry : times.entrySet()) {
            props.setProperty("time." + entry.getKey(), Long.toString(entry.getValue()));
            props.setProperty("title." + entry.getKey(), titles.getOrDefault(entry.getKey(), ""));
        }
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        File temp = new File(file.getPath() + ".tmp");
        try (OutputStream out = new FileOutputStream(temp)) {
            props.store(out, null);
        }
        try {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp.toPath());
        }
    }
}
