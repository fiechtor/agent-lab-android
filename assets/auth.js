// Agent Lab provider auth bridge. Registers the selected built-in provider with the key the
// app supplies in memory (AGENT_LAB_KEY); Pi's auth.json stays unused and no key is logged.
// AGENT_LAB_AUTH=oauth makes a session engine ask the app for the profile provider's current
// access token over the extension-UI pipe before each request; it never receives the refresh
// token or extra credential fields. AGENT_LAB_AUTH=oauth-catalog does the same once for a
// model-list engine, with only non-secret account metadata for provider filtering.
// AGENT_LAB_REFRESH=1 reloads the engine's model catalogs once on start for the Refresh action.
// AGENT_LAB_THINKING=off means a saved off is honoured without Pi clamping an unsupported model up.
function stripReasoning(payload) {
  if (!payload || typeof payload !== "object") return;
  delete payload.reasoning_effort;
  delete payload.reasoningEffort;
  delete payload.reasoning;
  delete payload.thinking;
  delete payload.promptMode;
  delete payload.output_config;
  delete payload.enable_thinking;
  delete payload.chat_template_kwargs;
  delete payload.chat_template_args;
  if (payload.config && typeof payload.config === "object") delete payload.config.thinkingConfig;
  if (payload.generationConfig && typeof payload.generationConfig === "object")
    delete payload.generationConfig.thinkingConfig;
  if (payload.additionalModelRequestFields && typeof payload.additionalModelRequestFields === "object") {
    delete payload.additionalModelRequestFields.reasoning_effort;
    delete payload.additionalModelRequestFields.reasoningEffort;
    delete payload.additionalModelRequestFields.reasoning;
    delete payload.additionalModelRequestFields.thinking;
    delete payload.additionalModelRequestFields.promptMode;
  }
}

const TOKEN_TAG = "agentlab-token:v1";
const CATALOG_TAG = "agentlab-catalog:v1";
const SIGN_IN_MARKER = "__agentlab_sign_in__";
const RETRY_MARKER = "__agentlab_retry__:";

async function refreshModels(ctx) {
  try {
    const signal = AbortSignal.timeout(12000);
    const result = await ctx.modelRegistry.refresh({ allowNetwork: true, force: true, signal });
    if (result && (result.aborted || (result.errors && result.errors.size > 0)))
      throw new Error("refresh failed");
    ctx.ui.notify("agentlab-models:refreshed", "info");
  } catch (e) {
    ctx.ui.notify("agentlab-models:failed", "warning");
  }
}

export default function (pi) {
  pi.on("before_provider_request", (event, ctx) => {
    if (process.env.AGENT_LAB_THINKING !== "off") return;
    const model = ctx && ctx.model;
    if (!model) return;
    const map = model.thinkingLevelMap;
    const listed = !!(ctx.modelRegistry && typeof ctx.modelRegistry.find === "function"
      && ctx.modelRegistry.find(model.provider, model.id));
    if (listed && !(map && map.off === null)) return; // listed model supports off unless map.off is null
    // map.off === null or an unlisted model: send no reasoning setting, as v0.10.0 did.
    const payload = event && event.payload;
    if (!payload || typeof payload !== "object") return;
    stripReasoning(payload);
    return payload;
  });
  // Normal sessions need rg/fd downloads for grep/find. Pi's main() already fixed the startup
  // offline mode from PI_OFFLINE before extensions load; removing it here only lets tools-manager
  // fetch missing tools. Catalog-only engines do not set AGENT_LAB_SESSION.
  pi.on("session_start", async () => {
    if (process.env.AGENT_LAB_SESSION === "1") delete process.env.PI_OFFLINE;
  });
  const provider = process.env.AGENT_LAB_PROVIDER || "";
  const key = process.env.AGENT_LAB_KEY || "";
  const mode = process.env.AGENT_LAB_AUTH || "";
  if (mode === "oauth" || mode === "oauth-catalog") {
    if (!provider) return;
    pi.on("session_start", async (_event, ctx) => {
      try {
        const baseProvider = ctx.modelRegistry.getProvider(provider);
        if (!baseProvider || !baseProvider.auth || !baseProvider.auth.oauth)
          throw new Error("This provider does not support sign in.");
        const oauth = baseProvider.auth.oauth;
        let catalogToken = "";
        let metadataCredential = null;
        if (mode === "oauth-catalog") {
          const raw = await ctx.ui.input(CATALOG_TAG, provider);
          if (typeof raw !== "string" || raw.length === 0 || raw === SIGN_IN_MARKER)
            throw new Error("Sign in again");
          if (raw.startsWith(RETRY_MARKER))
            throw new Error(raw.slice(RETRY_MARKER.length) || "Could not refresh sign-in. Try again.");
          const payload = JSON.parse(raw);
          if (!payload || typeof payload.access !== "string" || payload.access.length === 0)
            throw new Error("Sign in again");
          catalogToken = payload.access;
          metadataCredential = { type: "oauth", access: catalogToken, refresh: "", expires: Number.MAX_SAFE_INTEGER };
          for (const name of ["enterpriseUrl", "availableModelIds", "availableClassifierModelIds"])
            if (payload[name] !== undefined) metadataCredential[name] = payload[name];
        }
        const bridge = {
          name: "Agent Lab sign-in",
          async resolve() {
            let token = catalogToken;
            if (mode === "oauth") token = await ctx.ui.input(TOKEN_TAG, provider);
            if (typeof token !== "string" || token.length === 0 || token === SIGN_IN_MARKER)
              throw new Error("Sign in again");
            if (token.startsWith(RETRY_MARKER))
              throw new Error(token.slice(RETRY_MARKER.length) || "Could not refresh sign-in. Try again.");
            const auth = await oauth.toAuth({ type: "oauth", access: token, refresh: "", expires: Number.MAX_SAFE_INTEGER });
            return { auth, source: "OAuth" };
          },
          async check() { return { type: "api_key", source: "OAuth" }; },
        };
        const clone = { ...baseProvider, auth: { apiKey: bridge } };
        if (mode === "oauth-catalog") {
          if (typeof baseProvider.filterModels === "function")
            clone.filterModels = (models) => baseProvider.filterModels(models, metadataCredential);
          if (typeof baseProvider.filterAllModels === "function")
            clone.filterAllModels = (models) => baseProvider.filterAllModels(models, metadataCredential);
        }
        ctx.modelRegistry.registerProvider(clone);
        if (mode === "oauth-catalog") ctx.ui.notify("agentlab-catalog:ready", "info");
        if (process.env.AGENT_LAB_REFRESH === "1") await refreshModels(ctx);
      } catch (e) {
        if (mode === "oauth-catalog") ctx.ui.notify("agentlab-models:failed", "warning");
        else ctx.ui.notify("agentlab-auth:error:" + (e && e.message ? e.message : "Sign in failed."), "error");
      }
    });
    return;
  }
  if (!provider) return;
  pi.registerProvider(provider, { apiKey: "$AGENT_LAB_KEY" });
  if (!key || process.env.AGENT_LAB_REFRESH !== "1") return;
  pi.on("session_start", async (_event, ctx) => {
    await refreshModels(ctx);
  });
}
