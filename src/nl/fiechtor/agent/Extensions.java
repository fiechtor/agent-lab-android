package nl.fiechtor.agent;

import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;

// Pure-Java extension manifest, settings, file previews and runtime status. An extension is a
// folder with manifest.json and index.js; the app reads the manifest without running code.
final class Extensions {
    static final String MANIFEST = "manifest.json";
    static final String ENTRY = "index.js";
    static final String STATUS_PREFIX = "agentlab-ext:v1:";
    static final String ENV_LIST = "AGENTLAB_EXTENSIONS";
    static final String ENV_SETTINGS = "AGENT_LAB_EXTENSION_SETTINGS";

    static final int MAX_NAME = 64;
    static final int MAX_DESCRIPTION = 1024;
    static final int MAX_TOOLS = 50;
    static final int MAX_TOOL_NAME = 64;
    static final int MAX_TOOL_DESCRIPTION = 1024;
    static final int MAX_SETTINGS = 32;
    static final int MAX_SETTING_KEY = 64;
    static final int MAX_LABEL = 120;
    static final int MAX_CHOICES = 32;
    static final int MAX_VALUE_LENGTH = 4096;
    static final int MAX_MANIFEST_BYTES = 64 * 1024;

    static final String TYPE_TEXT = "text", TYPE_NUMBER = "number", TYPE_SWITCH = "switch",
        TYPE_CHOICE = "choice", TYPE_SECRET = "secret";
    private static final HashSet<String> TYPES = new HashSet<>(Arrays.asList(
        TYPE_TEXT, TYPE_NUMBER, TYPE_SWITCH, TYPE_CHOICE, TYPE_SECRET));

    private Extensions() {}

    static final class Tool {
        final String name, description;
        Tool(String name, String description) { this.name = name; this.description = description; }
        Tool copy() { return new Tool(name, description); }
    }

    static final class Setting {
        final String key, label, type;
        final boolean required, hasDefault;
        final ArrayList<String> choices;
        final String defaultText;
        Setting(String key, String label, String type, boolean required, List<String> choices,
                boolean hasDefault, String defaultText) {
            this.key = key; this.label = label; this.type = type; this.required = required;
            this.choices = new ArrayList<>(choices);
            this.hasDefault = hasDefault; this.defaultText = defaultText;
        }
    }

    static final class Manifest {
        final String name, description;
        final ArrayList<Tool> tools;
        final ArrayList<Setting> settings;
        Manifest(String name, String description, List<Tool> tools, List<Setting> settings) {
            this.name = name; this.description = description;
            this.tools = new ArrayList<>(tools);
            this.settings = new ArrayList<>(settings);
        }
        Tool tool(String name) {
            for (Tool t : tools) if (t.name.equals(name)) return t;
            return null;
        }
        Setting setting(String key) {
            for (Setting s : settings) if (s.key.equals(key)) return s;
            return null;
        }
    }

    static final class Status {
        final String name, error;
        final boolean ok;
        final ArrayList<String> registered, missing;
        Status(String name, boolean ok, String error, List<String> registered, List<String> missing) {
            this.name = name == null ? "" : name;
            this.ok = ok;
            this.error = error == null ? "" : error;
            this.registered = new ArrayList<>(registered);
            this.missing = new ArrayList<>(missing);
        }
    }

    static final class SettingsSection {
        final String name, json;
        SettingsSection(String name, String json) { this.name = name; this.json = json; }
    }

    // ---- names ----

    static void checkName(String name) {
        if (name == null || name.isEmpty()) throw new IllegalArgumentException("manifest.json needs a name.");
        if (name.length() > MAX_NAME)
            throw new IllegalArgumentException("Extension name has more than " + MAX_NAME + " characters.");
        if (!name.matches("[a-z0-9-]+"))
            throw new IllegalArgumentException("Extension name uses lowercase letters, digits and hyphens only.");
        if (name.startsWith("-") || name.endsWith("-"))
            throw new IllegalArgumentException("Extension name must not start or end with a hyphen.");
        if (name.contains("--"))
            throw new IllegalArgumentException("Extension name must not contain two hyphens in a row.");
    }

    static void checkDescription(String description) {
        if (description == null || description.trim().isEmpty())
            throw new IllegalArgumentException("manifest.json needs a description.");
        if (description.trim().length() > MAX_DESCRIPTION)
            throw new IllegalArgumentException("Extension description has more than " + MAX_DESCRIPTION + " characters.");
    }

    static void checkToolName(String name) {
        if (name == null || name.isEmpty()) throw new IllegalArgumentException("Each tool in manifest.json needs a name.");
        if (name.length() > MAX_TOOL_NAME)
            throw new IllegalArgumentException("Tool name has more than " + MAX_TOOL_NAME + " characters.");
        if (!name.matches("[a-z][a-z0-9_]*"))
            throw new IllegalArgumentException("Tool name \"" + name + "\" must start with a lowercase letter and use lowercase letters, digits and underscores only.");
        if (name.startsWith("phone_"))
            throw new IllegalArgumentException("An extension tool name may not use the phone_ prefix: " + name);
        if (name.startsWith("mcp__"))
            throw new IllegalArgumentException("An extension tool name may not use the mcp__ prefix: " + name);
        if (Grants.tool(name) != null || Builder.isTool(name))
            throw new IllegalArgumentException("Tool name \"" + name + "\" clashes with a built-in tool.");
    }

    static void checkSettingKey(String key) {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("Each setting in manifest.json needs a key.");
        if (key.length() > MAX_SETTING_KEY)
            throw new IllegalArgumentException("Setting key has more than " + MAX_SETTING_KEY + " characters.");
        if (!key.matches("[a-z][a-z0-9_]*"))
            throw new IllegalArgumentException("Setting key \"" + key + "\" must start with a lowercase letter and use lowercase letters, digits and underscores only.");
    }

    // ---- manifest parsing ----

    static Manifest read(File dir) throws IOException {
        if (dir == null || !Skills.isRegularFile(new File(dir, MANIFEST)))
            throw new IOException("manifest.json is missing.");
        File file = new File(dir, MANIFEST);
        if (file.length() > MAX_MANIFEST_BYTES)
            throw new IOException("manifest.json is over " + MAX_MANIFEST_BYTES + " bytes.");
        byte[] bytes = Files.readAllBytes(file.toPath());
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IOException("manifest.json is not UTF-8 text.");
        }
        return parse(text);
    }

    // Validates an extension folder: manifest.json and index.js, with no symlinks.
    static Manifest inspect(File dir) throws IOException {
        if (dir == null || !dir.isDirectory() || Files.isSymbolicLink(dir.toPath()))
            throw new IOException("Choose a folder that contains manifest.json and index.js.");
        Manifest manifest = read(dir);
        File entry = new File(dir, ENTRY);
        if (!Skills.isRegularFile(entry))
            throw new IOException("index.js is missing from the extension folder.");
        return manifest;
    }

    static Manifest parse(String json) {
        Map<String,Object> root = Json.object(json);
        if (root == null) throw new IllegalArgumentException("manifest.json is not a valid JSON object.");
        for (String key : root.keySet())
            if (!Arrays.asList("name", "description", "tools", "settings").contains(key))
                throw new IllegalArgumentException("manifest.json has an unknown field: " + key);
        Object rawName = root.get("name");
        if (!(rawName instanceof String)) throw new IllegalArgumentException("manifest.json needs a name.");
        String name = ((String) rawName).trim();
        checkName(name);
        Object rawDescription = root.get("description");
        if (!(rawDescription instanceof String)) throw new IllegalArgumentException("manifest.json needs a description.");
        String description = ((String) rawDescription).trim();
        checkDescription(description);

        Object rawTools = root.get("tools");
        if (!(rawTools instanceof List)) throw new IllegalArgumentException("manifest.json needs a tools array.");
        List<?> toolList = (List<?>) rawTools;
        if (toolList.isEmpty()) throw new IllegalArgumentException("manifest.json must list at least one tool.");
        if (toolList.size() > MAX_TOOLS)
            throw new IllegalArgumentException("An extension can list at most " + MAX_TOOLS + " tools.");
        ArrayList<Tool> tools = new ArrayList<>();
        HashSet<String> toolNames = new HashSet<>();
        for (Object rawTool : toolList) {
            if (!(rawTool instanceof Map)) throw new IllegalArgumentException("Each tool in manifest.json must be an object.");
            Map<?,?> tool = (Map<?,?>) rawTool;
            for (Object key : tool.keySet())
                if (!(key instanceof String) || !Arrays.asList("name", "description").contains(key))
                    throw new IllegalArgumentException("A manifest.json tool has an unknown field: " + key);
            Object raw = tool.get("name");
            if (!(raw instanceof String)) throw new IllegalArgumentException("Each tool in manifest.json needs a name.");
            String toolName = ((String) raw).trim();
            checkToolName(toolName);
            if (!toolNames.add(toolName))
                throw new IllegalArgumentException("manifest.json lists the tool " + toolName + " twice.");
            Object rawDesc = tool.get("description");
            if (!(rawDesc instanceof String) || ((String) rawDesc).trim().isEmpty())
                throw new IllegalArgumentException("manifest.json needs a description for tool " + toolName + ".");
            String toolDesc = ((String) rawDesc).trim();
            if (toolDesc.length() > MAX_TOOL_DESCRIPTION)
                throw new IllegalArgumentException("Tool description for " + toolName + " has more than " + MAX_TOOL_DESCRIPTION + " characters.");
            tools.add(new Tool(toolName, toolDesc));
        }

        ArrayList<Setting> settings = new ArrayList<>();
        if (root.containsKey("settings")) {
            Object rawSettings = root.get("settings");
            if (!(rawSettings instanceof List)) throw new IllegalArgumentException("manifest.json settings must be an array.");
            List<?> list = (List<?>) rawSettings;
            if (list.size() > MAX_SETTINGS)
                throw new IllegalArgumentException("An extension can have at most " + MAX_SETTINGS + " settings.");
            HashSet<String> keys = new HashSet<>();
            for (Object rawSetting : list) {
                if (!(rawSetting instanceof Map)) throw new IllegalArgumentException("Each setting in manifest.json must be an object.");
                Map<?,?> setting = (Map<?,?>) rawSetting;
                for (Object key : setting.keySet())
                    if (!(key instanceof String) || !Arrays.asList("key", "label", "type", "required", "choices", "default").contains(key))
                        throw new IllegalArgumentException("A manifest.json setting has an unknown field: " + key);
                Object rawKey = setting.get("key");
                if (!(rawKey instanceof String)) throw new IllegalArgumentException("Each setting in manifest.json needs a key.");
                String key = ((String) rawKey).trim();
                checkSettingKey(key);
                if (!keys.add(key)) throw new IllegalArgumentException("manifest.json lists the setting " + key + " twice.");
                Object rawLabel = setting.get("label");
                if (!(rawLabel instanceof String) || ((String) rawLabel).trim().isEmpty())
                    throw new IllegalArgumentException("Setting " + key + " needs a label.");
                String label = ((String) rawLabel).trim();
                if (label.length() > MAX_LABEL)
                    throw new IllegalArgumentException("Setting " + key + " label has more than " + MAX_LABEL + " characters.");
                Object rawType = setting.get("type");
                if (!(rawType instanceof String)) throw new IllegalArgumentException("Setting " + key + " needs a type.");
                String type = ((String) rawType).trim();
                if (!TYPES.contains(type))
                    throw new IllegalArgumentException("Setting " + key + " has an unknown type: " + type);
                boolean required = false;
                if (setting.containsKey("required")) {
                    Object rawRequired = setting.get("required");
                    if (!(rawRequired instanceof Boolean))
                        throw new IllegalArgumentException("Setting " + key + " required must be true or false.");
                    required = (Boolean) rawRequired;
                }
                ArrayList<String> choices = new ArrayList<>();
                if (setting.containsKey("choices")) {
                    if (!TYPE_CHOICE.equals(type))
                        throw new IllegalArgumentException("Only choice settings can have choices: " + key);
                    Object rawChoices = setting.get("choices");
                    if (!(rawChoices instanceof List))
                        throw new IllegalArgumentException("Setting " + key + " choices must be an array.");
                    List<?> choiceList = (List<?>) rawChoices;
                    if (choiceList.isEmpty() || choiceList.size() > MAX_CHOICES)
                        throw new IllegalArgumentException("Setting " + key + " needs between 1 and " + MAX_CHOICES + " choices.");
                    HashSet<String> seen = new HashSet<>();
                    for (Object rawChoice : choiceList) {
                        if (!(rawChoice instanceof String) || ((String) rawChoice).trim().isEmpty())
                            throw new IllegalArgumentException("Setting " + key + " has an invalid choice.");
                        String choice = ((String) rawChoice).trim();
                        if (choice.length() > MAX_LABEL)
                            throw new IllegalArgumentException("Setting " + key + " has a choice over " + MAX_LABEL + " characters.");
                        if (!seen.add(choice))
                            throw new IllegalArgumentException("Setting " + key + " lists the choice " + choice + " twice.");
                        choices.add(choice);
                    }
                } else if (TYPE_CHOICE.equals(type)) {
                    throw new IllegalArgumentException("Choice setting " + key + " needs choices.");
                }
                boolean hasDefault = false;
                String defaultText = "";
                if (setting.containsKey("default") && setting.get("default") != null) {
                    Object rawDefault = setting.get("default");
                    hasDefault = true;
                    defaultText = defaultValueText(key, type, choices, rawDefault);
                }
                settings.add(new Setting(key, label, type, required, choices, hasDefault, defaultText));
            }
        }
        return new Manifest(name, description, tools, settings);
    }

    private static String defaultValueText(String key, String type, List<String> choices, Object raw) {
        if (TYPE_SWITCH.equals(type)) {
            if (!(raw instanceof Boolean))
                throw new IllegalArgumentException("Setting " + key + " default must be true or false.");
            return ((Boolean) raw) ? "true" : "false";
        }
        if (TYPE_NUMBER.equals(type)) {
            if (!(raw instanceof Number))
                throw new IllegalArgumentException("Setting " + key + " default must be a number.");
            double d = ((Number) raw).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d))
                throw new IllegalArgumentException("Setting " + key + " default must be a finite number.");
            if (raw instanceof Long || raw instanceof Integer) return String.valueOf(((Number) raw).longValue());
            return BigDecimal.valueOf(d).stripTrailingZeros().toPlainString();
        }
        if (!(raw instanceof String))
            throw new IllegalArgumentException("Setting " + key + " default must be text.");
        String text = (String) raw;
        if (text.length() > MAX_VALUE_LENGTH)
            throw new IllegalArgumentException("Setting " + key + " default is too long.");
        if (TYPE_CHOICE.equals(type)) {
            if (!choices.contains(text))
                throw new IllegalArgumentException("Setting " + key + " default is not one of its choices.");
        }
        return text;
    }

    // ---- settings ----

    static String checkSettingValue(Setting setting, String raw) {
        if (raw == null) return null;
        if (TYPE_SWITCH.equals(setting.type)) {
            String value = raw.trim().toLowerCase(Locale.ROOT);
            if (value.equals("true")) return "true";
            if (value.equals("false")) return "false";
            if (value.isEmpty()) return null;
            throw new IllegalArgumentException("Setting \"" + setting.label + "\" must be true or false.");
        }
        if (TYPE_NUMBER.equals(setting.type)) {
            String value = raw.trim();
            if (value.isEmpty()) return null;
            BigDecimal number;
            try { number = new BigDecimal(value); }
            catch (NumberFormatException e) { throw new IllegalArgumentException("Setting \"" + setting.label + "\" must be a number."); }
            if (number.abs().compareTo(BigDecimal.ONE.movePointRight(308)) > 0)
                throw new IllegalArgumentException("Setting \"" + setting.label + "\" is too large.");
            return number.stripTrailingZeros().toPlainString();
        }
        String value = raw;
        if (value.length() > MAX_VALUE_LENGTH)
            throw new IllegalArgumentException("Setting \"" + setting.label + "\" is over " + MAX_VALUE_LENGTH + " characters.");
        if (TYPE_CHOICE.equals(setting.type)) {
            value = value.trim();
            if (value.isEmpty()) return null;
            if (!setting.choices.contains(value))
                throw new IllegalArgumentException("Setting \"" + setting.label + "\" must be one of its choices.");
            return value;
        }
        if (TYPE_TEXT.equals(setting.type) || TYPE_SECRET.equals(setting.type))
            return value.trim().isEmpty() ? null : value;
        throw new IllegalArgumentException("Unknown setting type.");
    }

    // Validates a form's text values and returns only the stored non-empty values for manifest keys.
    static LinkedHashMap<String,String> normalizeValues(Manifest manifest, Map<String,String> raw) {
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        if (raw == null) return out;
        for (Setting setting : manifest.settings) {
            String value = checkSettingValue(setting, raw.get(setting.key));
            if (value != null) out.put(setting.key, value);
        }
        return out;
    }

    // Values as the extension sees them: stored values with manifest defaults filled in.
    static LinkedHashMap<String,String> effective(Manifest manifest, Map<String,String> stored) {
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        for (Setting setting : manifest.settings) {
            String value = null;
            if (stored != null) {
                try { value = checkSettingValue(setting, stored.get(setting.key)); }
                catch (IllegalArgumentException ignored) { value = null; }
            }
            if (value == null && setting.hasDefault) value = setting.defaultText;
            if (value == null && TYPE_SWITCH.equals(setting.type)) value = "false";
            if (value != null) out.put(setting.key, value);
        }
        return out;
    }

    // Values to prefill a form, with an empty string for an unset text/number/choice/secret field.
    static LinkedHashMap<String,String> formValues(Manifest manifest, Map<String,String> stored) {
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        LinkedHashMap<String,String> values = effective(manifest, stored);
        for (Setting setting : manifest.settings)
            out.put(setting.key, values.containsKey(setting.key) ? values.get(setting.key) : "");
        return out;
    }

    static ArrayList<String> missingRequired(Manifest manifest, Map<String,String> stored) {
        ArrayList<String> missing = new ArrayList<>();
        LinkedHashMap<String,String> values = effective(manifest, stored);
        for (Setting setting : manifest.settings) {
            if (!setting.required) continue;
            String value = values.get(setting.key);
            if (value == null || value.trim().isEmpty()) missing.add(setting.key);
        }
        return missing;
    }

    static String settingsJson(Manifest manifest, Map<String,String> stored) {
        LinkedHashMap<String,String> values = effective(manifest, stored);
        StringBuilder b = new StringBuilder("{");
        boolean first = true;
        for (Setting setting : manifest.settings) {
            if (!values.containsKey(setting.key)) continue;
            if (!first) b.append(',');
            first = false;
            Grants.quote(b, setting.key);
            b.append(':');
            String value = values.get(setting.key);
            if (TYPE_NUMBER.equals(setting.type)) b.append(value);
            else if (TYPE_SWITCH.equals(setting.type)) b.append("true".equals(value) ? "true" : "false");
            else Grants.quote(b, value);
        }
        b.append('}');
        return b.toString();
    }

    static String settingsFileJson(List<SettingsSection> sections) {
        StringBuilder b = new StringBuilder("{");
        boolean first = true;
        if (sections != null) for (SettingsSection section : sections) {
            if (!first) b.append(',');
            first = false;
            Grants.quote(b, section.name);
            b.append(':').append(section.json == null || section.json.isEmpty() ? "{}" : section.json);
        }
        b.append('}');
        return b.toString();
    }

    static String settingsDigest(String settingsJson) {
        return sha256((settingsJson == null ? "" : settingsJson).getBytes(StandardCharsets.UTF_8));
    }

    // ---- files, hashes and diffs ----

    static LinkedHashMap<String,String> fileHashes(File root) {
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        for (String path : Skills.listFiles(root)) {
            try { out.put(path, Skills.sha256(new File(root, path))); }
            catch (IOException ignored) { out.put(path, ""); }
        }
        return out;
    }

    // Stable content digest of every readable file in an extension tree, used to verify the
    // approved copy before a session runs it.
    static String treeDigest(File root) throws IOException {
        if (root == null || !root.isDirectory() || Files.isSymbolicLink(root.toPath()))
            throw new IOException("The approved extension folder is missing.");
        StringBuilder b = new StringBuilder();
        for (String path : Skills.listFiles(root)) {
            File file = new File(root, path);
            if (!Skills.isRegularFile(file)) throw new IOException("The approved extension contains an invalid file: " + path);
            b.append(path.length()).append(':').append(path).append(':')
                .append(Skills.sha256(file)).append('\n');
        }
        return sha256(b.toString().getBytes(StandardCharsets.UTF_8));
    }

    static ArrayList<Skills.Change> changedPaths(Map<String,String> before, Map<String,String> after) {
        LinkedHashMap<String,String> oldMap = before == null ? new LinkedHashMap<String,String>() : new LinkedHashMap<>(before);
        LinkedHashMap<String,String> newMap = after == null ? new LinkedHashMap<String,String>() : new LinkedHashMap<>(after);
        TreeSet<String> paths = new TreeSet<>();
        paths.addAll(oldMap.keySet());
        paths.addAll(newMap.keySet());
        ArrayList<Skills.Change> out = new ArrayList<>();
        for (String path : paths) {
            String a = oldMap.get(path), b = newMap.get(path);
            if (a == null) out.add(new Skills.Change("added", path));
            else if (b == null) out.add(new Skills.Change("removed", path));
            else if (!a.equals(b)) out.add(new Skills.Change("changed", path));
        }
        return out;
    }

    static String encodeHashes(Map<String,String> hashes) {
        StringBuilder b = new StringBuilder();
        if (hashes != null) for (Map.Entry<String,String> e : hashes.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) continue;
            if (b.length() > 0) b.append(',');
            b.append(SkillsBase64.b64(e.getKey())).append(':').append(SkillsBase64.b64(e.getValue()));
        }
        return b.toString();
    }

    static LinkedHashMap<String,String> decodeHashes(String text) {
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        if (text == null || text.isEmpty()) return out;
        for (String part : text.split(",")) {
            int colon = part.indexOf(':');
            if (colon <= 0) continue;
            try {
                out.put(SkillsBase64.unb64(part.substring(0, colon)), SkillsBase64.unb64(part.substring(colon + 1)));
            } catch (IllegalArgumentException ignored) {}
        }
        return out;
    }

    static String encodeValues(Map<String,String> values, Store.Secrets secrets) throws Exception {
        StringBuilder b = new StringBuilder();
        if (values != null) for (Map.Entry<String,String> e : values.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) continue;
            String[] pair = secrets.encrypt(e.getValue());
            if (b.length() > 0) b.append(',');
            b.append(SkillsBase64.b64(e.getKey())).append(':')
                .append(SkillsBase64.b64(pair[0])).append(':').append(SkillsBase64.b64(pair[1]));
        }
        return b.toString();
    }

    static LinkedHashMap<String,String> decodeValues(String encoded, Store.Secrets secrets) {
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        if (encoded == null || encoded.isEmpty()) return out;
        for (String part : encoded.split(",")) {
            String[] fields = part.split(":", -1);
            if (fields.length != 3) continue;
            try {
                String key = SkillsBase64.unb64(fields[0]);
                String value = secrets.decrypt(SkillsBase64.unb64(fields[1]), SkillsBase64.unb64(fields[2]));
                out.put(key, value);
            } catch (Exception ignored) {}
        }
        return out;
    }

    static final class SkillsBase64 {
        static String b64(String s) {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
        }
        static String unb64(String s) {
            int pad = (4 - s.length() % 4) % 4;
            StringBuilder b = new StringBuilder(s);
            for (int i = 0; i < pad; i++) b.append('=');
            return new String(Base64.getUrlDecoder().decode(b.toString()), StandardCharsets.UTF_8);
        }
    }

    static String sha256(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] result = digest.digest(bytes);
            StringBuilder b = new StringBuilder();
            for (byte x : result) b.append(String.format("%02x", x & 0xff));
            return b.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // Builder submissions must be readable in full on the review screen.
    static String submissionProblem(File extensionRoot) {
        List<String> files = Skills.listFiles(extensionRoot);
        if (files.size() > Skills.MAX_PENDING_FILES)
            return "An extension can have at most " + Skills.MAX_PENDING_FILES + " files to review; this one has " + files.size() + ".";
        long total = 0;
        for (String path : files) {
            String shown = Proposals.visibleText(path);
            if (path.equals("node_modules") || path.startsWith("node_modules/")
                    || path.contains("/node_modules/"))
                return "Extensions cannot include node_modules or third-party packages: " + shown;
            Skills.PreviewText preview = Skills.previewFile(new File(extensionRoot, path));
            if (preview.oversize)
                return "Extension file is too large to review (over " + Skills.PREVIEW_LIMIT + " bytes): " + shown;
            if (preview.binary)
                return "Extension file is binary or not readable UTF-8 text, so it cannot be reviewed: " + shown;
            total += preview.size;
            if (total > Skills.MAX_PENDING_BYTES)
                return "The extension files are too large to review (over " + Skills.MAX_PENDING_BYTES + " bytes in total), at " + shown + ".";
            if (path.equals("package.json") || path.endsWith("/package.json")) {
                String problem = packageDependenciesProblem(new File(extensionRoot, path));
                if (problem != null) return problem;
            }
        }
        return null;
    }

    private static String packageDependenciesProblem(File file) {
        Object parsed;
        try {
            parsed = Json.object(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return "package.json could not be read as a JSON object.";
        }
        if (!(parsed instanceof Map)) return "package.json must be a JSON object.";
        Map<?,?> root = (Map<?,?>) parsed;
        for (String key : new String[]{"dependencies", "devDependencies", "optionalDependencies",
                "peerDependencies", "bundledDependencies", "bundleDependencies"}) {
            Object value = root.get(key);
            if (value instanceof Map && !((Map<?,?>) value).isEmpty())
                return "Extensions cannot declare third-party packages in package.json (" + key + ").";
            if (value instanceof List && !((List<?>) value).isEmpty())
                return "Extensions cannot declare third-party packages in package.json (" + key + ").";
        }
        return null;
    }

    static List<Skills.FilePreview> reviewChanges(File oldRoot, File newRoot) {
        ArrayList<Skills.FilePreview> out = new ArrayList<>();
        for (Skills.Change change : Skills.diff(oldRoot, newRoot)) {
            File oldFile = oldRoot == null ? null : new File(oldRoot, change.path);
            File newFile = newRoot == null ? null : new File(newRoot, change.path);
            out.add(new Skills.FilePreview(change.type, change.path,
                Skills.previewFile(oldFile), Skills.previewFile(newFile)));
        }
        return out;
    }

    // All readable draft file previews, computed off the UI thread.
    static LinkedHashMap<String,Skills.PreviewText> filePreviews(File root) {
        LinkedHashMap<String,Skills.PreviewText> out = new LinkedHashMap<>();
        for (String path : Skills.listFiles(root)) out.put(path, Skills.previewFile(new File(root, path)));
        return out;
    }

    // Draft files to show on the test prompt: readable current contents for added and changed paths.
    static List<Skills.FilePreview> draftPreviews(List<Skills.Change> changes,
            Map<String,Skills.PreviewText> previews) {
        ArrayList<Skills.FilePreview> out = new ArrayList<>();
        if (changes == null) return out;
        Skills.PreviewText absent = new Skills.PreviewText(false, false, false, false, 0, null);
        for (Skills.Change change : changes) {
            Skills.PreviewText now = "removed".equals(change.type) ? null
                : (previews == null ? null : previews.get(change.path));
            out.add(new Skills.FilePreview(change.type, change.path, absent, now == null ? absent : now));
        }
        return out;
    }

    // Compares a pending manifest's tools with an approved manifest's tools.
    static ArrayList<Tool> addedTools(Manifest before, Manifest after) {
        ArrayList<Tool> out = new ArrayList<>();
        if (after == null) return out;
        HashSet<String> old = new HashSet<>();
        if (before != null) for (Tool t : before.tools) old.add(t.name);
        for (Tool t : after.tools) if (!old.contains(t.name)) out.add(t);
        return out;
    }

    // ---- wrapper status ----

    static List<Status> parseStatus(String payload) {
        ArrayList<Status> out = new ArrayList<>();
        Object parsed;
        try { parsed = Json.parse(payload == null ? "" : payload); }
        catch (RuntimeException e) { return out; }
        if (!(parsed instanceof List)) return out;
        for (Object item : (List<?>) parsed) {
            if (!(item instanceof Map)) continue;
            Map<?,?> map = (Map<?,?>) item;
            Object name = map.get("name"), ok = map.get("ok"), error = map.get("error");
            ArrayList<String> registered = strings(map.get("registered"));
            ArrayList<String> missing = strings(map.get("missing"));
            out.add(new Status(name instanceof String ? (String) name : "",
                Boolean.TRUE.equals(ok), error instanceof String ? (String) error : "",
                registered, missing));
        }
        return out;
    }

    private static ArrayList<String> strings(Object value) {
        ArrayList<String> out = new ArrayList<>();
        if (value instanceof List) for (Object item : (List<?>) value)
            if (item instanceof String) out.add((String) item);
        return out;
    }

    static String engineEntryJson(String name, String entryPath, List<Tool> tools) {
        StringBuilder b = new StringBuilder("{\"name\":");
        Grants.quote(b, name);
        b.append(",\"entry\":");
        Grants.quote(b, entryPath);
        b.append(",\"tools\":[");
        boolean first = true;
        if (tools != null) for (Tool tool : tools) {
            if (!first) b.append(',');
            first = false;
            b.append("{\"name\":");
            Grants.quote(b, tool.name);
            b.append(",\"description\":");
            Grants.quote(b, tool.description);
            b.append('}');
        }
        b.append("]}");
        return b.toString();
    }

    static String statusPayload(String message) {
        if (message == null || !message.startsWith(STATUS_PREFIX)) return null;
        return message.substring(STATUS_PREFIX.length());
    }

    static String failedNotice(Status status) {
        String name = status == null || status.name.isEmpty() ? "Extension" : "Extension " + status.name;
        String reason = status == null || status.error == null || status.error.trim().isEmpty()
            ? "unknown error." : status.error.trim();
        return name + " failed to load, so this session starts without it: " + reason;
    }
}
