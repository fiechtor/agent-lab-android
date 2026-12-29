package nl.fiechtor.agent;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.apache.commons.compress.archivers.tar.*;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;

public class ModelArchiveTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    static final class Item {
        final String name, content;
        final boolean symlink;
        Item(String name, String content) { this(name, content, false); }
        Item(String name, String content, boolean symlink) {
            this.name = name; this.content = content; this.symlink = symlink;
        }
    }

    static File archive(File dir, String name, Item... items) throws IOException {
        File file = new File(dir, name);
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(
                new BZip2CompressorOutputStream(new FileOutputStream(file)))) {
            for (Item item : items) {
                TarArchiveEntry e;
                if (item.symlink) {
                    e = new TarArchiveEntry(item.name, TarConstants.LF_SYMLINK);
                    e.setLinkName(item.content);
                    tar.putArchiveEntry(e);
                    tar.closeArchiveEntry();
                } else {
                    byte[] data = item.content.getBytes(StandardCharsets.UTF_8);
                    e = new TarArchiveEntry(item.name);
                    e.setSize(data.length);
                    tar.putArchiveEntry(e);
                    tar.write(data);
                    tar.closeArchiveEntry();
                }
            }
        }
        return file;
    }

    static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        File work = Files.createTempDirectory("agentlab-archive-test").toFile();
        try {
            String sha = null;
            File good = archive(work, "good.tar.bz2",
                new Item("demo/hello.txt", "hello"),
                new Item("demo/sub/a.txt", "nested"));
            sha = ModelArchive.sha256(good);
            File root = new File(work, "models");
            check(root.mkdirs(), "make root");
            final int[] last = {-1};
            ModelArchive.install(root, "demo", good, sha, p -> last[0] = p);
            check(ModelArchive.installed(root, "demo", sha), "installed with matching sha");
            equal("hello", read(new File(root, "demo/hello.txt")), "unpacked file");
            equal("nested", read(new File(root, "demo/sub/a.txt")), "unpacked nested file");
            equal(100, last[0], "progress finishes at 100");
            check(!ModelArchive.installed(root, "demo", "0000"), "different sha is not installed");

            // Wrong checksum leaves nothing behind.
            boolean failed = false;
            try { ModelArchive.install(root, "bad", good, "deadbeef", null); }
            catch (IOException e) { failed = true; }
            check(failed, "wrong checksum refused");
            check(!new File(root, "bad").exists(), "nothing unpacked on checksum error");

            // Traversal, absolute paths, other top folders and links are refused.
            File traversal = archive(work, "traversal.tar.bz2",
                new Item("demo/hello.txt", "ok"),
                new Item("demo/../escape.txt", "bad"));
            reject(root, "traversal", traversal, "escape");
            check(!new File(work, "escape.txt").exists() && !new File(root, "escape.txt").exists(), "no traversal escape file");

            File absolute = archive(work, "absolute.tar.bz2", new Item("/demo/x.txt", "bad"));
            reject(root, "absolute", absolute, "absolute path");
            File otherTop = archive(work, "other.tar.bz2", new Item("elsewhere/x.txt", "bad"));
            reject(root, "othertop", otherTop, "outside top folder");
            File link = archive(work, "link.tar.bz2",
                new Item("demo/hello.txt", "ok"),
                new Item("demo/link", "/etc/passwd", true));
            reject(root, "link", link, "symlink entry");

            // Delete stays inside the root and does not follow links.
            File outside = new File(work, "outside");
            check(outside.mkdirs(), "make outside");
            File precious = new File(outside, "keep.txt");
            Files.write(precious.toPath(), "keep".getBytes(StandardCharsets.UTF_8));
            Path linkPath = new File(root, "evil").toPath();
            Files.createSymbolicLink(linkPath, outside.toPath());
            check(!ModelArchive.installed(root, "evil", sha), "symlink dir is not installed");
            ModelArchive.delete(root, "evil");
            check(!Files.exists(linkPath, LinkOption.NOFOLLOW_LINKS), "delete removes the symlink itself");
            check(precious.isFile() && "keep".equals(read(precious)), "outside file untouched");

            Path insideLink = new File(root, "demo/linkout").toPath();
            Files.createSymbolicLink(insideLink, outside.toPath());
            ModelArchive.delete(root, "demo");
            check(!new File(root, "demo").exists(), "model folder deleted");
            check(precious.isFile(), "link inside a deleted model did not delete outside files");

            check(!ModelArchive.validId("../evil"), "parent path invalid");
            check(!ModelArchive.validId("a/b"), "slash invalid");
            check(!ModelArchive.validId(""), "empty invalid");
            check(ModelArchive.validId("vits-piper-en_US-lessac-medium"), "real id valid");
        } finally {
            ModelArchive.deleteTree(work);
        }
        System.out.println("ModelArchiveTest: " + checks + " checks passed.");
    }

    static void reject(File root, String id, File archive, String why) throws Exception {
        boolean failed = false;
        try { ModelArchive.install(root, id, archive, ModelArchive.sha256(archive), null); }
        catch (IOException e) { failed = true; }
        check(failed, "refused: " + why);
        check(!new File(root, id).exists(), "no model folder left for: " + why);
    }
}
