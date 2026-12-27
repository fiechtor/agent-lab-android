package nl.fiechtor.agent;

import java.util.*;

// Pure-Java profile change proposals from the Builder: parsing, validation, dependencies,
// display text, storage format and applying the selected changes to the Store.
final class Proposals {
    static final String CREATE_PROFILE = "create_profile";
    static final String EDIT_PROFILE = "edit_profile";
    static final String DELETE_PROFILE = "delete_profile";
    static final String SET_GRANT = "set_grant";
    static final String ADD_RULE = "add_rule";
    static final String DELETE_RULE = "delete_rule";
    static final String PICK_SKILL = "pick_skill";
    static final String UNPICK_SKILL = "unpick_skill";
    static final String PICK_SERVER = "pick_server";
    static final String UNPICK_SERVER = "unpick_server";
    static final String REMOVE_SKILL = "remove_skill";
    static final String PICK_EXTENSION = "pick_extension";
    static final String UNPICK_EXTENSION = "unpick_extension";
    static final String REMOVE_EXTENSION = "remove_extension";
    static final String NEW_PREFIX = "new:";
    static final int MAX_CHANGES = 80;

    private static final HashSet<String> TYPES = new HashSet<>(Arrays.asList(
        CREATE_PROFILE, EDIT_PROFILE, DELETE_PROFILE, SET_GRANT, ADD_RULE, DELETE_RULE,
        PICK_SKILL, UNPICK_SKILL, PICK_SERVER, UNPICK_SERVER, REMOVE_SKILL,
        PICK_EXTENSION, UNPICK_EXTENSION, REMOVE_EXTENSION));

    static final class Change {
        String type;
        // Target profile: an existing profile id, or NEW_PREFIX + name for one created in this proposal.
        String profile;
        // Profile fields present in a create_profile or edit_profile change.
        LinkedHashSet<String> fields = new LinkedHashSet<>();
        String name, systemPrompt, provider, model, thinking;
        String tool, level;
        LinkedHashMap<String,String> args = new LinkedHashMap<>();
        String skill, server, extension;
        final LinkedHashSet<Integer> dependsOn = new LinkedHashSet<>();

        boolean has(String field) { return fields.contains(field); }
    }

    static final class Proposal {
        String id, reason;
        long time;
        final ArrayList<Change> changes = new ArrayList<>();
    }

    interface ProfileDeleter {
        void delete(Store store, Store.Profile profile) throws Exception;
    }

    static final class Result {
        final LinkedHashSet<String> changedProfiles = new LinkedHashSet<>();
        final LinkedHashSet<String> restartProfiles = new LinkedHashSet<>();
        final LinkedHashSet<String> createdProfiles = new LinkedHashSet<>();
        final LinkedHashSet<String> deletedProfiles = new LinkedHashSet<>();
        final LinkedHashSet<String> removedSkills = new LinkedHashSet<>();
        final LinkedHashSet<String> removedExtensions = new LinkedHashSet<>();
    }

    static final class ApplyError extends Exception {
        final Result partial;
        ApplyError(String message, Result partial) {
            super(message);
            this.partial = partial;
        }
    }

    private Proposals() {}

    // ---- parsing and validation ----

    static Proposal create(Store store, String reason, List<?> rawChanges) {
        Proposal proposal = new Proposal();
        proposal.id = UUID.randomUUID().toString();
        proposal.time = System.currentTimeMillis();
        proposal.reason = Builder.reason(reason);
        proposal.changes.addAll(parseChanges(store, rawChanges));
        computeDependencies(store, proposal.changes);
        validate(store, proposal);
        return proposal;
    }

    static Proposal decode(Store store, String id, String encoded) {
        Map<String,Object> root = Json.object(encoded);
        if (root == null) throw new IllegalArgumentException("Invalid proposal record.");
        Proposal p = new Proposal();
        p.id = id;
        Object reason = root.get("reason");
        p.reason = reason instanceof String ? (String) reason : "";
        p.time = number(root.get("time"), 0L);
        Object raw = root.get("changes");
        if (!(raw instanceof List)) throw new IllegalArgumentException("Invalid proposal changes.");
        for (Object item : (List<?>) raw) {
            if (!(item instanceof Map)) throw new IllegalArgumentException("Invalid proposal change.");
            p.changes.add(decodeChange((Map<?,?>) item));
        }
        computeDependencies(store, p.changes);
        return p;
    }

    private static Change decodeChange(Map<?,?> raw) {
        Change c = new Change();
        c.type = text(raw.get("type"));
        c.profile = text(raw.get("profile"));
        Object fields = raw.get("fields");
        if (fields instanceof List) for (Object f : (List<?>) fields) if (f instanceof String) c.fields.add((String) f);
        for (String field : new String[]{"name","systemPrompt","provider","model","thinking","tool","level","skill","server","extension"}) {
            Object value = raw.get(field);
            if (!(value instanceof String)) continue;
            switch (field) {
                case "name": c.name = (String) value; break;
                case "systemPrompt": c.systemPrompt = (String) value; break;
                case "provider": c.provider = (String) value; break;
                case "model": c.model = (String) value; break;
                case "thinking": c.thinking = (String) value; break;
                case "tool": c.tool = (String) value; break;
                case "level": c.level = (String) value; break;
                case "skill": c.skill = (String) value; break;
                case "server": c.server = (String) value; break;
                case "extension": c.extension = (String) value; break;
                default: break;
            }
        }
        Object args = raw.get("args");
        if (args instanceof Map) for (Map.Entry<?,?> e : ((Map<?,?>) args).entrySet())
            if (e.getKey() instanceof String && e.getValue() instanceof String)
                c.args.put((String) e.getKey(), (String) e.getValue());
        return c;
    }

    private static String text(Object value) { return value instanceof String ? (String) value : null; }
    private static long number(Object value, long fallback) {
        return value instanceof Number ? ((Number) value).longValue() : fallback;
    }

    private static String str(Map<?,?> map, String key, String type) {
        Object value = map.get(key);
        if (value == null) return null;
        if (!(value instanceof String)) throw new IllegalArgumentException(type + ": \"" + key + "\" must be text.");
        return (String) value;
    }

    private static String requireStr(Map<?,?> map, String key, String type) {
        String value = str(map, key, type);
        if (value == null || value.trim().isEmpty())
            throw new IllegalArgumentException(type + ": \"" + key + "\" is required.");
        return value.trim();
    }

    private static ArrayList<Change> parseChanges(Store store, List<?> rawChanges) {
        if (rawChanges == null || rawChanges.isEmpty())
            throw new IllegalArgumentException("A proposal needs at least one change.");
        if (rawChanges.size() > MAX_CHANGES)
            throw new IllegalArgumentException("A proposal has at most " + MAX_CHANGES + " changes.");
        ArrayList<Map<?,?>> maps = new ArrayList<>();
        for (Object raw : rawChanges) {
            if (!(raw instanceof Map)) throw new IllegalArgumentException("Each change must be an object.");
            maps.add((Map<?,?>) raw);
        }
        // New profile names are known before validating changes that refer to them.
        LinkedHashMap<String,String> newNames = new LinkedHashMap<>();
        ArrayList<String> newKeys = new ArrayList<>();
        for (Map<?,?> map : maps) {
            String type = str(map, "type", "Change");
            if (type == null || !TYPES.contains(type.trim().toLowerCase(Locale.ROOT))) continue;
            if (!CREATE_PROFILE.equals(type.trim().toLowerCase(Locale.ROOT))) continue;
            String name = Store.checkName(requireStr(map, "name", CREATE_PROFILE));
            String key = name.toLowerCase(Locale.ROOT);
            if (newNames.containsKey(key))
                throw new IllegalArgumentException("The proposal creates two profiles called " + name + ".");
            String conflict = existingProfileName(store, name, null);
            if (conflict != null) throw new IllegalArgumentException("There is already a profile called " + conflict + ".");
            newNames.put(key, name);
            newKeys.add(NEW_PREFIX + name);
        }
        ArrayList<Change> out = new ArrayList<>();
        for (Map<?,?> map : maps) {
            String rawType = str(map, "type", "Change");
            if (rawType == null || rawType.trim().isEmpty()) throw new IllegalArgumentException("Each change needs a type.");
            String type = rawType.trim().toLowerCase(Locale.ROOT);
            if (!TYPES.contains(type)) throw new IllegalArgumentException("Unknown change type: " + rawType);
            Change c = new Change();
            c.type = type;
            switch (type) {
                case CREATE_PROFILE: parseCreate(store, map, c, newNames); break;
                case EDIT_PROFILE: parseEdit(store, map, c, newNames); break;
                case DELETE_PROFILE: c.profile = target(store, requireStr(map, "profile", type), type, newNames, false); break;
                case SET_GRANT: parseGrant(store, map, c, newNames); break;
                case ADD_RULE: parseRule(store, map, c, newNames); break;
                case DELETE_RULE: parseRule(store, map, c, newNames); break;
                case PICK_SKILL: case UNPICK_SKILL:
                    c.profile = target(store, requireStr(map, "profile", type), type, newNames, true);
                    c.skill = resolveSkill(store, requireStr(map, "skill", type));
                    break;
                case PICK_SERVER: case UNPICK_SERVER:
                    c.profile = target(store, requireStr(map, "profile", type), type, newNames, true);
                    c.server = resolveServer(store, requireStr(map, "server", type));
                    break;
                case REMOVE_SKILL:
                    c.skill = resolveSkill(store, requireStr(map, "skill", type));
                    break;
                case PICK_EXTENSION: case UNPICK_EXTENSION:
                    c.profile = target(store, requireStr(map, "profile", type), type, newNames, true);
                    c.extension = resolveExtension(store, requireStr(map, "extension", type));
                    break;
                case REMOVE_EXTENSION:
                    c.extension = resolveExtension(store, requireStr(map, "extension", type));
                    break;
                default: break;
            }
            out.add(c);
        }
        return out;
    }

    private static String existingProfileName(Store store, String name, String exceptId) {
        if (name.equalsIgnoreCase(Builder.NAME)) return Builder.NAME;
        for (Store.Profile p : store.profiles) {
            if (p.id.equals(exceptId)) continue;
            if (p.name != null && p.name.equalsIgnoreCase(name)) return p.name;
        }
        return null;
    }

    private static void parseCreate(Store store, Map<?,?> map, Change c, Map<String,String> newNames) {
        c.name = Store.checkName(requireStr(map, "name", CREATE_PROFILE));
        c.profile = NEW_PREFIX + c.name;
        c.fields.add("name"); c.fields.add("systemPrompt"); c.fields.add("provider");
        c.fields.add("model"); c.fields.add("thinking");
        String prompt = str(map, "systemPrompt", CREATE_PROFILE);
        if (prompt == null) prompt = str(map, "prompt", CREATE_PROFILE);
        c.systemPrompt = prompt == null ? Store.DEFAULT_PROMPT : prompt.trim();
        String provider = str(map, "provider", CREATE_PROFILE);
        if (provider == null) provider = str(map, "providerId", CREATE_PROFILE);
        c.provider = resolveProvider(store, requireStrText(provider, CREATE_PROFILE, "provider"));
        c.model = Store.checkModel(requireStr(map, "model", CREATE_PROFILE));
        String thinking = str(map, "thinking", CREATE_PROFILE);
        c.thinking = thinking == null ? Store.DEFAULT_THINKING : checkThinking(thinking);
    }

    private static void parseEdit(Store store, Map<?,?> map, Change c, Map<String,String> newNames) {
        c.profile = target(store, requireStr(map, "profile", EDIT_PROFILE), EDIT_PROFILE, newNames, false);
        if (c.profile.startsWith(NEW_PREFIX))
            throw new IllegalArgumentException("Put a new profile's fields in its create_profile change.");
        if (map.containsKey("name")) {
            String name = Store.checkName(requireStr(map, "name", EDIT_PROFILE));
            if (Builder.ID.equals(c.profile) && !Builder.NAME.equals(name))
                throw new IllegalArgumentException("The built-in Builder cannot be renamed.");
            String conflict = existingProfileName(store, name, c.profile);
            if (conflict != null) throw new IllegalArgumentException("There is already a profile called " + conflict + ".");
            for (String created : newNames.values())
                if (created.equalsIgnoreCase(name))
                    throw new IllegalArgumentException("The proposal creates another profile called " + created + ".");
            c.name = name; c.fields.add("name");
        }
        if (map.containsKey("systemPrompt") || map.containsKey("prompt")) {
            String value = map.containsKey("systemPrompt") ? str(map, "systemPrompt", EDIT_PROFILE) : str(map, "prompt", EDIT_PROFILE);
            c.systemPrompt = value == null ? "" : value.trim();
            c.fields.add("systemPrompt");
        }
        if (map.containsKey("provider") || map.containsKey("providerId")) {
            String value = map.containsKey("provider") ? str(map, "provider", EDIT_PROFILE) : str(map, "providerId", EDIT_PROFILE);
            c.provider = resolveProvider(store, requireStrText(value, EDIT_PROFILE, "provider"));
            c.fields.add("provider");
        }
        if (map.containsKey("model")) {
            c.model = Store.checkModel(requireStr(map, "model", EDIT_PROFILE));
            c.fields.add("model");
        }
        if (map.containsKey("thinking")) {
            c.thinking = checkThinking(requireStr(map, "thinking", EDIT_PROFILE));
            c.fields.add("thinking");
        }
        if (c.fields.isEmpty())
            throw new IllegalArgumentException("edit_profile: name at least one field to change.");
    }

    private static boolean extensionToolExists(Store store, String tool) {
        for (Store.Extension e : store.extensions)
            if (e.approved() && e.tools.contains(tool)) return true;
        return false;
    }

    private static void parseGrant(Store store, Map<?,?> map, Change c, Map<String,String> newNames) {
        c.profile = target(store, requireStr(map, "profile", SET_GRANT), SET_GRANT, newNames, true);
        c.tool = requireStr(map, "tool", SET_GRANT);
        if (Grants.tool(c.tool) == null && !c.tool.startsWith(McpServers.PREFIX)
                && !extensionToolExists(store, c.tool))
            throw new IllegalArgumentException("There is no tool called " + c.tool + ".");
        if (Builder.isTool(c.tool))
            throw new IllegalArgumentException("The Builder's own tools are built in and cannot be granted.");
        String level = requireStr(map, "level", SET_GRANT).toLowerCase(Locale.ROOT);
        if (!level.equals("off") && !level.equals(Store.GRANT_ASK) && !level.equals(Store.GRANT_ALLOW))
            throw new IllegalArgumentException("set_grant: level must be off, ask or allow.");
        c.level = level;
    }

    private static void parseRule(Store store, Map<?,?> map, Change c, Map<String,String> newNames) {
        c.profile = target(store, requireStr(map, "profile", c.type), c.type, newNames, ADD_RULE.equals(c.type));
        c.tool = requireStr(map, "tool", c.type);
        if (Grants.tool(c.tool) == null && !c.tool.startsWith(McpServers.PREFIX)
                && !extensionToolExists(store, c.tool))
            throw new IllegalArgumentException("There is no tool called " + c.tool + ".");
        Object rawArgs = map.get("args");
        if (!(rawArgs instanceof Map) || ((Map<?,?>) rawArgs).isEmpty())
            throw new IllegalArgumentException(c.type + ": \"args\" must be a non-empty object.");
        for (Map.Entry<?,?> e : ((Map<?,?>) rawArgs).entrySet()) {
            if (!(e.getKey() instanceof String) || ((String) e.getKey()).trim().isEmpty())
                throw new IllegalArgumentException(c.type + ": each rule argument needs a name.");
            if (e.getValue() == null)
                throw new IllegalArgumentException(c.type + ": rule argument " + e.getKey() + " has no value.");
            c.args.put((String) e.getKey(), Grants.canonical(e.getValue()));
        }
    }

    private static String requireStrText(String value, String type, String field) {
        if (value == null || value.trim().isEmpty())
            throw new IllegalArgumentException(type + ": \"" + field + "\" is required.");
        return value.trim();
    }

    private static String checkThinking(String value) {
        for (String level : Store.THINKING) if (level.equals(value.trim())) return level;
        throw new IllegalArgumentException("Unknown thinking level: " + value);
    }

    private static String target(Store store, String ref, String type, Map<String,String> newNames, boolean allowNew) {
        String value = ref == null ? "" : ref.trim();
        if (value.isEmpty()) throw new IllegalArgumentException(type + ": name a profile.");
        if (value.equalsIgnoreCase("self") || value.equals(Builder.ID) || value.equalsIgnoreCase(Builder.NAME))
            return Builder.ID;
        if (store.findProfile(value) != null) return value;
        // A new profile created in the same proposal can be targeted by its name.
        String newKey = NEW_PREFIX + value;
        for (String key : newNames.values()) {
            if (key.equalsIgnoreCase(value)) {
                if (!allowNew) throw new IllegalArgumentException(type + ": " + value + " is created in this proposal; edit/create changes are not combined for one profile.");
                return NEW_PREFIX + key;
            }
        }
        ArrayList<Store.Profile> matches = new ArrayList<>();
        for (Store.Profile p : store.profiles)
            if (p.name != null && p.name.equalsIgnoreCase(value)) matches.add(p);
        if (matches.size() == 1) return matches.get(0).id;
        if (matches.size() > 1) throw new IllegalArgumentException(type + ": more than one profile is called " + value + ".");
        throw new IllegalArgumentException(type + ": there is no profile called " + value + ".");
    }

    private static String resolveProvider(Store store, String ref) {
        String value = ref == null ? "" : ref.trim();
        Store.Provider byId = store.findProvider(value);
        if (byId != null) return byId.id;
        ArrayList<Store.Provider> matches = new ArrayList<>();
        for (Store.Provider p : store.providers)
            if ((p.name != null && p.name.equalsIgnoreCase(value)) || p.id.equalsIgnoreCase(value)
                || (p.preset != null && p.preset.equalsIgnoreCase(value))) matches.add(p);
        if (matches.size() == 1) return matches.get(0).id;
        if (matches.size() > 1) throw new IllegalArgumentException("More than one provider uses " + value + "; use its id.");
        StringBuilder names = new StringBuilder();
        for (Store.Provider p : store.providers) {
            if (names.length() > 0) names.append(", ");
            names.append(p.label()).append(" (").append(p.id).append(")");
        }
        throw new IllegalArgumentException("There is no provider called " + value + "." + (names.length() == 0 ? " Add a provider first." : " Existing: " + names));
    }

    private static String resolveSkill(Store store, String ref) {
        String value = ref == null ? "" : ref.trim();
        Store.Skill byId = store.findSkill(value);
        if (byId != null) {
            if (!byId.approved()) throw new IllegalArgumentException("Skill " + byId.name + " is not approved yet.");
            return byId.id;
        }
        for (Store.Skill s : store.skills)
            if (s.approved() && value.equals(s.name)) return s.id;
        for (Store.Skill s : store.skills)
            if (s.pending() && value.equals(s.name))
                throw new IllegalArgumentException("Skill " + value + " is not approved yet.");
        throw new IllegalArgumentException("There is no approved skill called " + value + ".");
    }

    private static String resolveServer(Store store, String ref) {
        String value = ref == null ? "" : ref.trim();
        McpServers.Server byId = store.findServer(value);
        if (byId != null) return byId.id;
        ArrayList<McpServers.Server> matches = new ArrayList<>();
        for (McpServers.Server s : store.mcpServers)
            if (s.name != null && s.name.equalsIgnoreCase(value)) matches.add(s);
        if (matches.size() == 1) return matches.get(0).id;
        if (matches.size() > 1) throw new IllegalArgumentException("More than one MCP server is called " + value + ".");
        throw new IllegalArgumentException("There is no MCP server called " + value + ". The Builder cannot add one.");
    }

    private static String resolveExtension(Store store, String ref) {
        String value = ref == null ? "" : ref.trim();
        Store.Extension byId = store.findExtension(value);
        if (byId != null) {
            if (!byId.approved()) throw new IllegalArgumentException("Extension " + byId.displayName() + " is not approved yet.");
            return byId.id;
        }
        for (Store.Extension e : store.extensions)
            if (e.approved() && value.equals(e.name)) return e.id;
        for (Store.Extension e : store.extensions)
            if (e.pending() && value.equals(e.pendingName))
                throw new IllegalArgumentException("Extension " + value + " is not approved yet.");
        throw new IllegalArgumentException("There is no approved extension called " + value + ".");
    }

    private static void computeDependencies(Store store, ArrayList<Change> changes) {
        for (Change c : changes) c.dependsOn.clear();
        HashMap<String,Integer> createByProfile = new HashMap<>();
        for (int i = 0; i < changes.size(); i++)
            if (CREATE_PROFILE.equals(changes.get(i).type))
                createByProfile.put(changes.get(i).profile, i);
        for (int i = 0; i < changes.size(); i++) {
            Change c = changes.get(i);
            if (CREATE_PROFILE.equals(c.type)) continue;
            if (c.profile != null && c.profile.startsWith(NEW_PREFIX)) {
                Integer create = createByProfile.get(c.profile);
                if (create != null) c.dependsOn.add(create);
            }
        }
        for (int i = 0; i < changes.size(); i++) {
            Change c = changes.get(i);
            if (!ADD_RULE.equals(c.type)) continue;
            for (int j = 0; j < changes.size(); j++) {
                Change g = changes.get(j);
                if (!SET_GRANT.equals(g.type)) continue;
                if (Objects.equals(c.profile, g.profile) && Objects.equals(c.tool, g.tool)) c.dependsOn.add(j);
            }
        }
        for (int i = 0; i < changes.size(); i++) {
            Change c = changes.get(i);
            if (!SET_GRANT.equals(c.type) && !ADD_RULE.equals(c.type)) continue;
            if (c.tool == null) continue;
            for (int j = 0; j < changes.size(); j++) {
                Change pick = changes.get(j);
                if (!PICK_EXTENSION.equals(pick.type) || !Objects.equals(c.profile, pick.profile)) continue;
                Store.Extension ext = store.findExtension(pick.extension);
                if (ext != null && ext.approved() && ext.tools.contains(c.tool)) c.dependsOn.add(j);
            }
        }
    }

    private static void checkPickConflicts(Proposal p, Set<Integer> use) {
        HashMap<String,String> serverSeen = new HashMap<>();
        HashMap<String,String> skillSeen = new HashMap<>();
        HashMap<String,String> extensionSeen = new HashMap<>();
        for (int i : use) {
            Change c = p.changes.get(i);
            if (PICK_SERVER.equals(c.type) || UNPICK_SERVER.equals(c.type)) {
                String key = (c.profile == null ? "" : c.profile) + "\u0000" + c.server;
                String prev = serverSeen.put(key, c.type);
                if (prev != null && !prev.equals(c.type))
                    throw new IllegalArgumentException("The proposal both picks and unpicks MCP server " + serverNameLabel(p, c) + ".");
                if (prev != null && prev.equals(c.type) && PICK_SERVER.equals(c.type))
                    throw new IllegalArgumentException("The proposal repeats the MCP server pick.");
                if (prev != null && prev.equals(c.type))
                    throw new IllegalArgumentException("The proposal repeats the MCP server unpick.");
            } else if (PICK_SKILL.equals(c.type) || UNPICK_SKILL.equals(c.type)) {
                String key = (c.profile == null ? "" : c.profile) + "\u0000" + c.skill;
                String prev = skillSeen.put(key, c.type);
                if (prev != null && !prev.equals(c.type))
                    throw new IllegalArgumentException("The proposal both picks and unpicks the same skill on one profile.");
                if (prev != null)
                    throw new IllegalArgumentException("The proposal repeats the same skill pick change.");
            } else if (PICK_EXTENSION.equals(c.type) || UNPICK_EXTENSION.equals(c.type)) {
                String key = (c.profile == null ? "" : c.profile) + "\u0000" + c.extension;
                String prev = extensionSeen.put(key, c.type);
                if (prev != null && !prev.equals(c.type))
                    throw new IllegalArgumentException("The proposal both picks and unpicks the same extension on one profile.");
                if (prev != null)
                    throw new IllegalArgumentException("The proposal repeats the same extension pick change.");
            }
        }
    }

    private static String serverNameLabel(Proposal p, Change c) {
        return c.server == null ? "" : c.server;
    }

    private static void checkProfileNameConflicts(Store store, Proposal p, Set<Integer> use) {
        HashMap<String,String> names = new HashMap<>();
        HashSet<String> changed = new HashSet<>();
        for (Store.Profile profile : store.profiles) names.put(profile.id, profile.name);
        for (int i : use) {
            Change c = p.changes.get(i);
            if (CREATE_PROFILE.equals(c.type)) {
                names.put(c.profile, c.name);
                changed.add(c.profile);
            } else if (DELETE_PROFILE.equals(c.type)) {
                names.remove(c.profile);
                changed.remove(c.profile);
            } else if (EDIT_PROFILE.equals(c.type) && c.has("name")) {
                names.put(c.profile, c.name);
                changed.add(c.profile);
            }
        }
        HashMap<String,String> seen = new HashMap<>();
        for (Map.Entry<String,String> entry : names.entrySet()) {
            String name = entry.getValue();
            if (name == null) continue;
            String key = name.toLowerCase(Locale.ROOT);
            String other = seen.put(key, entry.getKey());
            if (other != null && (changed.contains(entry.getKey()) || changed.contains(other)))
                throw new IllegalArgumentException("The proposal would leave two profiles called " + name + ".");
        }
    }

    private static void checkMcpTools(Store store, Proposal p, Set<Integer> use) {
        for (int i : use) {
            Change c = p.changes.get(i);
            if (c.tool == null || !c.tool.startsWith(McpServers.PREFIX)) continue;
            if (!SET_GRANT.equals(c.type) && !ADD_RULE.equals(c.type) && !DELETE_RULE.equals(c.type)) continue;
            HashSet<String> picked = new HashSet<>();
            if (c.profile != null && !c.profile.startsWith(NEW_PREFIX)) {
                Store.Profile profile = store.findProfile(c.profile);
                if (profile != null) for (McpServers.Server s : store.serversFor(profile)) picked.add(s.id);
            }
            for (int j : use) {
                Change pick = p.changes.get(j);
                if (!Objects.equals(c.profile, pick.profile)) continue;
                if (PICK_SERVER.equals(pick.type)) picked.add(pick.server);
                else if (UNPICK_SERVER.equals(pick.type)) picked.remove(pick.server);
            }
            HashSet<String> tools = new HashSet<>();
            for (String serverId : picked) {
                McpServers.Server server = store.findServer(serverId);
                if (server != null) tools.addAll(McpServers.engineNames(server).values());
            }
            if (!tools.contains(c.tool))
                throw new IllegalArgumentException(c.type + ": " + c.tool + " is not a tool of an MCP server this profile picks.");
        }
    }

    private static void checkExtensionTools(Store store, Proposal p, Set<Integer> use) {
        HashSet<String> extensionTools = new HashSet<>();
        for (Store.Extension e : store.extensions) if (e.approved()) extensionTools.addAll(e.tools);
        for (int i : use) {
            Change c = p.changes.get(i);
            if (c.tool == null || !extensionTools.contains(c.tool)) continue;
            if (!SET_GRANT.equals(c.type) && !ADD_RULE.equals(c.type) && !DELETE_RULE.equals(c.type)) continue;
            HashSet<String> pickedTools = new HashSet<>();
            if (c.profile != null && !c.profile.startsWith(NEW_PREFIX)) {
                Store.Profile profile = store.findProfile(c.profile);
                if (profile != null) for (Store.Extension e : store.extensionsFor(profile)) pickedTools.addAll(e.tools);
            }
            for (int j : use) {
                Change pick = p.changes.get(j);
                if (!Objects.equals(c.profile, pick.profile)) continue;
                if (PICK_EXTENSION.equals(pick.type)) {
                    Store.Extension e = store.findExtension(pick.extension);
                    if (e != null) pickedTools.addAll(e.tools);
                } else if (UNPICK_EXTENSION.equals(pick.type)) {
                    Store.Extension e = store.findExtension(pick.extension);
                    if (e != null) pickedTools.removeAll(e.tools);
                }
            }
            if (!pickedTools.contains(c.tool))
                throw new IllegalArgumentException(c.type + ": " + c.tool + " is not a tool of an extension this profile picks.");
        }
    }

    private static void validate(Store store, Proposal p) {
        HashSet<String> deleted = new HashSet<>();
        HashMap<String,String> grants = new HashMap<>();
        HashMap<String,Integer> ruleAdds = new HashMap<>(), ruleDeletes = new HashMap<>();
        HashSet<String> grantSeen = new HashSet<>();
        HashMap<String,Integer> editSeen = new HashMap<>();
        HashSet<String> createSeen = new HashSet<>();
        for (int i = 0; i < p.changes.size(); i++) {
            Change c = p.changes.get(i);
            switch (c.type) {
                case CREATE_PROFILE:
                    if (!createSeen.add(c.profile))
                        throw new IllegalArgumentException("The proposal creates " + c.name + " twice.");
                    break;
                case EDIT_PROFILE:
                    if (deleted.contains(c.profile))
                        throw new IllegalArgumentException("The proposal both edits and deletes " + profileName(store, c.profile) + ".");
                    if (editSeen.put(c.profile, i) != null)
                        throw new IllegalArgumentException("The proposal edits " + profileName(store, c.profile) + " more than once.");
                    if (Builder.ID.equals(c.profile) && c.has("name") && !Builder.NAME.equals(c.name))
                        throw new IllegalArgumentException("The built-in Builder cannot be renamed.");
                    break;
                case DELETE_PROFILE:
                    if (Builder.ID.equals(c.profile))
                        throw new IllegalArgumentException("The built-in Builder cannot be deleted.");
                    if (!deleted.add(c.profile))
                        throw new IllegalArgumentException("The proposal deletes " + profileName(store, c.profile) + " twice.");
                    break;
                case SET_GRANT:
                    if (deleted.contains(c.profile))
                        throw new IllegalArgumentException("The proposal both changes grants and deletes " + profileName(store, c.profile) + ".");
                    if (!grantSeen.add(c.profile + "\u0000" + c.tool))
                        throw new IllegalArgumentException("The proposal sets the " + c.tool + " grant twice for " + profileName(store, c.profile) + ".");
                    grants.put(c.profile + "\u0000" + c.tool, c.level);
                    break;
                case ADD_RULE:
                case DELETE_RULE:
                    if (deleted.contains(c.profile))
                        throw new IllegalArgumentException("The proposal both changes rules and deletes " + profileName(store, c.profile) + ".");
                    boolean add = ADD_RULE.equals(c.type);
                    if (c.profile.startsWith(NEW_PREFIX) && !add)
                        throw new IllegalArgumentException("delete_rule cannot target a profile created in the same proposal.");
                    String ruleKey = c.profile + "\u0000" + c.tool + "\u0000" + encodeArgs(c.args);
                    HashMap<String,Integer> seen = add ? ruleAdds : ruleDeletes;
                    if (seen.put(ruleKey, i) != null)
                        throw new IllegalArgumentException("The proposal repeats the same " + c.tool + " rule change.");
                    maybeFindRule(store, p, ruleKey, add);
                    break;
                case PICK_SKILL:
                    if (deleted.contains(c.profile))
                        throw new IllegalArgumentException("The proposal both picks a skill and deletes " + profileName(store, c.profile) + ".");
                    break;
                case UNPICK_SKILL:
                    if (deleted.contains(c.profile))
                        throw new IllegalArgumentException("The proposal both unpicks a skill and deletes " + profileName(store, c.profile) + ".");
                    break;
                case PICK_SERVER:
                case UNPICK_SERVER:
                    if (deleted.contains(c.profile))
                        throw new IllegalArgumentException("The proposal both changes servers and deletes " + profileName(store, c.profile) + ".");
                    break;
                case REMOVE_SKILL:
                    break;
                case PICK_EXTENSION:
                    if (deleted.contains(c.profile))
                        throw new IllegalArgumentException("The proposal both picks an extension and deletes " + profileName(store, c.profile) + ".");
                    break;
                case UNPICK_EXTENSION:
                    if (deleted.contains(c.profile))
                        throw new IllegalArgumentException("The proposal both unpicks an extension and deletes " + profileName(store, c.profile) + ".");
                    break;
                case REMOVE_EXTENSION:
                    break;
                default: break;
            }
        }
        // Cross-change conflicts and rule prerequisites.
        for (int i = 0; i < p.changes.size(); i++) {
            Change c = p.changes.get(i);
            if (!DELETE_PROFILE.equals(c.type) && c.profile != null && deleted.contains(c.profile))
                throw new IllegalArgumentException("The proposal both changes and deletes " + profileName(store, c.profile) + ".");
            if (ADD_RULE.equals(c.type)) {
                String ruleKey = c.profile + "\u0000" + c.tool + "\u0000" + encodeArgs(c.args);
                if (ruleDeletes.containsKey(ruleKey))
                    throw new IllegalArgumentException("The proposal both adds and deletes the same rule.");
                String grant = grants.get(c.profile + "\u0000" + c.tool);
                if (grant == null) grant = currentGrant(store, c.profile, c.tool);
                if (!Store.GRANT_ASK.equals(grant))
                    throw new IllegalArgumentException("A rule on " + c.tool + " needs an Ask grant.");
            }
            if (REMOVE_SKILL.equals(c.type)) {
                for (Change other : p.changes)
                    if (PICK_SKILL.equals(other.type) && c.skill.equals(other.skill))
                        throw new IllegalArgumentException("The proposal both picks and removes the same skill.");
            }
            if (REMOVE_EXTENSION.equals(c.type)) {
                for (Change other : p.changes)
                    if (PICK_EXTENSION.equals(other.type) && c.extension.equals(other.extension))
                        throw new IllegalArgumentException("The proposal both picks and removes the same extension.");
            }
        }
        LinkedHashSet<Integer> all = new LinkedHashSet<>();
        for (int i = 0; i < p.changes.size(); i++) all.add(i);
        checkPickConflicts(p, all);
        checkProfileNameConflicts(store, p, all);
        checkMcpTools(store, p, all);
        checkExtensionTools(store, p, all);
    }

    private static void maybeFindRule(Store store, Proposal p, String key, boolean add) {
        // delete_rule must match an existing rule of an existing profile; add_rule may target a new profile.
        for (Change c : p.changes) {
            if (!DELETE_RULE.equals(c.type)) continue;
            if (c.profile.startsWith(NEW_PREFIX)) return; // rejected above with a clearer message
        }
        if (add) return;
        for (Change c : p.changes) {
            if (!DELETE_RULE.equals(c.type)) continue;
            String ruleKey = c.profile + "\u0000" + c.tool + "\u0000" + encodeArgs(c.args);
            if (!ruleKey.equals(key)) continue;
            Store.Profile profile = store.findProfile(c.profile);
            if (profile == null) throw new IllegalArgumentException("There is no profile for that rule.");
            boolean found = false;
            for (Store.Rule r : profile.rules)
                if (r.tool.equals(c.tool) && r.args.equals(c.args)) { found = true; break; }
            if (!found) throw new IllegalArgumentException("That rule does not exist on " + profile.name + ".");
        }
    }

    private static String currentGrant(Store store, String profileKey, String tool) {
        if (profileKey != null && profileKey.startsWith(NEW_PREFIX)) return Grants.defaultGrants().get(tool);
        Store.Profile profile = store.findProfile(profileKey);
        if (profile == null) return null;
        return profile.grants.get(tool);
    }

    private static String encodeArgs(Map<String,String> args) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String,String> e : new TreeMap<>(args).entrySet()) {
            if (b.length() > 0) b.append('\u0001');
            b.append(e.getKey()).append('\u0002').append(e.getValue());
        }
        return b.toString();
    }

    // ---- selection and dependencies ----

    static LinkedHashSet<Integer> effectiveSelection(Proposal proposal, Set<Integer> selected) {
        LinkedHashSet<Integer> out = new LinkedHashSet<>();
        if (selected != null) for (int i = 0; i < proposal.changes.size(); i++)
            if (selected.contains(i)) out.add(i);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i : new ArrayList<>(out)) {
                if (i < 0 || i >= proposal.changes.size()) { out.remove(i); changed = true; continue; }
                for (int dep : proposal.changes.get(i).dependsOn)
                    if (!out.contains(dep)) { out.remove(i); changed = true; break; }
            }
        }
        return out;
    }

    static String dependencyLabel(Proposal proposal, int index) {
        Change c = proposal.changes.get(index);
        StringBuilder b = new StringBuilder();
        for (int dep : c.dependsOn) {
            if (dep < 0 || dep >= proposal.changes.size()) continue;
            if (b.length() > 0) b.append(", ");
            String type = proposal.changes.get(dep).type;
            b.append(type.replace('_', ' '));
        }
        return b.toString();
    }

    // ---- labels and risk notes ----

    static String describe(Change c, Store store) {
        switch (c.type) {
            case CREATE_PROFILE:
                return "Create profile “" + clean(c.name) + "” with " + providerLabel(store, c.provider)
                    + " and model " + clean(c.model) + (Store.DEFAULT_PROMPT.equals(c.systemPrompt) ? "" : ", and its own system prompt");
            case EDIT_PROFILE: {
                StringBuilder b = new StringBuilder("Edit profile “" + profileName(store, c.profile) + "”");
                ArrayList<String> parts = new ArrayList<>();
                if (c.has("name")) parts.add("rename to “" + clean(c.name) + "”");
                if (c.has("systemPrompt")) parts.add("change the system prompt");
                if (c.has("provider")) parts.add("use " + providerLabel(store, c.provider));
                if (c.has("model")) parts.add("model to " + clean(c.model));
                if (c.has("thinking")) parts.add("thinking to " + clean(c.thinking));
                if (!parts.isEmpty()) b.append(": ").append(String.join(", ", parts));
                return b.toString();
            }
            case DELETE_PROFILE:
                return "Delete profile “" + profileName(store, c.profile) + "” and move it and its sessions to quarantine";
            case SET_GRANT:
                return "Set " + c.tool + " to " + levelLabel(c.level) + " on profile “" + profileName(store, c.profile) + "”";
            case ADD_RULE:
                return "Add a " + c.tool + " rule on profile “" + profileName(store, c.profile) + "” (full arguments below)";
            case DELETE_RULE:
                return "Delete the " + c.tool + " rule on profile “" + profileName(store, c.profile) + "” (full arguments below)";
            case PICK_SKILL:
                return "Let profile “" + profileName(store, c.profile) + "” use skill “" + skillName(store, c.skill) + "”";
            case UNPICK_SKILL:
                return "Stop profile “" + profileName(store, c.profile) + "” from using skill “" + skillName(store, c.skill) + "”";
            case PICK_EXTENSION:
                return "Let profile “" + profileName(store, c.profile) + "” use extension “" + extensionName(store, c.extension) + "”";
            case UNPICK_EXTENSION:
                return "Stop profile “" + profileName(store, c.profile) + "” from using extension “" + extensionName(store, c.extension) + "”";
            case PICK_SERVER:
                return "Let profile “" + profileName(store, c.profile) + "” use MCP server “" + serverName(store, c.server) + "”";
            case UNPICK_SERVER:
                return "Stop profile “" + profileName(store, c.profile) + "” from using MCP server “" + serverName(store, c.server) + "”";
            case REMOVE_SKILL:
                return "Remove skill “" + skillName(store, c.skill) + "” from every profile and move it to quarantine";
            case REMOVE_EXTENSION:
                return "Remove extension “" + extensionName(store, c.extension) + "” from every profile and move it to quarantine";
            default:
                return c.type;
        }
    }

    static String risk(Change c, Store store) {
        if (SET_GRANT.equals(c.type)) {
            if (Grants.BASH.equals(c.tool) && !"off".equals(c.level))
                return "Shell access is fully trusted and can reach the provider key, all app data and the network.";
            if (Store.GRANT_ALLOW.equals(c.level))
                return "Lets " + c.tool + " run without asking.";
            Store.Profile profile = store.findProfile(c.profile);
            if (Store.GRANT_ASK.equals(c.level) && Store.rulesFrozen(store.grantFor(profile, c.tool))
                && !store.rulesFor(profile, c.tool).isEmpty())
                return "Its saved rules work again: matching calls run without asking.";
            return null;
        }
        if (ADD_RULE.equals(c.type)) return "Matching calls run without asking.";
        if (DELETE_PROFILE.equals(c.type)) return "The profile and its sessions move to quarantine.";
        if (REMOVE_SKILL.equals(c.type)) return "Removes the skill from every profile and moves it to quarantine.";
        if (REMOVE_EXTENSION.equals(c.type)) return "Removes the extension from every profile and moves it to quarantine.";
        if (UNPICK_EXTENSION.equals(c.type)) return "Removes the grants and rules for that extension's tools.";
        if (UNPICK_SERVER.equals(c.type)) return "Removes the grants and rules for that server's tools.";
        if (EDIT_PROFILE.equals(c.type) && c.has("systemPrompt")) return "Changes how this profile tells the agent to behave.";
        return null;
    }

    static String defaultGrantsText() {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String,String> e : Grants.defaultGrants().entrySet()) {
            if (b.length() > 0) b.append(", ");
            b.append(e.getKey()).append(' ').append(levelLabel(e.getValue()));
        }
        return b.toString();
    }

    private static String levelLabel(String level) {
        if ("allow".equals(level)) return "Allow";
        if ("ask".equals(level)) return "Ask";
        return "Off";
    }

    private static String providerLabel(Store store, String providerId) {
        Store.Provider p = store.findProvider(store.resolveProviderId(providerId));
        return p == null ? clean(providerId) : clean(p.label()) + " (" + clean(p.id) + ")";
    }

    private static String profileName(Store store, String key) {
        if (key == null) return "";
        if (key.startsWith(NEW_PREFIX)) return clean(key.substring(NEW_PREFIX.length()));
        Store.Profile p = store.findProfile(key);
        return p == null ? clean(key) : clean(p.name);
    }

    private static String skillName(Store store, String id) {
        Store.Skill s = store.findSkill(id);
        return s == null ? clean(id) : clean(s.name) + (s.imported() ? " (from " + clean(store.skillServer(s)) + ")" : "");
    }

    private static String serverName(Store store, String id) {
        McpServers.Server s = store.findServer(id);
        return s == null ? clean(id) : clean(s.name);
    }

    private static String extensionName(Store store, String id) {
        Store.Extension e = store.findExtension(id);
        return e == null ? clean(id) : clean(e.approved() ? e.name : e.displayName());
    }

    private static String clean(String value) {
        String text = visibleText(value == null ? "" : value);
        return text.length() <= 160 ? text : text.substring(0, 157) + "…";
    }

    // Text as saved, with characters a screen would otherwise hide shown as escapes.
    // Spaces, tabs and line breaks are kept so prompts and file values read exactly.
    static String visibleText(String value) {
        if (value == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length(); ) {
            int c = value.codePointAt(i);
            int width = Character.charCount(c);
            if (c == '\n' || c == '\t') { out.append((char) c); i += width; continue; }
            int type = Character.getType(c);
            if (type == Character.FORMAT || type == Character.SURROGATE || type == Character.CONTROL
                    || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR) {
                if (width == 1) out.append(String.format("\\u%04x", c));
                else out.append(String.format("\\u{%x}", c));
            } else {
                out.appendCodePoint(c);
            }
            i += width;
        }
        return out.toString();
    }

    static String ruleValueText(String canonical) {
        return visibleText(Grants.decode(canonical == null ? "" : canonical));
    }

    // ---- applying ----

    // Changes that can be applied from the current store, after dependencies are dropped.
    static void validateApply(Store store, Proposal p, Set<Integer> selected) {
        LinkedHashSet<Integer> use = effectiveSelection(p, selected);
        HashSet<String> createKeys = new HashSet<>();
        HashSet<String> deleted = new HashSet<>();
        for (int i : use) {
            Change c = p.changes.get(i);
            if (CREATE_PROFILE.equals(c.type)) {
                String conflict = existingProfileName(store, c.name, null);
                if (conflict != null) throw new IllegalArgumentException("There is already a profile called " + conflict + ".");
                if (store.findProvider(store.resolveProviderId(c.provider)) == null) throw new IllegalArgumentException("Provider no longer exists.");
                Store.checkModel(c.model);
                createKeys.add(c.profile);
            }
        }
        for (int i : use) {
            Change c = p.changes.get(i);
            switch (c.type) {
                case CREATE_PROFILE: break;
                case EDIT_PROFILE: {
                    Store.Profile profile = requireProfile(store, c.profile);
                    if (c.has("provider") && store.findProvider(store.resolveProviderId(c.provider)) == null)
                        throw new IllegalArgumentException("Provider no longer exists.");
                    if (c.has("model")) Store.checkModel(c.model);
                    if (c.has("name")) {
                        if (Builder.isBuiltin(profile) && !Builder.NAME.equals(c.name))
                            throw new IllegalArgumentException("The built-in Builder cannot be renamed.");
                        String conflict = existingProfileName(store, c.name, profile.id);
                        if (conflict != null) throw new IllegalArgumentException("There is already a profile called " + conflict + ".");
                    }
                    break;
                }
                case DELETE_PROFILE: {
                    Store.Profile profile = requireProfile(store, c.profile);
                    if (Builder.isBuiltin(profile)) throw new IllegalArgumentException("The built-in Builder cannot be deleted.");
                    if (!deleted.add(profile.id)) throw new IllegalArgumentException("Profile is already being deleted.");
                    break;
                }
                case SET_GRANT:
                    requireTarget(store, c.profile, createKeys);
                    break;
                case ADD_RULE: {
                    requireTarget(store, c.profile, createKeys);
                    String finalGrant = finalGrant(store, p, use, c.profile, c.tool);
                    if (!Store.GRANT_ASK.equals(finalGrant))
                        throw new IllegalArgumentException("A rule on " + c.tool + " needs an Ask grant.");
                    break;
                }
                case DELETE_RULE: {
                    Store.Profile profile = requireExistingForDelete(store, c);
                    Store.Rule rule = findRule(profile, c);
                    if (rule == null) throw new IllegalArgumentException("That rule no longer exists.");
                    break;
                }
                case PICK_SKILL: case UNPICK_SKILL:
                    requireTarget(store, c.profile, createKeys);
                    if (!skillApproved(store, c.skill)) throw new IllegalArgumentException("That skill is no longer approved.");
                    break;
                case PICK_SERVER: case UNPICK_SERVER:
                    requireTarget(store, c.profile, createKeys);
                    if (store.findServer(c.server) == null) throw new IllegalArgumentException("That MCP server no longer exists.");
                    break;
                case REMOVE_SKILL:
                    if (!skillApproved(store, c.skill)) throw new IllegalArgumentException("That skill is no longer approved.");
                    break;
                case PICK_EXTENSION: case UNPICK_EXTENSION:
                    requireTarget(store, c.profile, createKeys);
                    if (!extensionApproved(store, c.extension)) throw new IllegalArgumentException("That extension is no longer approved.");
                    break;
                case REMOVE_EXTENSION:
                    if (!extensionApproved(store, c.extension)) throw new IllegalArgumentException("That extension is no longer approved.");
                    break;
                default: break;
            }
        }
        checkPickConflicts(p, use);
        checkProfileNameConflicts(store, p, use);
        checkMcpTools(store, p, use);
        checkExtensionTools(store, p, use);
    }

    private static Store.Profile requireProfile(Store store, String key) {
        if (key == null || key.startsWith(NEW_PREFIX)) throw new IllegalArgumentException("That profile no longer exists.");
        Store.Profile p = store.findProfile(key);
        if (p == null) throw new IllegalArgumentException("That profile no longer exists.");
        return p;
    }
    private static void requireTarget(Store store, String key, Set<String> created) {
        if (key != null && key.startsWith(NEW_PREFIX)) {
            if (!created.contains(key)) throw new IllegalArgumentException("That new profile is not being created.");
            return;
        }
        if (key == null || store.findProfile(key) == null) throw new IllegalArgumentException("That profile no longer exists.");
    }
    private static Store.Profile requireExistingForDelete(Store store, Change c) {
        if (c.profile == null || c.profile.startsWith(NEW_PREFIX)) throw new IllegalArgumentException("That profile no longer exists.");
        Store.Profile p = store.findProfile(c.profile);
        if (p == null) throw new IllegalArgumentException("That profile no longer exists.");
        return p;
    }
    private static boolean skillApproved(Store store, String id) {
        Store.Skill s = store.findSkill(id);
        return s != null && s.approved();
    }
    private static boolean extensionApproved(Store store, String id) {
        Store.Extension e = store.findExtension(id);
        return e != null && e.approved();
    }
    private static Store.Rule findRule(Store.Profile profile, Change c) {
        for (Store.Rule r : profile.rules)
            if (r.tool.equals(c.tool) && r.args.equals(c.args)) return r;
        return null;
    }
    private static String finalGrant(Store store, Proposal p, Set<Integer> use, String profileKey, String tool) {
        for (int i : use) {
            Change c = p.changes.get(i);
            if (SET_GRANT.equals(c.type) && Objects.equals(c.profile, profileKey) && c.tool.equals(tool))
                return "off".equals(c.level) ? null : c.level;
        }
        if (profileKey.startsWith(NEW_PREFIX)) return Grants.defaultGrants().get(tool);
        Store.Profile profile = store.findProfile(profileKey);
        return profile == null ? null : profile.grants.get(tool);
    }

    static List<String> deletedProfileIds(Store store, Proposal p, Set<Integer> selected) {
        LinkedHashSet<Integer> use = effectiveSelection(p, selected);
        ArrayList<String> out = new ArrayList<>();
        for (int i : use) {
            Change c = p.changes.get(i);
            if (DELETE_PROFILE.equals(c.type) && c.profile != null && !c.profile.startsWith(NEW_PREFIX)
                && store.findProfile(c.profile) != null) out.add(c.profile);
        }
        return out;
    }

    static List<String> removedSkillIds(Proposal p, Set<Integer> selected) {
        LinkedHashSet<Integer> use = effectiveSelection(p, selected);
        ArrayList<String> out = new ArrayList<>();
        for (int i : use) {
            Change c = p.changes.get(i);
            if (REMOVE_SKILL.equals(c.type) && c.skill != null) out.add(c.skill);
        }
        return out;
    }

    static List<String> removedExtensionIds(Proposal p, Set<Integer> selected) {
        LinkedHashSet<Integer> use = effectiveSelection(p, selected);
        ArrayList<String> out = new ArrayList<>();
        for (int i : use) {
            Change c = p.changes.get(i);
            if (REMOVE_EXTENSION.equals(c.type) && c.extension != null) out.add(c.extension);
        }
        return out;
    }

    // Applies the selected changes, dropping those whose dependencies are unselected. The
    // proposal record itself is removed by Store.removeProposal after this succeeds.
    static Result apply(Store store, SkillLibrary library, Quarantine quarantine, Proposal p,
            Set<Integer> selected, ProfileDeleter deleter) throws Exception {
        return apply(store, library, null, quarantine, p, selected, deleter);
    }

    static Result apply(Store store, SkillLibrary library, ExtensionLibrary extensions, Quarantine quarantine,
            Proposal p, Set<Integer> selected, ProfileDeleter deleter) throws Exception {
        LinkedHashSet<Integer> use = effectiveSelection(p, selected);
        validateApply(store, p, use);
        if (deleter == null) deleter = (s, profile) -> s.removeProfile(profile.id);
        Result result = new Result();
        HashMap<String,String> created = new HashMap<>();
        ArrayList<Integer> order = new ArrayList<>(use);
        order.sort((a, b) -> {
            int pa = phase(p.changes.get(a)), pb = phase(p.changes.get(b));
            return pa != pb ? Integer.compare(pa, pb) : Integer.compare(a, b);
        });
        for (int index : order) {
            Change c = p.changes.get(index);
            try {
            switch (c.type) {
                case CREATE_PROFILE: {
                    Store.Profile profile = store.addProfile(c.name, c.systemPrompt, store.resolveProviderId(c.provider), c.model, c.thinking, Grants.defaultGrants());
                    created.put(c.profile, profile.id);
                    result.createdProfiles.add(profile.id);
                    result.changedProfiles.add(profile.id);
                    break;
                }
                case EDIT_PROFILE: {
                    Store.Profile profile = store.findProfile(c.profile);
                    String name = c.has("name") ? c.name : profile.name;
                    String prompt = c.has("systemPrompt") ? c.systemPrompt : profile.systemPrompt;
                    String provider = c.has("provider") ? store.resolveProviderId(c.provider) : profile.providerId;
                    String model = c.has("model") ? c.model : profile.model;
                    String thinking = c.has("thinking") ? c.thinking : profile.thinking;
                    store.updateProfile(profile.id, name, prompt, provider, model, thinking);
                    result.changedProfiles.add(profile.id);
                    break;
                }
                case DELETE_PROFILE: {
                    Store.Profile profile = requireProfile(store, c.profile);
                    deleter.delete(store, profile);
                    result.deletedProfiles.add(profile.id);
                    result.changedProfiles.remove(profile.id);
                    result.restartProfiles.remove(profile.id);
                    break;
                }
                case SET_GRANT: {
                    String id = targetId(store, c.profile, created);
                    Store.Profile profile = store.findProfile(id);
                    String before = profile == null ? null : profile.grants.get(c.tool);
                    String level = "off".equals(c.level) ? null : c.level;
                    store.setGrant(id, c.tool, level);
                    if (before != null && level == null) result.restartProfiles.add(id);
                    result.changedProfiles.add(id);
                    break;
                }
                case ADD_RULE: {
                    String id = targetId(store, c.profile, created);
                    store.addRule(id, c.tool, new LinkedHashMap<>(c.args));
                    result.changedProfiles.add(id);
                    break;
                }
                case DELETE_RULE: {
                    Store.Profile profile = requireExistingForDelete(store, c);
                    Store.Rule rule = findRule(profile, c);
                    if (rule == null) throw new IllegalArgumentException("That rule no longer exists.");
                    store.deleteRule(profile.id, rule);
                    result.changedProfiles.add(profile.id);
                    break;
                }
                case PICK_SKILL: case UNPICK_SKILL: {
                    String id = targetId(store, c.profile, created);
                    Store.Profile profile = store.findProfile(id);
                    LinkedHashSet<String> skills = new LinkedHashSet<>(profile.skills);
                    boolean changed;
                    if (PICK_SKILL.equals(c.type)) changed = skills.add(c.skill);
                    else changed = skills.remove(c.skill);
                    if (changed) {
                        store.setProfileSkills(id, skills);
                        if (UNPICK_SKILL.equals(c.type)) result.restartProfiles.add(id);
                    }
                    result.changedProfiles.add(id);
                    break;
                }
                case PICK_SERVER: case UNPICK_SERVER: {
                    String id = targetId(store, c.profile, created);
                    Store.Profile profile = store.findProfile(id);
                    LinkedHashSet<String> picked = new LinkedHashSet<>();
                    for (McpServers.Server s : store.serversFor(profile)) picked.add(s.id);
                    boolean changed;
                    if (PICK_SERVER.equals(c.type)) changed = picked.add(c.server);
                    else changed = picked.remove(c.server);
                    if (changed) {
                        store.setProfileServers(id, picked);
                        if (UNPICK_SERVER.equals(c.type)) result.restartProfiles.add(id);
                    }
                    result.changedProfiles.add(id);
                    break;
                }
                case REMOVE_SKILL: {
                    if (library == null || quarantine == null)
                        throw new IllegalStateException("The skill store is not ready.");
                    library.remove(c.skill, quarantine);
                    result.removedSkills.add(c.skill);
                    break;
                }
                case PICK_EXTENSION: case UNPICK_EXTENSION: {
                    String id = targetId(store, c.profile, created);
                    Store.Profile profile = store.findProfile(id);
                    LinkedHashSet<String> picked = new LinkedHashSet<>();
                    for (Store.Extension e : store.extensionsFor(profile)) picked.add(e.id);
                    boolean changed;
                    if (PICK_EXTENSION.equals(c.type)) changed = picked.add(c.extension);
                    else changed = picked.remove(c.extension);
                    if (changed) {
                        store.setProfileExtensions(id, picked);
                        if (UNPICK_EXTENSION.equals(c.type)) result.restartProfiles.add(id);
                    }
                    result.changedProfiles.add(id);
                    break;
                }
                case REMOVE_EXTENSION: {
                    if (extensions == null || quarantine == null)
                        throw new IllegalStateException("The extension store is not ready.");
                    extensions.remove(c.extension, quarantine);
                    result.removedExtensions.add(c.extension);
                    break;
                }
                default: throw new IllegalArgumentException("Unknown change type: " + c.type);
            }
            } catch (Exception ex) {
                String message = ex.getMessage() == null ? "The proposal could not be applied." : ex.getMessage();
                throw new ApplyError(message, result);
            }
        }
        return result;
    }

    private static int phase(Change c) {
        switch (c.type) {
            case CREATE_PROFILE: return 0;
            case EDIT_PROFILE: return 1;
            case DELETE_RULE: return 2;
            case PICK_SKILL: case UNPICK_SKILL: case PICK_SERVER: case UNPICK_SERVER:
            case PICK_EXTENSION: case UNPICK_EXTENSION: return 2;
            case SET_GRANT: return 3;
            case ADD_RULE: return 4;
            case DELETE_PROFILE: case REMOVE_SKILL: case REMOVE_EXTENSION: return 5;
            default: return 9;
        }
    }

    private static String targetId(Store store, String key, Map<String,String> created) {
        if (key != null && key.startsWith(NEW_PREFIX)) {
            String id = created.get(key);
            if (id == null) throw new IllegalArgumentException("That new profile was not created.");
            return id;
        }
        if (key == null || store.findProfile(key) == null) throw new IllegalArgumentException("That profile no longer exists.");
        return key;
    }

    // ---- storage format ----

    static String encode(Proposal p) {
        LinkedHashMap<String,Object> root = new LinkedHashMap<>();
        root.put("reason", p.reason == null ? "" : p.reason);
        root.put("time", p.time);
        ArrayList<Object> list = new ArrayList<>();
        for (Change c : p.changes) list.add(encodeChange(c));
        root.put("changes", list);
        return writeJson(root);
    }

    private static LinkedHashMap<String,Object> encodeChange(Change c) {
        LinkedHashMap<String,Object> map = new LinkedHashMap<>();
        map.put("type", c.type);
        if (c.profile != null) map.put("profile", c.profile);
        if (!c.fields.isEmpty()) map.put("fields", new ArrayList<>(c.fields));
        if (c.name != null) map.put("name", c.name);
        if (c.systemPrompt != null) map.put("systemPrompt", c.systemPrompt);
        if (c.provider != null) map.put("provider", c.provider);
        if (c.model != null) map.put("model", c.model);
        if (c.thinking != null) map.put("thinking", c.thinking);
        if (c.tool != null) map.put("tool", c.tool);
        if (c.level != null) map.put("level", c.level);
        if (!c.args.isEmpty()) map.put("args", new LinkedHashMap<String,Object>(c.args));
        if (c.skill != null) map.put("skill", c.skill);
        if (c.server != null) map.put("server", c.server);
        if (c.extension != null) map.put("extension", c.extension);
        return map;
    }

    private static String writeJson(Object value) {
        StringBuilder b = new StringBuilder();
        writeJson(b, value);
        return b.toString();
    }

    private static void writeJson(StringBuilder b, Object value) {
        if (value == null) { b.append("null"); return; }
        if (value instanceof String) { quote(b, (String) value); return; }
        if (value instanceof Number || value instanceof Boolean) { b.append(value.toString()); return; }
        if (value instanceof Map) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<?,?> e : ((Map<?,?>) value).entrySet()) {
                if (!first) b.append(',');
                first = false;
                quote(b, String.valueOf(e.getKey()));
                b.append(':');
                writeJson(b, e.getValue());
            }
            b.append('}');
            return;
        }
        if (value instanceof Iterable) {
            b.append('[');
            boolean first = true;
            for (Object item : (Iterable<?>) value) {
                if (!first) b.append(',');
                first = false;
                writeJson(b, item);
            }
            b.append(']');
            return;
        }
        quote(b, String.valueOf(value));
    }

    private static void quote(StringBuilder b, String s) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                case '\b': b.append("\\b"); break;
                case '\f': b.append("\\f"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        b.append('"');
    }
}
