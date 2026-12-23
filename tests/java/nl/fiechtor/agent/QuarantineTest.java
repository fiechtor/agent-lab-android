package nl.fiechtor.agent;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class QuarantineTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }
    static File temp(String prefix) throws Exception {
        File dir = Files.createTempDirectory(prefix).toFile();
        dir.deleteOnExit();
        return dir;
    }
    static void write(File file, String text) throws Exception {
        file.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(file)) { out.write(text.getBytes(StandardCharsets.UTF_8)); }
    }
    static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        moveListAndRestore();
        purgeDoesNotFollowSymlinks();
        sizeDoesNotFollowSymlinks();
        retentionPurgesOnlyOldItems();
        restoreRefusesExistingTarget();
        missingProfileStillQuarantines();
        formatSize();
        System.out.println("PASS: " + checks + " checks");
    }

    static void moveListAndRestore() throws Exception {
        File base = temp("quarantine");
        File root = new File(base, "quarantine");
        File source = new File(base, "profiles/abc");
        write(new File(source, "workspace/file.txt"), "hello");
        write(new File(source, "sessions/s1.jsonl"), "{}");
        Quarantine quarantine = new Quarantine(root);
        Map<String, String> extra = new LinkedHashMap<>();
        extra.put("name", "Work");
        extra.put("prompt", "line one\nline two");
        Quarantine.Item item = quarantine.put(source, Quarantine.KIND_PROFILE, "Work", extra);
        check(!source.exists(), "source moved away");
        check(item.payload().isDirectory(), "payload is the moved directory");
        equal("hello", read(new File(item.payload(), "workspace/file.txt")), "payload contents preserved");
        List<Quarantine.Item> items = quarantine.list();
        equal(1, items.size(), "one item listed");
        Quarantine.Item listed = items.get(0);
        equal(Quarantine.KIND_PROFILE, listed.kind, "kind reloads from the manifest");
        equal("Work", listed.label, "label reloads");
        equal("Work", listed.extra("name"), "extra reloads");
        equal("line one\nline two", listed.extra("prompt"), "multi-line extra reloads");
        equal(source.getAbsolutePath(), listed.originalPath, "original path reloads");
        equal("Work", listed.extras().get("name"), "extras map reloads");
        check(listed.time > 0, "time reloads");

        quarantine.restore(listed);
        equal("hello", read(new File(source, "workspace/file.txt")), "restored contents");
        check(!item.dir.exists(), "restored entry is removed");
        check(quarantine.list().isEmpty(), "nothing left after restore");
    }

    static void purgeDoesNotFollowSymlinks() throws Exception {
        File base = temp("quarantine");
        File root = new File(base, "quarantine");
        File source = new File(base, "item");
        write(new File(source, "keep.txt"), "data");
        File outside = new File(base, "outside");
        write(new File(outside, "precious.txt"), "do not delete");
        Quarantine quarantine = new Quarantine(root);
        Quarantine.Item item = quarantine.put(source, Quarantine.KIND_SESSION, "s", null);
        Files.createSymbolicLink(new File(item.payload(), "link-to-outside").toPath(), outside.toPath());
        Files.createSymbolicLink(new File(item.payload(), "dangling").toPath(), new File(base, "missing").toPath());
        quarantine.purge(item);
        check(!item.dir.exists(), "quarantined entry purged");
        check(new File(outside, "precious.txt").isFile(), "purge did not follow the symlink");
        equal("do not delete", read(new File(outside, "precious.txt")), "target contents untouched");
    }

    static void sizeDoesNotFollowSymlinks() throws Exception {
        File base = temp("quarantine");
        File root = new File(base, "quarantine");
        File source = new File(base, "item");
        write(new File(source, "small.txt"), "1234567890");
        Quarantine quarantine = new Quarantine(root);
        Quarantine.Item item = quarantine.put(source, Quarantine.KIND_SESSION, "s", null);
        File outside = new File(base, "outside");
        write(new File(outside, "big.bin"), new String(new char[10000]).replace('\0', 'x'));
        Files.createSymbolicLink(new File(item.payload(), "link").toPath(), outside.toPath());
        long measured = quarantine.size();
        check(measured >= 10 && measured < 5000, "size counts stored files only, not symlink targets: " + measured);
    }

    static void retentionPurgesOnlyOldItems() throws Exception {
        File base = temp("quarantine");
        File root = new File(base, "quarantine");
        Quarantine quarantine = new Quarantine(root);
        long now = 1000L * 60 * 60 * 24 * 400;
        File oldSource = new File(base, "old");
        write(new File(oldSource, "f"), "x");
        File newSource = new File(base, "new");
        write(new File(newSource, "f"), "y");
        Quarantine.Item oldItem = quarantine.put(oldSource, Quarantine.KIND_SESSION, "old", null, now - 1000L * 60 * 60 * 24 * 40);
        Quarantine.Item newItem = quarantine.put(newSource, Quarantine.KIND_SESSION, "new", null, now);
        equal(0, quarantine.purgeBefore(now - 1000L * 60 * 60 * 24 * 60), "nothing older than 60 days");
        equal(1, quarantine.purgeBefore(now - 1000L * 60 * 60 * 24 * 30), "only the 40-day item is purged");
        check(!oldItem.dir.exists(), "old item purged");
        check(newItem.dir.exists(), "new item kept");
        equal(1, quarantine.list().size(), "one item remains");
    }

    static void restoreRefusesExistingTarget() throws Exception {
        File base = temp("quarantine");
        File root = new File(base, "quarantine");
        File source = new File(base, "thing");
        write(source, "one");
        Quarantine quarantine = new Quarantine(root);
        Quarantine.Item item = quarantine.put(source, Quarantine.KIND_SESSION, "s", null);
        write(source, "other");
        boolean refused = false;
        try { quarantine.restore(item); } catch (java.io.IOException expected) { refused = true; }
        check(refused, "restore refuses to overwrite");
        equal("other", read(source), "existing target untouched");
        equal("one", read(item.payload()), "payload still quarantined");
    }

    static void missingProfileStillQuarantines() throws Exception {
        File base = temp("quarantine");
        File root = new File(base, "quarantine");
        File missing = new File(base, "profiles/never-opened");
        Quarantine quarantine = new Quarantine(root);
        Quarantine.Item item = quarantine.put(missing, Quarantine.KIND_PROFILE, "Never opened", null);
        check(!missing.exists(), "nothing was created at the original path");
        check(item.payload().isDirectory(), "entry has an empty payload");
        equal(0, item.payload().listFiles().length, "payload is empty");
        equal(1, quarantine.list().size(), "the entry is listed");
        quarantine.restore(quarantine.list().get(0));
        check(missing.isDirectory(), "restore recreates the profile directory");
        boolean refused = false;
        try { quarantine.put(new File(base, "gone.jsonl"), Quarantine.KIND_SESSION, "gone", null); }
        catch (java.io.IOException expected) { refused = true; }
        check(refused, "a missing session is refused, not quarantined as an empty entry");
        check(quarantine.list().isEmpty(), "the refused session leaves nothing behind");
    }

    static void formatSize() {
        equal("512 B", Quarantine.formatSize(512), "bytes");
        equal("2 KB", Quarantine.formatSize(2048), "kilobytes");
        equal("1.5 MB", Quarantine.formatSize(1024 * 1024 * 3 / 2), "megabytes");
    }
}
