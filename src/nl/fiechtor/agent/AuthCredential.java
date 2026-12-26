package nl.fiechtor.agent;

import java.util.*;

// Pure-Java OAuth credential parsed from the JSON Pi's login/refresh returns.
// The whole JSON is kept for refresh (some providers add extra fields such as a
// DPoP key); only the access token is ever handed to a session, and only
// whitelisted non-secret metadata is handed to a model-list process.
final class AuthCredential {
    static final long REFRESH_MARGIN_MS = 60_000L;
    private static final String[] SAFE_METADATA_KEYS = {
        "enterpriseUrl", "availableModelIds", "availableClassifierModelIds"
    };

    final String raw, access, refresh;
    final long expires;
    final LinkedHashMap<String,Object> fields;

    private AuthCredential(String raw, String access, String refresh, long expires,
            LinkedHashMap<String,Object> fields) {
        this.raw = raw; this.access = access; this.refresh = refresh; this.expires = expires;
        this.fields = fields;
    }

    static AuthCredential parse(String json) {
        if (json == null || json.trim().isEmpty()) throw new IllegalArgumentException("Missing sign-in credential.");
        Map<String,Object> map = Json.object(json);
        if (map == null) throw new IllegalArgumentException("The sign-in credential is not valid JSON.");
        Object type = map.get("type");
        if (type != null && !"oauth".equals(String.valueOf(type)))
            throw new IllegalArgumentException("The sign-in credential is not an OAuth credential.");
        Object access = map.get("access");
        if (!(access instanceof String) || ((String) access).trim().isEmpty())
            throw new IllegalArgumentException("The sign-in credential has no access token.");
        Object refresh = map.get("refresh");
        if (refresh != null && !(refresh instanceof String))
            throw new IllegalArgumentException("The sign-in credential has an invalid refresh token.");
        Object expires = map.get("expires");
        if (!(expires instanceof Number)) throw new IllegalArgumentException("The sign-in credential has no expiry.");
        double value = ((Number) expires).doubleValue();
        if (Double.isNaN(value) || Double.isInfinite(value) || value <= 0)
            throw new IllegalArgumentException("The sign-in credential has an invalid expiry.");
        long expiresMs = ((Number) expires).longValue();
        LinkedHashMap<String,Object> fields = new LinkedHashMap<>();
        for (Map.Entry<String,Object> e : map.entrySet()) fields.put(e.getKey(), e.getValue());
        return new AuthCredential(Grants.canonical(fields), (String) access,
            refresh == null ? "" : (String) refresh, expiresMs, fields);
    }

    // Pi subtracts its own skew from most providers; this margin keeps a token from
    // expiring between the check and the request.
    boolean needsRefresh(long nowMs) {
        return expires <= nowMs + REFRESH_MARGIN_MS;
    }

    boolean canRefresh() {
        return refresh != null && !refresh.isEmpty();
    }

    String accessToken() { return access; }

    // Model-list auth: current access token plus non-secret account metadata.
    // The refresh token and any other extras (for example google-ai-ultra's DPoP key)
    // never leave the app for a model-list or session process.
    String catalogJson() {
        LinkedHashMap<String,Object> out = new LinkedHashMap<>();
        out.put("type", "oauth");
        out.put("access", access);
        out.put("refresh", "");
        out.put("expires", expires);
        for (String key : SAFE_METADATA_KEYS)
            if (fields.containsKey(key)) out.put(key, fields.get(key));
        return Grants.canonical(out);
    }

    Collection<String> secretValues() {
        ArrayList<String> out = new ArrayList<>();
        if (!access.isEmpty()) out.add(access);
        if (!refresh.isEmpty()) out.add(refresh);
        Object dpop = fields.get("dpopKey");
        if (dpop instanceof Map) for (Object part : ((Map<?,?>) dpop).values())
            if (part instanceof String && ((String) part).length() >= 6) out.add((String) part);
        return out;
    }

    static String redact(String text, Collection<String> secrets) {
        String out = text == null ? "" : text;
        if (secrets != null) for (String secret : secrets)
            if (secret != null && secret.length() >= 4) out = out.replace(secret, "[redacted]");
        return McpServers.clean(out);
    }
}
