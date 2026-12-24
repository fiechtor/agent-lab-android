package nl.fiechtor.agent;

import java.nio.file.*;
import java.util.*;

public class ShellGuardTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }
    static void has(List<String> paths, String path, String message) {
        check(paths.contains(path), message + " (missing " + path + " in " + paths + ")");
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("agentlab-shellguard-test-");
        try {
            Path data = root.resolve("data");
            Path files = data.resolve("files");
            Path me = files.resolve("profiles/me");
            Path work = files.resolve("profiles/work");
            Path other = files.resolve("profiles/other");
            Files.createDirectories(me.resolve("workspace"));
            Files.createDirectories(me.resolve("sessions"));
            Files.createDirectories(me.resolve("home/.pi/agent"));
            Files.createDirectories(work.resolve("workspace"));
            Files.createDirectories(other.resolve("workspace"));
            Files.createDirectories(files.resolve("quarantine"));
            Files.createDirectories(files.resolve("guard"));
            String dataRoot = data.toRealPath().toString();
            String filesRoot = files.toRealPath().toString();

            List<String> paths = ShellGuard.denyPaths(data.toFile(), files.toFile(), "", "me");
            has(paths, dataRoot + "/shared_prefs", "app records shared prefs protected");
            has(paths, dataRoot + "/databases", "app databases protected");
            has(paths, filesRoot + "/guard", "guard policy protected");
            has(paths, filesRoot + "/quarantine", "quarantine protected");
            has(paths, filesRoot + "/skills", "skill store protected");
            has(paths, filesRoot + "/profiles/me/sessions", "current profile sessions protected");
            has(paths, filesRoot + "/profiles/me/home/.pi/agent", "current profile engine files protected");
            has(paths, filesRoot + "/profiles/work", "another profile protected");
            has(paths, filesRoot + "/profiles/other", "another profile workspace protected");
            check(!paths.contains(filesRoot + "/profiles/me"), "whole current profile is not protected");
            check(!paths.contains(filesRoot + "/profiles/me/workspace"), "current workspace stays allowed");
            for (String shared : new String[]{"/sdcard", "/storage", "/storage/emulated", "/storage/self",
                    "/mnt/sdcard", "/mnt/media_rw", "/mnt/runtime", "/mnt/user", "/data/media"})
                has(paths, shared, "shared storage protected: " + shared);
            equal(new LinkedHashSet<>(paths).size(), paths.size(), "no duplicate protected paths");

            List<String> aliased = ShellGuard.denyPaths(data.toFile(), files.toFile(), "nl.fiechtor.agent", "me");
            has(aliased, "/data/data/nl.fiechtor.agent/shared_prefs", "data/data alias protected");
            has(aliased, "/data/user/0/nl.fiechtor.agent/shared_prefs", "data/user/0 alias protected");
            has(aliased, "/data/data/nl.fiechtor.agent/files/profiles/me/sessions", "data/data profile sessions protected");
            has(aliased, "/data/user/0/nl.fiechtor.agent/files/profiles/work", "data/user/0 other profile protected");

            String json = ShellGuard.policyJson(data.toFile(), files.toFile(), "", "me");
            check(json.startsWith("{\n  \"version\": 1,"), "policy has version 1");
            check(json.contains("\"secret_protection\""), "policy has secret protection");
            check(json.contains("\"deny_paths\""), "policy has deny_paths");
            check(json.contains("\"" + dataRoot + "/shared_prefs\""), "policy JSON includes app records");
            check(json.contains("\"/mnt/sdcard\""), "policy JSON includes /mnt/sdcard");
            check(json.endsWith("}\n"), "policy JSON ends cleanly");
            equal(files.resolve("guard/me/policy.json").toString(), ShellGuard.policyFile(files.toFile(), "me").toString(), "guard policy path is per profile");
            check(!ShellGuard.policyFile(files.toFile(), "me").equals(ShellGuard.policyFile(files.toFile(), "work")), "two profiles have separate guard policies");
            List<String> workPaths = ShellGuard.denyPaths(data.toFile(), files.toFile(), "", "work");
            has(workPaths, filesRoot + "/profiles/me", "other profile is protected from work");
            check(!workPaths.contains(filesRoot + "/profiles/work/workspace"), "work keeps its own workspace allowed");

            // A profile added after an engine started reaches that engine's policy, without a directory yet.
            ShellGuard.publish(data.toFile(), files.toFile(), "", Arrays.asList("me"));
            ShellGuard.publish(data.toFile(), files.toFile(), "", Arrays.asList("work", "later"));
            String mine = new String(Files.readAllBytes(files.resolve("guard/me/policy.json")), "UTF-8");
            check(mine.contains("\"" + filesRoot + "/profiles/later\""), "running policy gains the new profile");
            ShellGuard.publish(data.toFile(), files.toFile(), "", Arrays.asList("me"));
            mine = new String(Files.readAllBytes(files.resolve("guard/me/policy.json")), "UTF-8");
            check(mine.contains("/profiles/later\""), "an older list does not take it out again");
            check(!mine.contains("/profiles/me\""), "own profile stays allowed");
            check(Files.exists(files.resolve("guard/later/policy.json")), "the new profile has its own policy");
        } finally {
            if (Files.exists(root)) Files.walk(root).sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        }
        System.out.println("PASS: " + checks + " checks");
    }
}
