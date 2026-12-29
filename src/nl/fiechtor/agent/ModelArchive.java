package nl.fiechtor.agent;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.*;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;

// Pure-Java storage of downloaded model archives: the SHA-256 check, tar.bz2 unpacking
// confined to the model's own directory, the installed marker and deletion. Speech models
// and later speech recognition models share it.
final class ModelArchive {
    static final String MARKER = ".installed";
    interface Progress { void percent(int percent); }
    private ModelArchive() {}

    // A model id names one directory under the root and is also the archive's top folder.
    static boolean validId(String id) {
        if (id == null || id.isEmpty() || id.length() > 200) return false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-')) return false;
        }
        return !id.equals(".") && !id.equals("..");
    }

    static File dir(File root, String id) throws IOException {
        if (root == null || !validId(id)) throw new IOException("Invalid model name.");
        return new File(root, id);
    }

    // True when the marker records this exact download and the directory is not a symlink.
    static boolean installed(File root, String id, String sha256) {
        try {
            File d = dir(root, id);
            if (!Files.isDirectory(d.toPath(), LinkOption.NOFOLLOW_LINKS)) return false;
            File marker = new File(d, MARKER);
            if (!Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) return false;
            String saved = new String(Files.readAllBytes(marker.toPath()), StandardCharsets.UTF_8).trim();
            return saved.equalsIgnoreCase(sha256 == null ? "" : sha256.trim());
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    static boolean verifySha256(File file, String sha256) throws IOException {
        if (file == null || !file.isFile() || sha256 == null) return false;
        return sha256(file).equalsIgnoreCase(sha256.trim());
    }

    static String sha256(File file) throws IOException {
        MessageDigest md;
        try { md = MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IOException("SHA-256 is unavailable."); }
        byte[] buf = new byte[65536];
        try (InputStream in = new FileInputStream(file)) {
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte b : md.digest()) hex.append(String.format("%02x", b & 0xff));
        return hex.toString();
    }

    // Verifies the archive, unpacks it into a temporary folder next to the model directory,
    // checks every path stays inside <id>, writes the marker and moves it into place.
    static void install(File root, String id, File archive, String sha256, Progress progress) throws IOException {
        File finalDir = dir(root, id);
        if (root == null || !root.isDirectory() && !root.mkdirs()) throw new IOException("Cannot create the model folder.");
        if (!verifySha256(archive, sha256)) throw new IOException("The download did not match its checksum.");
        File rootCanonical = root.getCanonicalFile();
        File staging = new File(rootCanonical, "." + id + ".tmp-" + Long.toHexString(System.nanoTime()));
        if (!staging.mkdirs()) throw new IOException("Cannot create a temporary model folder.");
        try {
            File top = new File(staging, id);
            long total = Math.max(1, archive.length());
            try (CountingInputStream count = new CountingInputStream(new BufferedInputStream(new FileInputStream(archive)));
                 BZip2CompressorInputStream bz = new BZip2CompressorInputStream(count, true);
                 TarArchiveInputStream tar = new TarArchiveInputStream(bz)) {
                byte[] buf = new byte[65536];
                TarArchiveEntry entry;
                int lastPercent = -1;
                while ((entry = tar.getNextEntry()) != null) {
                    String name = entry.getName().replace('\\', '/');
                    while (name.startsWith("./")) name = name.substring(2);
                    if (name.equals(id) || name.equals(id + "/")) {
                        if (entry.isDirectory() && !top.mkdirs() && !top.isDirectory()) throw new IOException("Cannot create the model folder.");
                        continue;
                    }
                    if (!name.startsWith(id + "/")) throw new IOException("The archive has a path outside the model folder.");
                    String rest = name.substring(id.length() + 1);
                    if (rest.isEmpty()) continue;
                    if (entry.isSymbolicLink() || entry.isLink() || entry.isCharacterDevice() || entry.isBlockDevice() || entry.isFIFO())
                        throw new IOException("The archive contains unsupported entries.");
                    File out = new File(top, rest);
                    String parentPath = out.getParentFile().getCanonicalPath();
                    if (!parentPath.equals(top.getCanonicalPath()) && !parentPath.startsWith(top.getCanonicalPath() + File.separator))
                        throw new IOException("The archive has a path outside the model folder.");
                    if (entry.isDirectory()) {
                        if (!out.isDirectory() && !out.mkdirs()) throw new IOException("Cannot create the model folders.");
                    } else if (entry.isFile()) {
                        if (!out.getParentFile().isDirectory() && !out.getParentFile().mkdirs())
                            throw new IOException("Cannot create the model folders.");
                        try (OutputStream os = new FileOutputStream(out)) {
                            int n;
                            while ((n = tar.read(buf)) > 0) os.write(buf, 0, n);
                        }
                    } else {
                        throw new IOException("The archive contains unsupported entries.");
                    }
                    if (progress != null) {
                        int percent = (int) Math.min(99, count.count * 99 / total);
                        if (percent != lastPercent) { lastPercent = percent; progress.percent(percent); }
                    }
                }
            }
            if (!top.isDirectory()) throw new IOException("The archive did not contain its model folder.");
            AtomicFiles.write(new File(top, MARKER), sha256 == null ? "" : sha256.trim());
            deleteTree(finalDir);
            try {
                Files.move(top.toPath(), finalDir.toPath(), StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(top.toPath(), finalDir.toPath());
            }
            if (progress != null) progress.percent(100);
        } catch (IOException | RuntimeException e) {
            throw e instanceof IOException ? (IOException) e : new IOException("Could not unpack the model.", e);
        } finally {
            deleteTree(staging);
        }
    }

    static void delete(File root, String id) throws IOException {
        if (root == null || !validId(id)) throw new IOException("Invalid model name.");
        File target = new File(root, id);
        Path rootPath = root.getCanonicalFile().toPath();
        Path targetPath = new File(root, id).toPath();
        if (targetPath.toAbsolutePath().normalize().getParent() == null
                || !target.getCanonicalFile().toPath().getParent().equals(rootPath)) {
            // A symlink named id is deleted itself, never followed.
            if (Files.isSymbolicLink(targetPath)) { Files.deleteIfExists(targetPath); return; }
            if (!target.exists()) return;
            throw new IOException("The model folder is outside the model directory.");
        }
        deleteTree(target);
    }

    // Deletes a file or tree without ever following a symbolic link.
    static void deleteTree(File file) {
        if (file == null) return;
        Path path = file.toPath();
        if (Files.isSymbolicLink(path)) {
            try { Files.deleteIfExists(path); } catch (IOException ignored) {}
            return;
        }
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            try { Files.deleteIfExists(path); } catch (IOException ignored) {}
            return;
        }
        try {
            Files.walkFileTree(path, Collections.<FileVisitOption>emptySet(), Integer.MAX_VALUE,
                new SimpleFileVisitor<Path>() {
                    @Override public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                        try { Files.deleteIfExists(f); } catch (IOException ignored) {}
                        return FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) {
                        try { Files.deleteIfExists(dir); } catch (IOException ignored) {}
                        return FileVisitResult.CONTINUE;
                    }
                });
        } catch (IOException ignored) {}
    }

    private static final class CountingInputStream extends FilterInputStream {
        long count;
        CountingInputStream(InputStream in) { super(in); }
        @Override public int read() throws IOException {
            int c = super.read();
            if (c >= 0) count++;
            return c;
        }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) count += n;
            return n;
        }
        @Override public long skip(long n) throws IOException {
            long skipped = super.skip(n);
            if (skipped > 0) count += skipped;
            return skipped;
        }
    }
}
