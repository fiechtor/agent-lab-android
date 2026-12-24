package nl.fiechtor.agent;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.*;

public class WorkspaceFilesTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual),
            message + " (expected " + expected + ", got " + actual + ")");
    }
    static void write(Path path, String content) throws Exception {
        Path parent = path.getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    }
    static void deleteTree(Path path) {
        try {
            if (path == null || !Files.exists(path)) return;
            Files.walk(path).sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        } catch (Exception ignored) {}
    }
    static ByteArrayInputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    static void namesAndFolders() throws Exception {
        equal("report.txt", WorkspaceFiles.safeName("dir/report.txt", "file"), "basename kept from a path");
        equal("report.txt", WorkspaceFiles.safeName("C:\\tmp\\report.txt", "file"), "windows path basename kept");
        equal("a_b_c_d", WorkspaceFiles.safeName("a:b?c\"d", "file"), "reserved characters replaced");
        equal("a_b.txt", WorkspaceFiles.safeName("a\u0000b.txt", "file"), "control characters replaced");
        equal("file", WorkspaceFiles.safeName("..", "file"), "dot-dot is not a filename");
        equal("file", WorkspaceFiles.safeName(".", "file"), "dot is not a filename");
        equal("file", WorkspaceFiles.safeName("", "file"), "empty name falls back");
        equal("profile", WorkspaceFiles.profileFolderName(""), "empty profile name falls back");
        equal("profile", WorkspaceFiles.profileFolderName(".."), "dot-dot profile name falls back");
        equal("a_b", WorkspaceFiles.profileFolderName("a/b"), "profile folder stays one path segment");

        Path root = Files.createTempDirectory("agentlab-workspacefiles-names-");
        try {
            String a = WorkspaceFiles.workspaceDir(root.toFile(), "p/1").getCanonicalPath();
            String b = WorkspaceFiles.workspaceDir(root.toFile(), "p_1").getCanonicalPath();
            check(a.endsWith("p_1/workspace"), "profile id is sanitized into one path segment");
            equal(a, b, "invalid profile id characters collapse the same way");
            check(!a.contains(".."), "workspace path has no parent traversal");

            File docs = new File(root.toFile(), "Documents");
            File dir = WorkspaceFiles.documentsDir(docs, "../../elsewhere");
            String base = docs.getCanonicalPath();
            check(dir.getCanonicalPath().startsWith(base + File.separator + "AgentLab" + File.separator),
                "profile Documents folder stays under AgentLab");
            for (Path part : Paths.get(dir.getCanonicalPath())) check(!"..".equals(part.toString()), "profile Documents folder has no traversal");
        } finally { deleteTree(root); }
    }

    static void inboxCopiesAndEscapes() throws Exception {
        Path root = Files.createTempDirectory("agentlab-workspacefiles-inbox-");
        try {
            Path workspace = root.resolve("workspace");
            Files.createDirectories(workspace);
            File first = WorkspaceFiles.copyIntoInbox(workspace.toFile(), "dir/report.txt", stream("one"));
            equal("report.txt", first.getName(), "attachment name keeps its basename");
            equal("one", new String(Files.readAllBytes(first.toPath()), StandardCharsets.UTF_8), "attachment content copied");
            check(Files.isDirectory(workspace.resolve("inbox")), "inbox folder created in the workspace");

            File second = WorkspaceFiles.copyIntoInbox(workspace.toFile(), "report.txt", stream("two"));
            equal("report (1).txt", second.getName(), "same name gets a numbered copy");
            equal("two", new String(Files.readAllBytes(second.toPath()), StandardCharsets.UTF_8), "numbered copy content");
            File third = WorkspaceFiles.copyIntoInbox(workspace.toFile(), "..", stream("three"));
            equal("file", third.getName(), "unsafe attachment name falls back");

            Path badWorkspace = root.resolve("bad-workspace");
            Path outside = root.resolve("outside");
            Files.createDirectories(badWorkspace);
            Files.createDirectories(outside);
            Files.createSymbolicLink(badWorkspace.resolve("inbox"), outside);
            boolean refused = false;
            try { WorkspaceFiles.copyIntoInbox(badWorkspace.toFile(), "x.txt", stream("x")); }
            catch (IOException expected) { refused = true; }
            check(refused, "inbox symlink outside the workspace is refused");
            check(!Files.exists(outside.resolve("x.txt")), "refused inbox copy does not write outside");
        } finally { deleteTree(root); }
    }

    static void outboxCopiesAndEscapes() throws Exception {
        Path root = Files.createTempDirectory("agentlab-workspacefiles-outbox-");
        try {
            Path workspace = root.resolve("workspace");
            Path outbox = workspace.resolve("outbox");
            Path nested = outbox.resolve("nested");
            Path outside = root.resolve("outside");
            Path docs = root.resolve("Documents");
            Files.createDirectories(nested);
            Files.createDirectories(outside);
            Path report = nested.resolve("report.txt");
            write(report, "first");
            long stamp = 1700000000000L;
            Files.setLastModifiedTime(report, FileTime.fromMillis(stamp));
            write(outbox.resolve("top.md"), "top");
            Files.setLastModifiedTime(outbox.resolve("top.md"), FileTime.fromMillis(stamp));
            Path secret = outside.resolve("secret.txt");
            write(secret, "secret");
            Files.createSymbolicLink(outbox.resolve("link.txt"), secret);
            Files.createSymbolicLink(outbox.resolve("link-dir"), outside);

            equal(2, WorkspaceFiles.outboxFiles(workspace.toFile()).size(),
                "outbox lists regular files only, not symlinks");
            int copied = WorkspaceFiles.copyOutbox(workspace.toFile(), docs.toFile(), "My Profile");
            equal(2, copied, "outbox copies the two regular files");
            File target = new File(new File(docs.toFile(), "AgentLab"), "My Profile");
            equal("first", new String(Files.readAllBytes(new File(target, "nested/report.txt").toPath()), StandardCharsets.UTF_8),
                "nested outbox file copied keeping folders");
            equal("top", new String(Files.readAllBytes(new File(target, "top.md").toPath()), StandardCharsets.UTF_8),
                "top-level outbox file copied");
            check(!Files.exists(target.toPath().resolve("link.txt")), "outbox file symlink is not copied");
            check(!Files.exists(target.toPath().resolve("link-dir")), "outbox folder symlink is not copied");
            check(!Files.exists(new File(target, "secret.txt").toPath()), "outside secret is not copied");

            equal(0, WorkspaceFiles.copyOutbox(workspace.toFile(), docs.toFile(), "My Profile"),
                "unchanged outbox files are not copied again");
            write(report, "second content");
            Files.setLastModifiedTime(report, FileTime.fromMillis(stamp + 1000));
            equal(1, WorkspaceFiles.copyOutbox(workspace.toFile(), docs.toFile(), "My Profile"),
                "changed outbox file is copied again");
            equal("second content", new String(Files.readAllBytes(new File(target, "nested/report.txt").toPath()), StandardCharsets.UTF_8),
                "changed outbox content replaces the old copy");

            Path same = outbox.resolve("same.txt");
            write(same, "aaaa");
            Files.setLastModifiedTime(same, FileTime.fromMillis(stamp + 2000));
            equal(1, WorkspaceFiles.copyOutbox(workspace.toFile(), docs.toFile(), "My Profile"),
                "new small file copied");
            write(same, "bbbb");
            Files.setLastModifiedTime(same, FileTime.fromMillis(stamp + 2000));
            equal(1, WorkspaceFiles.copyOutbox(workspace.toFile(), docs.toFile(), "My Profile"),
                "same-size same-mtime changed file is copied, not skipped");
            equal("bbbb", new String(Files.readAllBytes(new File(target, "same.txt").toPath()), StandardCharsets.UTF_8),
                "same-size same-mtime content replaced");

            Path badWorkspace = root.resolve("bad-workspace");
            Files.createDirectories(badWorkspace);
            Files.createSymbolicLink(badWorkspace.resolve("outbox"), outside);
            boolean refused = false;
            int before = outside.toFile().listFiles() == null ? 0 : outside.toFile().listFiles().length;
            try { WorkspaceFiles.copyOutbox(badWorkspace.toFile(), docs.toFile(), "Bad Profile"); }
            catch (IOException expected) { refused = true; }
            check(refused, "outbox symlink outside the workspace is refused");
            int after = outside.toFile().listFiles() == null ? 0 : outside.toFile().listFiles().length;
            equal(before, after, "refused outbox copy does not touch the outside folder");

            Path emptyWorkspace = root.resolve("empty-workspace");
            Files.createDirectories(emptyWorkspace);
            check(WorkspaceFiles.outboxFiles(emptyWorkspace.toFile()).isEmpty(), "missing outbox has no files");
        } finally { deleteTree(root); }
    }

    static void outboxRefusesSymlinkedTargets() throws Exception {
        Path root = Files.createTempDirectory("agentlab-workspacefiles-symlinks-");
        try {
            Path workspace = root.resolve("workspace");
            write(workspace.resolve("outbox/link/deep/report.txt"), "data");
            Path docs = root.resolve("Documents");
            Path target = docs.resolve("AgentLab/Probe");
            Files.createDirectories(target);
            Path outside = root.resolve("outside");
            Files.createDirectories(outside);
            Files.createSymbolicLink(target.resolve("link"), outside);
            boolean refused = false;
            try { WorkspaceFiles.copyOutbox(workspace.toFile(), docs.toFile(), "Probe"); }
            catch (IOException expected) { refused = true; }
            check(refused, "symlinked folder under the target is refused");
            check(!Files.exists(outside.resolve("deep")), "no directory created outside through the target symlink");

            Path fileWorkspace = root.resolve("file-workspace");
            write(fileWorkspace.resolve("outbox/out.txt"), "new");
            Path fileDocs = root.resolve("FileDocs");
            Path fileTarget = fileDocs.resolve("AgentLab/Probe");
            Files.createDirectories(fileTarget);
            Path outsideFile = root.resolve("outside-file.txt");
            write(outsideFile, "secret");
            Files.createSymbolicLink(fileTarget.resolve("out.txt"), outsideFile);
            refused = false;
            try { WorkspaceFiles.copyOutbox(fileWorkspace.toFile(), fileDocs.toFile(), "Probe"); }
            catch (IOException expected) { refused = true; }
            check(refused, "symlinked destination file under the target is refused");
            equal("secret", new String(Files.readAllBytes(outsideFile), StandardCharsets.UTF_8),
                "refused symlinked destination does not touch the outside file");

            Path linkDocs = root.resolve("LinkDocs");
            Files.createDirectories(linkDocs);
            Files.createSymbolicLink(linkDocs.resolve("AgentLab"), outside);
            refused = false;
            try { WorkspaceFiles.documentsDir(linkDocs.toFile(), "Probe"); }
            catch (IOException expected) { refused = true; }
            check(refused, "symlinked AgentLab folder is refused");
        } finally { deleteTree(root); }
    }

    public static void main(String[] args) throws Exception {
        namesAndFolders();
        inboxCopiesAndEscapes();
        outboxCopiesAndEscapes();
        outboxRefusesSymlinkedTargets();
        System.out.println("PASS: " + checks + " checks");
    }
}
