package nl.fiechtor.agent;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

// Pure-Java validation, exact snapshot copy and diff for skills: a directory with SKILL.md.
// The app's own store uses one version directory per approved or pending version; the skill
// directory inside it is an exact copy of the files the owner or Builder supplied.
final class Skills {
    static final String SKILL_FILE = "SKILL.md";
    static final String INFO_FILE = "info.properties";
    static final int MAX_NAME = 64, MAX_DESCRIPTION = 1024;
    private Skills() {}

    static final class Parsed {
        final String name, description;
        Parsed(String name, String description) { this.name = name; this.description = description; }
    }

    static final class Source {
        final File root;
        final String name, description;
        Source(File root, String name, String description) {
            this.root = root; this.name = name; this.description = description;
        }
    }

    static final class VersionInfo {
        final String name, description, dirName;
        // Fingerprint of the files as the MCP server listed them; empty for any other skill.
        final String manifest;
        VersionInfo(String name, String description, String dirName) { this(name, description, dirName, ""); }
        VersionInfo(String name, String description, String dirName, String manifest) {
            this.name = name; this.description = description; this.dirName = dirName; this.manifest = manifest;
        }
    }

    static final class Change {
        final String type, path;
        Change(String type, String path) { this.type = type; this.path = path; }
    }

    // ---- names and descriptions ----

    static String sanitizeName(String raw) {
        String s = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        s = s.replaceAll("[^a-z0-9-]+", "-").replaceAll("-{2,}", "-");
        s = s.replaceAll("^-+|-+$", "");
        if (s.length() > MAX_NAME) s = s.substring(0, MAX_NAME).replaceAll("-+$", "");
        return s.isEmpty() ? "skill" : s;
    }

    static void checkName(String name) {
        if (name == null || name.isEmpty()) throw new IllegalArgumentException("SKILL.md needs a name.");
        if (name.length() > MAX_NAME)
            throw new IllegalArgumentException("Skill name has more than " + MAX_NAME + " characters.");
        if (!name.matches("[a-z0-9-]+"))
            throw new IllegalArgumentException("Skill name uses lowercase letters, digits and hyphens only.");
        if (name.startsWith("-") || name.endsWith("-"))
            throw new IllegalArgumentException("Skill name must not start or end with a hyphen.");
        if (name.contains("--"))
            throw new IllegalArgumentException("Skill name must not contain two hyphens in a row.");
    }

    static void checkDescription(String description) {
        if (description == null || description.trim().isEmpty())
            throw new IllegalArgumentException("SKILL.md needs a description in its frontmatter.");
        if (description.length() > MAX_DESCRIPTION)
            throw new IllegalArgumentException("Skill description has more than " + MAX_DESCRIPTION + " characters.");
    }

    static String safeSegment(String raw) {
        if (raw == null || raw.isEmpty() || raw.equals(".") || raw.equals("..")
            || raw.indexOf('/') >= 0 || raw.indexOf('\\') >= 0 || raw.indexOf('\0') >= 0)
            throw new IllegalArgumentException("The skill has a file name that is not allowed.");
        return raw;
    }

    // ---- SKILL.md parsing ----

    // Reads and checks a skill directory. A missing frontmatter name falls back to the supplied
    // folder/zip name, sanitized into a valid skill name the way the engine derives it.
    static Source prepareSource(File sourceDir, String fallbackBaseName) throws IOException {
        File root = locateRoot(sourceDir);
        String fallback = root.equals(sourceDir) ? fallbackBaseName : root.getName();
        if (fallback == null || fallback.trim().isEmpty()) fallback = sourceDir.getName();
        Parsed parsed = inspect(root, fallback);
        BuiltinSkills.checkNotReserved(parsed.name);
        return new Source(root, parsed.name, parsed.description);
    }

    static Source prepareSource(File sourceDir) throws IOException {
        return prepareSource(sourceDir, sourceDir == null ? null : sourceDir.getName());
    }

    static File locateRoot(File sourceDir) throws IOException {
        if (sourceDir == null || !Files.isDirectory(sourceDir.toPath(), LinkOption.NOFOLLOW_LINKS)
            || Files.isSymbolicLink(sourceDir.toPath()))
            throw new IllegalArgumentException("Choose a folder or zip that contains a SKILL.md.");
        File direct = new File(sourceDir, SKILL_FILE);
        if (isRegularFile(direct)) return sourceDir;
        File[] children = sourceDir.listFiles();
        if (children == null) throw new IOException("Could not read the skill folder.");
        ArrayList<File> dirs = new ArrayList<>();
        boolean otherFiles = false;
        for (File child : children) {
            String name = child.getName();
            if (name.equals("__MACOSX") || name.equals(".DS_Store")) continue;
            if (Files.isDirectory(child.toPath(), LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(child.toPath()))
                dirs.add(child);
            else otherFiles = true;
        }
        if (dirs.size() == 1 && !otherFiles && isRegularFile(new File(dirs.get(0), SKILL_FILE)))
            return dirs.get(0);
        throw new IllegalArgumentException("No SKILL.md found. Choose a folder or zip that contains a SKILL.md at its top level.");
    }

    static Parsed inspect(File skillDir, String fallbackName) throws IOException {
        File file = new File(skillDir, SKILL_FILE);
        if (!isRegularFile(file)) throw new IOException("SKILL.md is missing.");
        String content = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        Map<String,String> front = parseFrontmatter(content);
        String description = front.get("description");
        checkDescription(description);
        String declared = front.get("name");
        String name;
        if (declared != null && !declared.trim().isEmpty()) {
            name = declared.trim();
            checkName(name);
        } else {
            name = sanitizeName(fallbackName);
        }
        return new Parsed(name, description.trim());
    }

    static boolean isRegularFile(File file) {
        return file != null && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)
            && !Files.isSymbolicLink(file.toPath());
    }

    static Map<String,String> parseFrontmatter(String content) throws IOException {
        if (content == null) content = "";
        // Files that are not quite YAML still go through the lenient reader below.
        try {
            Map<?,?> yaml = Yaml.frontmatter(content);
            Object name = yaml.get("name"), description = yaml.get("description");
            if (description instanceof String && (name == null || name instanceof String)) {
                LinkedHashMap<String,String> out = new LinkedHashMap<>();
                if (name != null) out.put("name", (String) name);
                out.put("description", (String) description);
                return out;
            }
        } catch (IOException ignored) {}
        if (content.startsWith("\ufeff")) content = content.substring(1);
        content = content.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = content.split("\n", -1);
        if (lines.length == 0 || !lines[0].equals("---")) return new LinkedHashMap<>();
        int end = -1;
        for (int i = 1; i < lines.length; i++) if (lines[i].trim().equals("---")) { end = i; break; }
        if (end < 0) return new LinkedHashMap<>();
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        int i = 1;
        while (i < end) {
            String line = lines[i++];
            if (line.trim().isEmpty() || line.trim().startsWith("#")) continue;
            if (line.charAt(0) == ' ' || line.charAt(0) == '\t') continue;
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String key = line.substring(0, colon).trim();
            String rest = line.substring(colon + 1).trim();
            if (!key.equals("name") && !key.equals("description")) continue;
            if (rest.startsWith("|") || rest.startsWith(">")) {
                boolean folded = rest.charAt(0) == '>';
                String header = rest.substring(1).trim();
                boolean strip = header.startsWith("-");
                boolean keep = header.startsWith("+");
                ArrayList<String> block = new ArrayList<>();
                while (i < end) {
                    String next = lines[i];
                    if (next.trim().isEmpty()) { block.add(""); i++; continue; }
                    if (next.charAt(0) == ' ' || next.charAt(0) == '\t') { block.add(next); i++; continue; }
                    break;
                }
                int indent = Integer.MAX_VALUE;
                for (String b : block) if (!b.trim().isEmpty()) {
                    int n = 0;
                    while (n < b.length() && (b.charAt(n) == ' ' || b.charAt(n) == '\t')) n++;
                    if (n < indent) indent = n;
                }
                if (indent == Integer.MAX_VALUE) indent = 0;
                StringBuilder sb = new StringBuilder();
                for (int j = 0; j < block.size(); j++) {
                    String b = block.get(j);
                    String text = b.length() >= indent ? b.substring(indent) : "";
                    if (folded) {
                        if (text.trim().isEmpty()) sb.append('\n');
                        else {
                            if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append(' ');
                            sb.append(text.trim());
                        }
                    } else {
                        if (j > 0) sb.append('\n');
                        sb.append(text);
                    }
                }
                String value = sb.toString();
                if (!keep) {
                    int cut = value.length();
                    while (cut > 0 && value.charAt(cut - 1) == '\n') cut--;
                    value = value.substring(0, cut) + (strip ? "" : "\n");
                }
                out.put(key, value.trim());
            } else if (rest.startsWith("\"")) {
                out.put(key, parseDoubleQuoted(rest));
            } else if (rest.startsWith("'")) {
                out.put(key, parseSingleQuoted(rest));
            } else {
                String value = stripComment(rest);
                StringBuilder sb = new StringBuilder(value);
                while (i < end) {
                    String next = lines[i];
                    if (next.trim().isEmpty()) break;
                    if (next.charAt(0) == ' ' || next.charAt(0) == '\t') {
                        String text = next.trim();
                        if (!text.startsWith("#")) {
                            if (sb.length() > 0) sb.append(' ');
                            sb.append(text);
                        }
                        i++;
                    } else break;
                }
                out.put(key, sb.toString().trim());
            }
        }
        return out;
    }

    private static String stripComment(String value) {
        if (value.startsWith("#")) return "";
        int cut = value.indexOf(" #");
        return (cut >= 0 ? value.substring(0, cut) : value).trim();
    }

    private static String parseDoubleQuoted(String rest) throws IOException {
        StringBuilder b = new StringBuilder();
        int i = 1;
        boolean closed = false;
        while (i < rest.length()) {
            char c = rest.charAt(i++);
            if (c == '"') { closed = true; break; }
            if (c != '\\') { b.append(c); continue; }
            if (i >= rest.length()) break;
            char e = rest.charAt(i++);
            switch (e) {
                case '"': b.append('"'); break;
                case '\\': b.append('\\'); break;
                case '/': b.append('/'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'n': b.append('\n'); break;
                case 'r': b.append('\r'); break;
                case 't': b.append('\t'); break;
                case ' ': b.append(' '); break;
                case 'u':
                    if (i + 4 > rest.length()) throw new IOException("SKILL.md frontmatter has an invalid escape.");
                    try { b.append((char) Integer.parseInt(rest.substring(i, i + 4), 16)); }
                    catch (NumberFormatException ex) { throw new IOException("SKILL.md frontmatter has an invalid escape."); }
                    i += 4;
                    break;
                default: throw new IOException("SKILL.md frontmatter has an invalid escape.");
            }
        }
        if (!closed) throw new IOException("SKILL.md frontmatter has an unclosed quote.");
        String tail = rest.substring(i).trim();
        if (!tail.isEmpty() && !tail.startsWith("#"))
            throw new IOException("SKILL.md frontmatter has text after a quoted value.");
        return b.toString();
    }

    private static String parseSingleQuoted(String rest) throws IOException {
        StringBuilder b = new StringBuilder();
        int i = 1;
        boolean closed = false;
        while (i < rest.length()) {
            char c = rest.charAt(i++);
            if (c == '\'') {
                if (i < rest.length() && rest.charAt(i) == '\'') { b.append('\''); i++; }
                else { closed = true; break; }
            } else b.append(c);
        }
        if (!closed) throw new IOException("SKILL.md frontmatter has an unclosed quote.");
        String tail = rest.substring(i).trim();
        if (!tail.isEmpty() && !tail.startsWith("#"))
            throw new IOException("SKILL.md frontmatter has text after a quoted value.");
        return b.toString();
    }

    // ---- exact copies ----

    static VersionInfo buildVersionDir(Source source, File targetVersionDir) throws IOException {
        if (targetVersionDir.exists()) throw new IOException("That skill version already exists.");
        if (!targetVersionDir.mkdirs()) throw new IOException("Could not create the skill store folder.");
        try {
            VersionInfo info = new VersionInfo(source.name, source.description, source.name);
            writeVersionInfo(targetVersionDir, info);
            copyTree(source.root, new File(targetVersionDir, info.dirName));
            Parsed check = inspect(new File(targetVersionDir, info.dirName), info.name);
            if (!check.name.equals(info.name) || !check.description.equals(info.description))
                throw new IOException("The skill changed while it was being copied.");
            return info;
        } catch (IOException | RuntimeException e) {
            try { Quarantine.deleteTree(targetVersionDir); } catch (IOException ignored) {}
            throw e instanceof IOException ? (IOException) e : new IOException(e.getMessage(), e);
        }
    }

    static void writeVersionInfo(File versionDir, VersionInfo info) throws IOException {
        Properties p = new Properties();
        p.setProperty("name", info.name);
        p.setProperty("description", info.description);
        p.setProperty("dirName", info.dirName);
        if (!info.manifest.isEmpty()) p.setProperty("manifest", info.manifest);
        File file = new File(versionDir, INFO_FILE);
        try (Writer out = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            p.store(out, null);
        }
    }

    static VersionInfo readVersionInfo(File versionDir) throws IOException {
        File file = new File(versionDir, INFO_FILE);
        if (!isRegularFile(file)) throw new IOException("The stored skill information is missing.");
        Properties p = new Properties();
        try (Reader in = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            p.load(in);
        }
        String name = p.getProperty("name", ""), description = p.getProperty("description", ""),
            dirName = p.getProperty("dirName", "");
        checkName(name);
        checkDescription(description);
        safeSegment(dirName);
        if (!dirName.equals(name)) throw new IOException("The stored skill folder does not match its name.");
        return new VersionInfo(name, description.trim(), dirName, p.getProperty("manifest", ""));
    }

    // Validates a stored version and returns the directory holding SKILL.md.
    static File skillDirOf(File versionDir) throws IOException {
        VersionInfo info = readVersionInfo(versionDir);
        File dir = new File(versionDir, info.dirName);
        Parsed parsed = inspect(dir, info.name);
        if (!parsed.name.equals(info.name)) throw new IOException("Its name no longer matches the approved version.");
        return dir;
    }

    static void copyTree(File source, File dest) throws IOException {
        final Path src = source.toPath(), dst = dest.toPath();
        Files.walkFileTree(src, EnumSet.noneOf(FileVisitOption.class), Integer.MAX_VALUE, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                if (attrs.isSymbolicLink()) throw new IOException("Skills cannot contain symlinks.");
                Path target = dst.resolve(src.relativize(dir).toString());
                Files.createDirectories(target);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (attrs.isSymbolicLink() || Files.isSymbolicLink(file))
                    throw new IOException("Skills cannot contain symlinks.");
                if (!attrs.isRegularFile()) throw new IOException("Skills can contain only folders and regular files.");
                Path target = dst.resolve(src.relativize(file).toString());
                Files.createDirectories(target.getParent());
                try (InputStream in = Files.newInputStream(file)) {
                    AtomicFiles.copy(in, target.toFile());
                }
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {
                throw exc;
            }
        });
    }

    // ---- zip import ----

    static void extractZip(InputStream stream, File destDir) throws IOException {
        if (!destDir.mkdirs() && !destDir.isDirectory())
            throw new IOException("Could not create a temporary folder for the zip.");
        HashSet<String> seen = new HashSet<>();
        int files = 0;
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(stream), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (name == null) continue;
                if (entry.isDirectory() || name.endsWith("/") || name.endsWith("\\")) {
                    String dirRaw = name;
                    while (dirRaw.endsWith("/") || dirRaw.endsWith("\\"))
                        dirRaw = dirRaw.substring(0, dirRaw.length() - 1);
                    // Reject unsafe directory entries too; trailing separators are fine.
                    if (!dirRaw.isEmpty()) safeRelativePath(dirRaw);
                    continue;
                }
                String rel = safeRelativePath(name);
                if (isJunk(rel)) continue;
                if (!seen.add(rel)) throw new IOException("The zip contains the same file twice: " + rel);
                File target = new File(destDir, rel);
                File parent = target.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs())
                    throw new IOException("Could not create folders for the zip.");
                try (FileOutputStream out = new FileOutputStream(target)) {
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = zip.read(buf)) != -1) out.write(buf, 0, n);
                }
                files++;
            }
        }
        if (files == 0) throw new IOException("The zip file is empty or not a zip file.");
    }

    private static boolean isJunk(String rel) {
        if (rel.equals("__MACOSX") || rel.startsWith("__MACOSX/")) return true;
        int slash = rel.lastIndexOf('/');
        String base = slash < 0 ? rel : rel.substring(slash + 1);
        return base.equals(".DS_Store");
    }

    static String safeRelativePath(String raw) throws IOException {
        if (raw == null || raw.isEmpty() || raw.indexOf('\0') >= 0)
            throw new IOException("The zip contains an invalid file name.");
        String name = raw.replace('\\', '/');
        if (name.startsWith("/") || name.matches("^[A-Za-z]:.*"))
            throw new IOException("The zip contains an external path: " + raw);
        String[] parts = name.split("/", -1);
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty() || part.equals(".."))
                throw new IOException("The zip contains an unsafe path: " + raw);
            if (part.equals(".")) continue;
            if (out.length() > 0) out.append('/');
            out.append(part);
        }
        if (out.length() == 0) throw new IOException("The zip contains an empty file path.");
        return out.toString();
    }

    // ---- files and diffs for the approval screen ----

    static List<String> listFiles(File root) {
        ArrayList<String> out = new ArrayList<>();
        if (root == null || !Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)) return out;
        try {
            Path base = root.toPath();
            Files.walkFileTree(base, EnumSet.noneOf(FileVisitOption.class), Integer.MAX_VALUE, new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (attrs.isRegularFile()) out.add(base.relativize(file).toString().replace(File.separatorChar, '/'));
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {}
        Collections.sort(out);
        return out;
    }

    // ---- readable file previews for the approval screen ----

    static final int PREVIEW_LIMIT = 64 * 1024;

    static final class PreviewText {
        final boolean present, shown, binary, oversize;
        final long size;
        final String text;
        PreviewText(boolean present, boolean shown, boolean binary, boolean oversize, long size, String text) {
            this.present = present; this.shown = shown; this.binary = binary; this.oversize = oversize;
            this.size = size; this.text = text;
        }
        String note() {
            if (!present) return "";
            if (oversize) return "Oversize file (" + size + " bytes) — not shown.";
            if (binary) return "Binary file (" + size + " bytes) — not shown.";
            return "";
        }
    }

    static final class FilePreview {
        final String type, path;
        final PreviewText oldText, newText;
        FilePreview(String type, String path, PreviewText oldText, PreviewText newText) {
            this.type = type; this.path = path; this.oldText = oldText; this.newText = newText;
        }
    }

    static PreviewText previewFile(File file) {
        if (file == null || !isRegularFile(file))
            return new PreviewText(false, false, false, false, 0, null);
        long size = file.length();
        if (size > PREVIEW_LIMIT)
            return new PreviewText(true, false, false, true, size, null);
        byte[] bytes;
        try { bytes = Files.readAllBytes(file.toPath()); }
        catch (IOException e) { return new PreviewText(true, false, true, false, size, null); }
        for (byte b : bytes) if (b == 0) return new PreviewText(true, false, true, false, bytes.length, null);
        String text;
        try {
            text = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            return new PreviewText(true, false, true, false, bytes.length, null);
        }
        return new PreviewText(true, true, false, false, bytes.length, text);
    }

    static final int MAX_PENDING_FILES = 100;
    static final long MAX_PENDING_BYTES = 512 * 1024;

    // Builder submissions must be readable in full on the review screen: plain UTF-8 text,
    // each file at most PREVIEW_LIMIT, and bounded in number and total size.
    static String submissionProblem(File skillRoot) {
        List<String> files = listFiles(skillRoot);
        if (files.size() > MAX_PENDING_FILES)
            return "A skill can have at most " + MAX_PENDING_FILES + " files to review; this one has " + files.size() + ".";
        long total = 0;
        for (String path : files) {
            String shown = Proposals.visibleText(path);
            PreviewText preview = previewFile(new File(skillRoot, path));
            if (preview.oversize)
                return "Skill file is too large to review (over " + PREVIEW_LIMIT + " bytes): " + shown;
            if (preview.binary)
                return "Skill file is binary or not readable UTF-8 text, so it cannot be reviewed: " + shown;
            total += preview.size;
            if (total > MAX_PENDING_BYTES)
                return "The skill files are too large to review (over " + MAX_PENDING_BYTES + " bytes in total), at " + shown + ".";
        }
        return null;
    }

    static List<FilePreview> reviewChanges(File oldRoot, File newRoot) {
        ArrayList<FilePreview> out = new ArrayList<>();
        for (Change change : diff(oldRoot, newRoot)) {
            File oldFile = oldRoot == null ? null : new File(oldRoot, change.path);
            File newFile = newRoot == null ? null : new File(newRoot, change.path);
            out.add(new FilePreview(change.type, change.path, previewFile(oldFile), previewFile(newFile)));
        }
        return out;
    }

    static List<Change> diff(File oldRoot, File newRoot) {
        LinkedHashMap<String,String> before = hashes(oldRoot), after = hashes(newRoot);
        TreeSet<String> paths = new TreeSet<>();
        paths.addAll(before.keySet());
        paths.addAll(after.keySet());
        ArrayList<Change> out = new ArrayList<>();
        for (String path : paths) {
            String a = before.get(path), b = after.get(path);
            if (a == null) out.add(new Change("added", path));
            else if (b == null) out.add(new Change("removed", path));
            else if (!a.equals(b)) out.add(new Change("changed", path));
        }
        return out;
    }

    private static LinkedHashMap<String,String> hashes(File root) {
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        for (String path : listFiles(root)) {
            try {
                out.put(path, sha256(new File(root, path)));
            } catch (IOException ignored) {
                out.put(path, "");
            }
        }
        return out;
    }

    static String sha256(File file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) != -1) digest.update(buf, 0, n);
            }
            StringBuilder b = new StringBuilder();
            for (byte x : digest.digest()) b.append(String.format("%02x", x & 0xff));
            return b.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
