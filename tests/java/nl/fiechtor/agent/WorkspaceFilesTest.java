package nl.fiechtor.agent;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.CountDownLatch;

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
        equal("Research", WorkspaceFiles.uniqueProfileFolder("Research", Collections.<String>emptyList()), "free profile folder name is kept");
        equal("Research (2)", WorkspaceFiles.uniqueProfileFolder("Research", Arrays.asList("Research")), "taken folder gets suffix starting at 2");
        equal("Research (3)", WorkspaceFiles.uniqueProfileFolder("Research", Arrays.asList("Research", "Research (2)")), "taken suffix moves to next number");
        equal("research (2)", WorkspaceFiles.uniqueProfileFolder("research", Arrays.asList("RESEARCH")), "folder name comparison ignores case");
        equal("A_B (2)", WorkspaceFiles.uniqueProfileFolder("A/B", Arrays.asList("A_B")), "sanitized collision gets suffix");
        StringBuilder cjk = new StringBuilder();
        for (int i = 0; i < 100; i++) cjk.append('\u4e2d');
        String unicodeBase = WorkspaceFiles.uniqueProfileFolder(cjk.toString(), Collections.<String>emptyList());
        String unicodeSuffix = WorkspaceFiles.uniqueProfileFolder(cjk.toString(), Arrays.asList(unicodeBase));
        check(unicodeSuffix.endsWith(" (2)"), "long unicode folder keeps its suffix");
        check(unicodeSuffix.getBytes(StandardCharsets.UTF_8).length <= 240, "long unicode folder with suffix fits the byte limit");
        check(unicodeSuffix.length() <= 120, "long unicode folder with suffix fits the character limit");
        String longName = WorkspaceFiles.safeName(cjk + ".txt", "file");
        check(longName.endsWith(".txt"), "long unicode name keeps its extension");
        check(longName.getBytes(StandardCharsets.UTF_8).length <= 255, "long unicode name fits the filesystem byte limit");
        check(!longName.isEmpty(), "long unicode name is not empty");
        check(WorkspaceFiles.allowedShareUri("content", "com.example.provider", "nl.fiechtor.agent"), "other app content URI allowed");
        check(WorkspaceFiles.allowedShareUri("CONTENT", "com.example.provider", "nl.fiechtor.agent"), "content scheme is case-insensitive");
        check(!WorkspaceFiles.allowedShareUri("file", null, "nl.fiechtor.agent"), "file URI rejected");
        check(!WorkspaceFiles.allowedShareUri("http", "example.com", "nl.fiechtor.agent"), "http URI rejected");
        check(!WorkspaceFiles.allowedShareUri("content", "nl.fiechtor.agent", "nl.fiechtor.agent"), "own authority rejected");
        check(!WorkspaceFiles.allowedShareUri("content", "NL.FIECHTOR.AGENT", "nl.fiechtor.agent"), "own authority rejected case-insensitively");
        check(!WorkspaceFiles.allowedShareUri("content", "nl.fiechtor.agent.files", "nl.fiechtor.agent"), "own prefixed authority rejected");
        check(!WorkspaceFiles.allowedShareUri("content", null, "nl.fiechtor.agent"), "missing authority rejected");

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

    static void concurrentInboxNames() throws Exception {
        Path root = Files.createTempDirectory("agentlab-workspacefiles-concurrent-");
        try {
            Path workspace = root.resolve("workspace");
            Files.createDirectories(workspace);
            int n = 8;
            final File[] saved = new File[n];
            final CountDownLatch start = new CountDownLatch(1);
            Thread[] threads = new Thread[n];
            for (int i = 0; i < n; i++) {
                final int index = i;
                threads[i] = new Thread(() -> {
                    try {
                        start.await();
                        saved[index] = WorkspaceFiles.copyIntoInbox(workspace.toFile(), "photo.jpg", stream("data-" + index));
                    } catch (Exception e) { throw new RuntimeException(e); }
                });
                threads[i].start();
            }
            start.countDown();
            for (Thread thread : threads) thread.join();
            HashSet<String> names = new HashSet<>();
            for (int i = 0; i < n; i++) {
                check(saved[i] != null, "concurrent copy " + i + " finished");
                names.add(saved[i].getName());
                equal("data-" + i, new String(Files.readAllBytes(saved[i].toPath()), StandardCharsets.UTF_8),
                    "concurrent copy " + i + " kept its own content");
            }
            equal(n, names.size(), "concurrent same-name copies get distinct names");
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
            write(workspace.resolve("outbox/good.txt"), "good");
            WorkspaceFiles.CopyResult result = WorkspaceFiles.copyOutboxResult(workspace.toFile(), docs.toFile(), "Probe");
            equal(1, result.copied, "bad target path fails only its own file; later good file copied");
            equal(1, result.failed, "symlinked folder under the target is reported as one failed file");
            check(result.error != null && !result.error.isEmpty(), "target symlink failure has a reason");
            check(!Files.exists(outside.resolve("deep")), "no directory created outside through the target symlink");
            equal("good", new String(Files.readAllBytes(target.resolve("good.txt")), StandardCharsets.UTF_8),
                "later outbox file still copied after a bad one");

            Path fileWorkspace = root.resolve("file-workspace");
            write(fileWorkspace.resolve("outbox/out.txt"), "new");
            Path fileDocs = root.resolve("FileDocs");
            Path fileTarget = fileDocs.resolve("AgentLab/Probe");
            Files.createDirectories(fileTarget);
            Path outsideFile = root.resolve("outside-file.txt");
            write(outsideFile, "secret");
            Files.createSymbolicLink(fileTarget.resolve("out.txt"), outsideFile);
            result = WorkspaceFiles.copyOutboxResult(fileWorkspace.toFile(), fileDocs.toFile(), "Probe");
            equal(0, result.copied, "symlinked destination file is not copied");
            equal(1, result.failed, "symlinked destination file is reported as failed");
            equal("secret", new String(Files.readAllBytes(outsideFile), StandardCharsets.UTF_8),
                "refused symlinked destination does not touch the outside file");

            Path linkDocs = root.resolve("LinkDocs");
            Files.createDirectories(linkDocs);
            Files.createSymbolicLink(linkDocs.resolve("AgentLab"), outside);
            boolean refused = false;
            try { WorkspaceFiles.documentsDir(linkDocs.toFile(), "Probe"); }
            catch (IOException expected) { refused = true; }
            check(refused, "symlinked AgentLab folder is refused");
        } finally { deleteTree(root); }
    }

    static void conflictingWorkspaceFilesMoveAside() throws Exception {
        Path root = Files.createTempDirectory("agentlab-workspacefiles-conflict-");
        try {
            Path workspace = root.resolve("workspace");
            write(workspace.resolve("inbox"), "old inbox file");
            write(workspace.resolve("outbox"), "old outbox file");
            File inbox = WorkspaceFiles.inbox(workspace.toFile());
            check(inbox.isDirectory(), "conflicting inbox file is replaced by a directory");
            equal("old inbox file", new String(Files.readAllBytes(workspace.resolve("inbox (file)")), StandardCharsets.UTF_8),
                "conflicting inbox file is kept as inbox (file)");
            File outbox = WorkspaceFiles.outbox(workspace.toFile());
            check(outbox.isDirectory(), "conflicting outbox file is replaced by a directory");
            equal("old outbox file", new String(Files.readAllBytes(workspace.resolve("outbox (file)")), StandardCharsets.UTF_8),
                "conflicting outbox file is kept as outbox (file)");

            Path other = root.resolve("other");
            write(other.resolve("outbox"), "outbox content");
            check(WorkspaceFiles.outboxFiles(other.toFile()).isEmpty(), "outboxFiles moves a conflicting outbox file aside");
            check(Files.isDirectory(other.resolve("outbox")), "outboxFiles creates the outbox folder");
            equal("outbox content", new String(Files.readAllBytes(other.resolve("outbox (file)")), StandardCharsets.UTF_8),
                "outboxFiles keeps the conflicting file");
        } finally { deleteTree(root); }
    }

    static void outboxLeavesOwnerEditsAndDeletionsAlone() throws Exception {
        Path root = Files.createTempDirectory("agentlab-workspacefiles-owner-");
        try {
            Path workspace = root.resolve("profile").resolve("workspace");
            Path outbox = workspace.resolve("outbox");
            Path docs = root.resolve("Documents");
            write(outbox.resolve("keep.txt"), "first");
            write(outbox.resolve("gone.txt"), "delete-me");
            equal(2, WorkspaceFiles.copyOutbox(workspace.toFile(), docs.toFile(), "Research"),
                "initial outbox copy");
            File target = docs.resolve("AgentLab/Research").toFile();
            Path keep = new File(target, "keep.txt").toPath();
            Path gone = new File(target, "gone.txt").toPath();
            equal("first", new String(Files.readAllBytes(keep), StandardCharsets.UTF_8), "initial keep content");
            equal("delete-me", new String(Files.readAllBytes(gone), StandardCharsets.UTF_8), "initial gone content");

            write(keep, "owner edit");
            Files.delete(gone);
            equal(0, WorkspaceFiles.copyOutbox(workspace.toFile(), docs.toFile(), "Research"),
                "unchanged outbox does not copy again");
            equal("owner edit", new String(Files.readAllBytes(keep), StandardCharsets.UTF_8),
                "owner edit in Documents is left alone while outbox is unchanged");
            check(!Files.exists(gone), "owner deletion in Documents is left alone while outbox is unchanged");

            deleteTree(target.toPath());
            equal(0, WorkspaceFiles.copyOutbox(workspace.toFile(), docs.toFile(), "Research"),
                "unchanged outbox leaves deleted Documents folder absent");
            check(!Files.exists(target.toPath()), "deleted profile folder is not recreated until outbox changes");

            write(outbox.resolve("keep.txt"), "second");
            equal(1, WorkspaceFiles.copyOutbox(workspace.toFile(), docs.toFile(), "Research"),
                "changed outbox file is copied again");
            equal("second", new String(Files.readAllBytes(keep), StandardCharsets.UTF_8),
                "changed outbox file replaces the copy");
            check(!Files.exists(gone), "other unchanged outbox file stays deleted in Documents");

            write(outbox.resolve("gone.txt"), "changed");
            equal(1, WorkspaceFiles.copyOutbox(workspace.toFile(), docs.toFile(), "Research"),
                "other outbox file copies after it changes");
            equal("changed", new String(Files.readAllBytes(gone), StandardCharsets.UTF_8),
                "changed outbox file recreates its Documents copy");

            Files.delete(outbox.resolve("gone.txt"));
            equal(0, WorkspaceFiles.copyOutbox(workspace.toFile(), docs.toFile(), "Research"),
                "deleting an outbox file does not touch Documents");
            write(outbox.resolve("gone.txt"), "changed");
            equal(1, WorkspaceFiles.copyOutbox(workspace.toFile(), docs.toFile(), "Research"),
                "recreated outbox file is copied again");
            equal("changed", new String(Files.readAllBytes(gone), StandardCharsets.UTF_8),
                "recreated outbox file content copied");
        } finally { deleteTree(root); }
    }

    public static void main(String[] args) throws Exception {
        namesAndFolders();
        inboxCopiesAndEscapes();
        concurrentInboxNames();
        outboxCopiesAndEscapes();
        outboxLeavesOwnerEditsAndDeletionsAlone();
        outboxRefusesSymlinkedTargets();
        conflictingWorkspaceFilesMoveAside();
        System.out.println("PASS: " + checks + " checks");
    }
}
