package nl.fiechtor.agent;

import java.io.IOException;
import java.util.*;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.schema.CoreSchema;

// Pure-Java reading of a SKILL.md's YAML frontmatter as plain maps, lists, text, numbers,
// booleans and null, and its comparison with the JSON a server sent for it.
final class Yaml {
    private Yaml() {}

    // The offset just after the line that closes the frontmatter, or -1 without frontmatter.
    static int frontmatterEnd(String content) {
        int at = content.startsWith("\ufeff") ? 1 : 0;
        boolean first = true;
        while (at < content.length()) {
            int end = content.indexOf('\n', at);
            int next = end < 0 ? content.length() : end + 1;
            String line = content.substring(at, end < 0 ? content.length() : end);
            if (first ? !line.trim().equals("---") || !line.startsWith("---") : line.startsWith("---") && line.trim().equals("---"))
                return first ? -1 : next;
            first = false;
            at = next;
        }
        return -1;
    }

    static Map<?,?> frontmatter(String content) throws IOException {
        int end = frontmatterEnd(content);
        if (end < 0) throw new IOException("SKILL.md has no frontmatter.");
        String text = content.substring(content.indexOf('\n') + 1, end);
        text = text.substring(0, text.lastIndexOf("---"));
        Object value;
        try {
            value = new Load(LoadSettings.builder().setSchema(new CoreSchema()).setAllowDuplicateKeys(false)
                .setMaxAliasesForCollections(20).build()).loadFromString(text);
        } catch (RuntimeException | StackOverflowError e) {
            throw new IOException("The frontmatter of SKILL.md is not valid YAML.");
        }
        if (!(value instanceof Map)) throw new IOException("The frontmatter of SKILL.md is not a list of fields.");
        return (Map<?,?>) value;
    }

    // Whether a YAML value and a JSON value (from Json) say the same.
    static boolean same(Object yaml, Object json) {
        if (yaml == null || json == null) return yaml == json;
        if (yaml instanceof Number && json instanceof Number)
            return ((Number) yaml).doubleValue() == ((Number) json).doubleValue();
        if (yaml instanceof Map && json instanceof Map) {
            Map<?,?> a = (Map<?,?>) yaml, b = (Map<?,?>) json;
            if (a.size() != b.size()) return false;
            for (Map.Entry<?,?> e : a.entrySet()) {
                String key = String.valueOf(e.getKey());
                if (!b.containsKey(key) || !same(e.getValue(), b.get(key))) return false;
            }
            return true;
        }
        if (yaml instanceof List && json instanceof List) {
            List<?> a = (List<?>) yaml, b = (List<?>) json;
            if (a.size() != b.size()) return false;
            for (int i = 0; i < a.size(); i++) if (!same(a.get(i), b.get(i))) return false;
            return true;
        }
        return (yaml instanceof String || yaml instanceof Boolean) && yaml.equals(json);
    }
}
