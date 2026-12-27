package nl.fiechtor.agent;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;

// Pure-Java skills that an MCP server offers (io.modelcontextprotocol/skills): the entries of its
// list, what keeps one from being imported, and the checked download of one skill's files.
final class McpSkills {
    static final String EXTENSION = "io.modelcontextprotocol/skills";
    private static final String TAIL = "/" + Skills.SKILL_FILE;
    private static final int MAX_URI = 1000;
    private McpSkills() {}

    static final class FileRef {
        final String uri, path, digest;
        final long size;
        FileRef(String uri, String path, String digest, long size) {
            this.uri = uri; this.path = path; this.digest = digest; this.size = size;
        }
    }

    static final class Entry {
        final String uri;
        String name = "", description = "";
        Map<?,?> frontmatter = Collections.emptyMap();
        boolean dynamic;
        // SKILL.md first.
        final ArrayList<FileRef> files = new ArrayList<>();
        // Why it cannot be imported, or null.
        String problem;
        Entry(String uri) { this.uri = uri; }

        // The same for two entries with the same files and contents.
        String manifest() {
            TreeSet<String> lines = new TreeSet<>();
            for (FileRef f : files) lines.add(f.digest + " " + f.path);
            return McpServers.sha256(String.join("\n", lines));
        }
    }

    static final class Listing {
        final ArrayList<Entry> skills = new ArrayList<>();
        // The server was asked with the stateless protocol revision, and must be again for the files.
        boolean modern;
        // Why the list is missing or incomplete, or null.
        String problem;
    }

    static boolean declared(Map<?,?> capabilities) {
        Object extensions = capabilities == null ? null : capabilities.get("extensions");
        return extensions instanceof Map && ((Map<?,?>) extensions).get(EXTENSION) instanceof Map;
    }

    private static String clip(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }

    // ---- entries ----

    // Null for an entry without a usable URI: there is nothing to show or import.
    static Entry parse(Object raw) {
        if (!(raw instanceof Map)) return null;
        Map<?,?> map = (Map<?,?>) raw;
        if (!(map.get("uri") instanceof String)) return null;
        String uri = (String) map.get("uri");
        if (uri.length() > MAX_URI || !uri.matches("[\\x21-\\x7e]+")) return null;
        Entry e = new Entry(uri);
        if (map.get("frontmatter") instanceof Map) e.frontmatter = (Map<?,?>) map.get("frontmatter");
        if (e.frontmatter.get("name") instanceof String) e.name = (String) e.frontmatter.get("name");
        if (e.frontmatter.get("description") instanceof String) e.description = (String) e.frontmatter.get("description");
        e.dynamic = "dynamic".equals(map.get("resources"));
        try { check(e, map.get("resources")); }
        catch (IllegalArgumentException ex) { e.problem = clip(ex.getMessage(), 300); }
        // An over-long name or description is refused above; only so much of it is ever drawn.
        e.name = clip(e.name, 80);
        e.description = clip(e.description, Skills.MAX_DESCRIPTION);
        return e;
    }

    private static void check(Entry e, Object resources) {
        if (!e.uri.endsWith(TAIL)) throw new IllegalArgumentException("Its address does not end in /SKILL.md.");
        Skills.checkName(e.name);
        BuiltinSkills.checkNotReserved(e.name);
        Skills.checkDescription(e.description);
        String base = e.uri.substring(0, e.uri.length() - Skills.SKILL_FILE.length());
        String folder = base.substring(0, base.length() - 1);
        if (!e.name.equals(decode(folder.substring(folder.lastIndexOf('/') + 1))))
            throw new IllegalArgumentException("Its name does not match its address.");
        if (e.dynamic) throw new IllegalArgumentException("The server generates this skill on request, so its files can't be checked or imported.");
        if (!(resources instanceof List)) throw new IllegalArgumentException("The server sent no file list for it.");
        List<?> list = (List<?>) resources;
        if (list.size() > Skills.MAX_PENDING_FILES)
            throw new IllegalArgumentException("It has " + list.size() + " files; at most " + Skills.MAX_PENDING_FILES + " can be reviewed.");
        HashSet<String> paths = new HashSet<>();
        long total = 0;
        for (Object item : list) {
            Map<?,?> file = item instanceof Map ? (Map<?,?>) item : Collections.emptyMap();
            Object uri = file.get("uri"), digest = file.get("digest"), size = file.get("size");
            if (!(uri instanceof String) || ((String) uri).length() > MAX_URI || !((String) uri).startsWith(base)
                    || !((String) uri).matches("[\\x21-\\x7e]+"))
                throw new IllegalArgumentException("Its file list has an address outside the skill.");
            String path = relativePath(((String) uri).substring(base.length()));
            String shown = Proposals.visibleText(path);
            if (!(digest instanceof String) || !((String) digest).matches("sha256:[0-9a-f]{64}"))
                throw new IllegalArgumentException("The server sent no valid checksum for " + shown + ".");
            if (!(size instanceof Long) || (Long) size < 0)
                throw new IllegalArgumentException("The server sent no valid size for " + shown + ".");
            if (!paths.add(path)) throw new IllegalArgumentException("Its file list has " + shown + " twice.");
            long bytes = (Long) size;
            if (bytes > Skills.PREVIEW_LIMIT)
                throw new IllegalArgumentException("Its file " + shown + " is too large to review (over " + Skills.PREVIEW_LIMIT / 1024 + " KiB).");
            total += bytes;
            FileRef ref = new FileRef((String) uri, path, (String) digest, bytes);
            if (path.equals(Skills.SKILL_FILE)) e.files.add(0, ref); else e.files.add(ref);
        }
        if (total > Skills.MAX_PENDING_BYTES)
            throw new IllegalArgumentException("Its files are too large to review (over " + Skills.MAX_PENDING_BYTES / 1024 + " KiB in total).");
        if (e.files.isEmpty() || !e.files.get(0).uri.equals(e.uri))
            throw new IllegalArgumentException("Its file list has no SKILL.md.");
    }

    // The part of a file's URI below the skill folder, as a path that cannot leave that folder.
    private static String relativePath(String raw) {
        if (raw.indexOf('?') >= 0 || raw.indexOf('#') >= 0) throw new IllegalArgumentException("Its file list has an invalid address.");
        StringBuilder out = new StringBuilder();
        for (String part : raw.split("/", -1)) {
            String name = decode(part);
            Skills.safeSegment(name);
            for (int i = 0; i < name.length(); i++)
                if (Character.isISOControl(name.charAt(i))) throw new IllegalArgumentException("The skill has a file name that is not allowed.");
            if (out.length() > 0) out.append('/');
            out.append(name);
        }
        return out.toString();
    }

    private static String decode(String segment) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if (c != '%') { out.write(c); continue; }
            String hex = i + 3 <= segment.length() ? segment.substring(i + 1, i + 3) : "";
            if (!hex.matches("[0-9A-Fa-f]{2}")) throw new IllegalArgumentException("The skill has an address that is not valid.");
            out.write(Integer.parseInt(hex, 16));
            i += 2;
        }
        String text = text(out.toByteArray());
        if (text == null) throw new IllegalArgumentException("The skill has an address that is not valid.");
        return text;
    }

    private static String text(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) { return null; }
    }

    // ---- download ----

    interface Reader { byte[] read(String uri) throws IOException; }

    // Writes the skill's files below dest. Every file must be what the entry said, and SKILL.md is
    // read and checked before anything else is asked for.
    static void download(Entry e, Reader reader, File dest) throws IOException {
        if (e.problem != null) throw new IOException(e.problem);
        for (FileRef f : e.files) {
            byte[] data = reader.read(f.uri);
            String shown = Proposals.visibleText(f.path);
            if (data.length != f.size || !f.digest.equals("sha256:" + sha256(data)))
                throw new IOException("The " + (data.length != f.size ? "size" : "checksum") + " of " + shown
                    + " is not what the server listed. The skill may have changed: refresh the server and try again.");
            if (f.path.equals(Skills.SKILL_FILE)) checkFrontmatter(e, data);
            File target = new File(dest, f.path);
            File parent = target.getParentFile();
            if ((!parent.isDirectory() && !parent.mkdirs()) || target.exists())
                throw new IOException("The skill's file " + shown + " cannot be saved.");
            Files.write(target.toPath(), data);
        }
        String problem = Skills.submissionProblem(dest);
        if (problem != null) throw new IOException(problem);
    }

    private static void checkFrontmatter(Entry e, byte[] data) throws IOException {
        String content = text(data);
        if (content == null) throw new IOException("SKILL.md is not readable UTF-8 text.");
        Map<?,?> actual = Yaml.frontmatter(content);
        boolean same;
        try { same = Yaml.same(actual, e.frontmatter); }
        catch (StackOverflowError deep) { same = false; }
        if (!same) throw new IOException("The frontmatter of SKILL.md is not what the server listed.");
    }

    private static String sha256(byte[] data) {
        try {
            StringBuilder b = new StringBuilder();
            for (byte x : MessageDigest.getInstance("SHA-256").digest(data)) b.append(String.format("%02x", x & 0xff));
            return b.toString();
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
}
