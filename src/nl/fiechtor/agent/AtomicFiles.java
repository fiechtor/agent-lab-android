package nl.fiechtor.agent;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

// Writes through a uniquely named temp file in the same directory and renames atomically,
// so another engine starting for the same profile never reads a half-written script or asset.
final class AtomicFiles {
    private AtomicFiles() {}

    static void write(File dest, String text) throws IOException {
        write(dest, text.getBytes(StandardCharsets.UTF_8));
    }

    static void write(File dest, byte[] bytes) throws IOException {
        File parent = parent(dest);
        File tmp = File.createTempFile("agentlab-", ".tmp", parent);
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(bytes); }
            move(tmp, dest);
        } finally { tmp.delete(); }
    }

    static void copy(InputStream in, File dest) throws IOException {
        File parent = parent(dest);
        File tmp = File.createTempFile("agentlab-", ".tmp", parent);
        try {
            try (InputStream src = in; FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = src.read(buf)) != -1) out.write(buf, 0, n);
            }
            move(tmp, dest);
        } finally { tmp.delete(); }
    }

    private static File parent(File dest) {
        File parent = dest.getAbsoluteFile().getParentFile();
        parent.mkdirs();
        return parent;
    }

    private static void move(File tmp, File dest) throws IOException {
        try {
            Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
