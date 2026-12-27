package nl.fiechtor.agent;

import java.util.*;

// Markers shared between the app and the auth/login extensions over the JSON-RPC pipe.
final class AuthProtocol {
    static final String TOKEN_TAG = "agentlab-token:v1";
    static final String CATALOG_TAG = "agentlab-catalog:v1";
    static final String LOGIN_PROMPT_TAG = "agentlab-auth:prompt:v1";
    static final String LOGIN_CREDENTIAL_TAG = "agentlab-auth:credential:v1";
    static final String LOGIN_EVENT_PREFIX = "agentlab-auth:event:v1:";
    static final String LOGIN_RESULT_PREFIX = "agentlab-auth:result:v1:";
    static final String LOGIN_ERROR_PREFIX = "agentlab-auth:error:v1:";
    static final String AUTH_ERROR_PREFIX = "agentlab-auth:error:";
    static final String CATALOG_READY = "agentlab-catalog:ready";
    static final String TOKEN_SIGN_IN = "__agentlab_sign_in__";
    static final String TOKEN_RETRY_PREFIX = "__agentlab_retry__:";

    // A failed login message that is only a cancellation (prompt cancelled, back/outside on a
    // prompt, or the explicit sheet Cancel) must not be shown as a sign-in failure.
    static boolean isCancellation(String message) {
        if (message == null) return false;
        return message.trim().toLowerCase(Locale.ROOT)
            .matches("^(login|sign[- ]?in)(\\s+was)?\\s+cancell?ed\\.?$");
    }

    // Login/refresh engines load only loginauth.js: no other extensions, tools, MCP, skills,
    // prompt templates or context files. Credentials are not placed in argv or env.
    static List<String> loginEngineArgs(String executable, String providerId, String scriptPath, String modelArg) {
        return Arrays.asList(executable, "--mode", "rpc", "--no-session",
            "--no-extensions", "--no-skills", "--no-prompt-templates", "--no-context-files",
            "--no-tools", "--no-mcp", "-e", scriptPath,
            "--provider", providerId == null ? "" : providerId,
            "--model", modelArg == null || modelArg.isEmpty() ? "test-model" : modelArg);
    }

    static LinkedHashMap<String,String> loginEngineEnv(String action, String providerId, String deviceId) {
        LinkedHashMap<String,String> env = new LinkedHashMap<>();
        env.put("AGENT_LAB_AUTH_ACTION", action == null ? "" : action);
        env.put("AGENT_LAB_PROVIDER", providerId == null ? "" : providerId);
        env.put("AGENT_LAB_DEVICE_ID", deviceId == null ? "" : deviceId);
        env.put("AGENT_LAB_AUTH_NAME", "Agent Lab");
        return env;
    }

    private AuthProtocol() {}
}
