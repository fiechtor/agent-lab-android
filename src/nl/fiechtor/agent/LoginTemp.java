package nl.fiechtor.agent;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.LinkedHashSet;

// Per-process login/refresh temp directories under cache/. A process kill leaves pi-login-*
// behind; the next process deletes every one it does not own before creating a new one.
final class LoginTemp {
    private final LinkedHashSet<File> active = new LinkedHashSet<>();

    synchronized void cleanup(File cacheDir) {
        if (cacheDir == null) return;
        File[] old = cacheDir.listFiles();
        if (old == null) return;
        for (File f : old) {
            if (!f.getName().startsWith("pi-login-") || active.contains(f)) continue;
            try { Quarantine.deleteTree(f); } catch (IOException ignored) {}
        }
    }

    synchronized File create(File cacheDir) throws IOException {
        cleanup(cacheDir);
        File dir = Files.createTempDirectory(cacheDir.toPath(), "pi-login-").toFile();
        active.add(dir);
        return dir;
    }

    synchronized void release(File dir) {
        if (dir != null) active.remove(dir);
    }
}
