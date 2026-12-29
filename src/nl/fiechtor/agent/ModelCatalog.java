package nl.fiechtor.agent;

import java.util.*;

// Pure-Java reading of Pi's RPC provider/model lists, the extra fields some providers
// need beside an API key, and the provider limits for routing models.
final class ModelCatalog {
    static final class Model {
        final String id, name;
        final boolean reasoning;
        final List<String> input;
        final long contextWindow;
        // Null when the list came from get_providers (chat metadata only).
        final List<String> thinkingLevels;

        Model(String id, String name, boolean reasoning, List<String> input, long contextWindow,
                List<String> thinkingLevels) {
            this.id = id == null ? "" : id;
            this.name = name == null || name.isEmpty() ? this.id : name;
            this.reasoning = reasoning;
            this.input = input == null ? Collections.<String>emptyList() : new ArrayList<>(input);
            this.contextWindow = contextWindow;
            this.thinkingLevels = thinkingLevels == null ? null : new ArrayList<>(thinkingLevels);
        }
    }

    static final class Provider {
        final String id, name, apiKeyLabel, oauthName, oauthLoginLabel;
        final boolean hasApiKey, hasOAuth, oauthSubscription, configured;
        final List<Model> models;
        final Set<String> available;

        Provider(String id, String name, boolean hasApiKey, String apiKeyLabel, boolean hasOAuth,
                String oauthName, String oauthLoginLabel, boolean oauthSubscription, boolean configured,
                List<Model> models, Set<String> available) {
            this.id = id == null ? "" : id;
            this.name = name == null || name.isEmpty() ? this.id : name;
            this.hasApiKey = hasApiKey;
            this.apiKeyLabel = apiKeyLabel == null || apiKeyLabel.isEmpty() ? "API key" : apiKeyLabel;
            this.hasOAuth = hasOAuth;
            this.oauthName = oauthName == null ? "" : oauthName;
            this.oauthLoginLabel = oauthLoginLabel == null ? "" : oauthLoginLabel;
            this.oauthSubscription = oauthSubscription;
            this.configured = configured;
            this.models = models == null ? new ArrayList<Model>() : models;
            this.available = available == null ? new LinkedHashSet<String>() : available;
        }

        String displayName() { return name; }
        boolean canSignInWithKey() { return hasApiKey; }
    }

    // An invalid extra field, so the form can open it.
    static final class FieldException extends IllegalArgumentException {
        final String key;
        FieldException(String key, String message) { super(message); this.key = key; }
    }

    static final class Field {
        final String key, label, hint;
        final boolean required;
        Field(String key, String label, String hint, boolean required) {
            this.key = key; this.label = label; this.hint = hint; this.required = required;
        }
    }

    private ModelCatalog() {}

    static List<Provider> parseProviders(String line) {
        Map<String,Object> response = Json.object(line == null ? "" : line.trim());
        if (response == null || !"response".equals(response.get("type")) || !Boolean.TRUE.equals(response.get("success")))
            return null;
        Object data = response.get("data");
        if (!(data instanceof Map)) return null;
        Object list = ((Map<?,?>) data).get("providers");
        if (!(list instanceof List)) return null;
        ArrayList<Provider> out = new ArrayList<>();
        for (Object entry : (List<?>) list) {
            if (!(entry instanceof Map)) continue;
            Map<?,?> p = (Map<?,?>) entry;
            String id = str(p.get("id"));
            if (id.isEmpty()) continue;
            boolean hasApiKey = p.get("apiKey") instanceof Map;
            String apiKeyLabel = "";
            if (hasApiKey) apiKeyLabel = str(((Map<?,?>) p.get("apiKey")).get("name"));
            boolean hasOAuth = p.get("oauth") instanceof Map;
            String oauthName = "", oauthLogin = "";
            boolean subscription = false;
            if (hasOAuth) {
                Map<?,?> o = (Map<?,?>) p.get("oauth");
                oauthName = str(o.get("name"));
                oauthLogin = str(o.get("loginLabel"));
                subscription = Boolean.TRUE.equals(o.get("subscription"));
            }
            boolean configured = Boolean.TRUE.equals(p.get("configured"));
            ArrayList<Model> models = new ArrayList<>();
            Object rawModels = p.get("models");
            if (rawModels instanceof List) for (Object item : (List<?>) rawModels) {
                if (!(item instanceof Map)) continue;
                Map<?,?> m = (Map<?,?>) item;
                String mid = str(m.get("id"));
                if (mid.isEmpty()) continue;
                ArrayList<String> input = new ArrayList<>();
                if (m.get("input") instanceof List) for (Object part : (List<?>) m.get("input"))
                    if (part != null) input.add(String.valueOf(part));
                models.add(new Model(mid, str(m.get("name")), Boolean.TRUE.equals(m.get("reasoning")),
                    input, number(m.get("contextWindow")), null));
            }
            LinkedHashSet<String> available = new LinkedHashSet<>();
            if (p.get("available") instanceof List) for (Object item : (List<?>) p.get("available"))
                if (item != null) available.add(String.valueOf(item));
            out.add(new Provider(id, str(p.get("name")), hasApiKey, apiKeyLabel, hasOAuth,
                oauthName, oauthLogin, subscription, configured, models, available));
        }
        return out;
    }

    // Full model metadata from get_available_models, keyed by provider then model id.
    static Map<String, Map<String, Model>> parseAvailableModels(String line) {
        Map<String,Object> response = Json.object(line == null ? "" : line.trim());
        if (response == null || !"response".equals(response.get("type")) || !Boolean.TRUE.equals(response.get("success")))
            return null;
        Object data = response.get("data");
        if (!(data instanceof Map)) return null;
        Object list = ((Map<?,?>) data).get("models");
        if (!(list instanceof List)) return null;
        LinkedHashMap<String, Map<String, Model>> out = new LinkedHashMap<>();
        for (Object entry : (List<?>) list) {
            if (!(entry instanceof Map)) continue;
            Map<?,?> m = (Map<?,?>) entry;
            String id = str(m.get("id"));
            String provider = str(m.get("provider"));
            if (id.isEmpty() || provider.isEmpty()) continue;
            if (!"chat".equals(str(m.get("type")) == "" ? "chat" : str(m.get("type")))) continue;
            ArrayList<String> input = new ArrayList<>();
            if (m.get("input") instanceof List) for (Object part : (List<?>) m.get("input"))
                if (part != null) input.add(String.valueOf(part));
            Model model = new Model(id, str(m.get("name")), Boolean.TRUE.equals(m.get("reasoning")),
                input, number(m.get("contextWindow")), thinkingLevels(m));
            Map<String, Model> byId = out.get(provider);
            if (byId == null) { byId = new LinkedHashMap<>(); out.put(provider, byId); }
            byId.put(id, model);
        }
        return out;
    }

    // Pi's getSupportedThinkingLevels rule: off is supported unless thinkingLevelMap.off is
    // explicitly null; an omitted off key means the provider's own off setting is sent.
    private static List<String> thinkingLevels(Map<?,?> model) {
        boolean reasoning = Boolean.TRUE.equals(model.get("reasoning"));
        if (!reasoning) return Collections.singletonList("off");
        Map<?,?> map = model.get("thinkingLevelMap") instanceof Map ? (Map<?,?>) model.get("thinkingLevelMap") : null;
        ArrayList<String> out = new ArrayList<>();
        for (String level : Store.THINKING) {
            if (map != null && map.containsKey(level) && map.get(level) == null) continue;
            if (("xhigh".equals(level) || "max".equals(level)) && (map == null || !map.containsKey(level) || map.get(level) == null))
                continue;
            out.add(level);
        }
        return out;
    }

    static boolean offersOff(Model model) {
        return model != null && model.thinkingLevels != null && model.thinkingLevels.contains("off");
    }

    // Models for the selector: when the engine reports available ids, keep the usable ones.
    static List<Model> visibleModels(Provider provider) {
        ArrayList<Model> out = new ArrayList<>();
        if (provider == null) return out;
        boolean useAvailable = !provider.available.isEmpty();
        for (Model m : provider.models) {
            if (useAvailable && !provider.available.contains(m.id)) continue;
            out.add(m);
        }
        return out;
    }

    static Model mergeDetail(Model model, Model detail) {
        if (model == null || detail == null || detail.thinkingLevels == null) return model;
        return new Model(model.id, model.name, model.reasoning, model.input, model.contextWindow, detail.thinkingLevels);
    }

    static boolean matches(String text, String query) {
        if (query == null || query.trim().isEmpty()) return true;
        if (text == null) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        for (String token : query.trim().toLowerCase(Locale.ROOT).split("\\s+"))
            if (!lower.contains(token)) return false;
        return true;
    }

    static List<Provider> searchProviders(List<Provider> providers, String query) {
        ArrayList<Provider> out = new ArrayList<>();
        if (providers == null) return out;
        for (Provider p : providers)
            if (matches(p.name + " " + p.id, query)) out.add(p);
        return out;
    }

    static List<Model> searchModels(List<Model> models, String query) {
        ArrayList<Model> out = new ArrayList<>();
        if (models == null) return out;
        for (Model m : models)
            if (matches(m.name + " " + m.id, query)) out.add(m);
        return out;
    }

    // Extra fields asked for beside the key. Vertex with an API key needs none.
    static List<Field> fieldsFor(String providerId) {
        if ("azure".equals(providerId))
            return Collections.singletonList(new Field("endpoint", "Endpoint", "Base URL or resource name", true));
        if ("amazon-bedrock".equals(providerId))
            return Collections.singletonList(new Field("region", "Region", "e.g. us-east-1", true));
        if ("cloudflare-workers-ai".equals(providerId))
            return Collections.singletonList(new Field("account", "Account ID", "", true));
        if ("cloudflare-ai-gateway".equals(providerId))
            return Arrays.asList(new Field("account", "Account ID", "", true),
                new Field("gateway", "Gateway ID", "", true));
        return Collections.emptyList();
    }

    static LinkedHashMap<String,String> normalizeFields(String providerId, Map<String,String> input) {
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        if (input == null) input = Collections.emptyMap();
        for (Field field : fieldsFor(providerId)) try {
            String value = clean(input.get(field.key));
            if (value.isEmpty()) {
                if (field.required) throw new IllegalArgumentException("Enter " + field.label + ".");
                continue;
            }
            if (value.length() > 500) throw new IllegalArgumentException(field.label + " is too long.");
            if ("azure".equals(providerId) && "endpoint".equals(field.key)) {
                String lower = value.toLowerCase(Locale.ROOT);
                if (lower.startsWith("http://"))
                    throw new IllegalArgumentException("Enter an HTTPS URL or a resource name.");
                if (lower.startsWith("https://") || value.contains("://")) {
                    value = Store.normalizeBase(value);
                    if (value.regionMatches(true, 0, "https://", 0, 8))
                        value = "https://" + value.substring(8);
                }
            }
            out.put(field.key, value);
        } catch (IllegalArgumentException ex) { throw new FieldException(field.key, ex.getMessage()); }
        return out;
    }

    // Pi's documented environment variables for the extra fields; the key itself stays AGENT_LAB_KEY.
    static LinkedHashMap<String,String> extraEnv(String providerId, Map<String,String> fields) {
        LinkedHashMap<String,String> out = new LinkedHashMap<>();
        if (providerId == null || fields == null) return out;
        if ("azure".equals(providerId)) {
            String endpoint = clean(fields.get("endpoint"));
            if (!endpoint.isEmpty()) {
                if (endpoint.startsWith("http://") || endpoint.startsWith("https://"))
                    out.put("AZURE_OPENAI_BASE_URL", endpoint.replaceAll("/+$", ""));
                else out.put("AZURE_OPENAI_RESOURCE_NAME", endpoint);
            }
        } else if ("amazon-bedrock".equals(providerId)) {
            String region = clean(fields.get("region"));
            if (!region.isEmpty()) {
                out.put("AWS_REGION", region);
                out.put("AWS_DEFAULT_REGION", region);
            }
        } else if ("cloudflare-workers-ai".equals(providerId) || "cloudflare-ai-gateway".equals(providerId)) {
            String account = clean(fields.get("account"));
            if (!account.isEmpty()) out.put("CLOUDFLARE_ACCOUNT_ID", account);
            if ("cloudflare-ai-gateway".equals(providerId)) {
                String gateway = clean(fields.get("gateway"));
                if (!gateway.isEmpty()) out.put("CLOUDFLARE_GATEWAY_ID", gateway);
            }
        }
        return out;
    }

    static String clean(String value) {
        if (value == null) return "";
        String v = value.trim();
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c < 0x20 || c == 0x7f)
                throw new IllegalArgumentException("Remove control characters from the field.");
        }
        return v;
    }

    /** Extra values that must never be shown in an error or log. */
    static Collection<String> credentialValues(String key, Map<String,String> fields) {
        ArrayList<String> out = new ArrayList<>();
        if (key != null && !key.trim().isEmpty()) out.add(key.trim());
        if (fields != null) for (String v : fields.values())
            if (v != null && !v.trim().isEmpty()) out.add(v.trim());
        return out;
    }

    // Providers whose decision models the app's /decisions client covers, plus Custom.
    // OpenRouter, GitHub Copilot and OpenCode Go are known to answer /decisions; System One
    // providers are not offered until that transport is supported.
    static final LinkedHashSet<String> DECISION_PROVIDERS = new LinkedHashSet<>(Arrays.asList(
        "openrouter", "github-copilot", "opencode-go"));

    static boolean decisionProviderAllowed(String engineId, boolean custom) {
        return custom || (engineId != null && DECISION_PROVIDERS.contains(engineId));
    }

    static String decisionBase(String engineId) {
        if ("openrouter".equals(engineId)) return "https://openrouter.ai/api/v1";
        if ("github-copilot".equals(engineId)) return "https://api.individual.githubcopilot.com/v1";
        if ("opencode-go".equals(engineId)) return "https://opencode.ai/inference/go/openai/v1";
        return "";
    }

    // GitHub Copilot's OAuth token names its account endpoint (proxy-ep); enterprise accounts
    // differ from the default individual host. Tokens without one keep the default.
    static String copilotApiHost(String accessToken) {
        if (accessToken == null) return "";
        int at = accessToken.indexOf("proxy-ep=");
        if (at < 0) return "";
        String host = accessToken.substring(at + "proxy-ep=".length());
        int end = host.indexOf(';');
        if (end >= 0) host = host.substring(0, end);
        if (host.startsWith("proxy.")) host = "api." + host.substring("proxy.".length());
        if (host.isEmpty() || host.length() > 253) return "";
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '-'))
                return "";
        }
        return host.toLowerCase(Locale.ROOT);
    }

    static String decisionBaseFor(String engineId, boolean custom, String customBase, String accessToken) {
        if (custom) return customBase == null ? "" : customBase;
        if ("github-copilot".equals(engineId)) {
            String host = copilotApiHost(accessToken);
            if (!host.isEmpty()) return "https://" + host + "/v1";
        }
        return decisionBase(engineId);
    }

    // Built-in provider ids and display names used for the old OpenRouter / OpenCode Go presets.
    static String legacyEngineId(String preset) {
        if ("OpenRouter".equals(preset) || "openrouter".equals(preset)) return "openrouter";
        if ("OpenCode Go".equals(preset) || "opencode-go".equals(preset)) return "opencode-go";
        return null;
    }

    static String legacyName(String preset) {
        if ("OpenRouter".equals(preset) || "openrouter".equals(preset)) return "OpenRouter";
        if ("OpenCode Go".equals(preset) || "opencode-go".equals(preset)) return "OpenCode Go";
        if ("opencode".equals(preset)) return "OpenCode Zen";
        return null;
    }

    static String legacyBase(String preset) {
        if ("OpenRouter".equals(preset) || "openrouter".equals(preset)) return "https://openrouter.ai/api/v1";
        if ("OpenCode Go".equals(preset) || "opencode-go".equals(preset)) return "https://opencode.ai/inference/go/openai/v1";
        return "";
    }

    private static String str(Object value) { return value == null ? "" : String.valueOf(value); }

    private static long number(Object value) {
        if (value instanceof Number) return ((Number) value).longValue();
        if (value instanceof String) try { return Long.parseLong(((String) value).trim()); } catch (NumberFormatException ignored) {}
        return 0;
    }
}
