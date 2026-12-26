// Agent Lab provider auth bridge. Registers the selected built-in provider with the key the
// app supplies in memory (AGENT_LAB_KEY); Pi's auth.json stays unused and no key is logged.
// AGENT_LAB_REFRESH=1 reloads the engine's model catalogs once on start for the Refresh action.
// AGENT_LAB_THINKING=off means a saved off is honoured without Pi clamping an unsupported model up.
function stripReasoning(payload) {
  if (!payload || typeof payload !== "object") return;
  delete payload.reasoning_effort;
  delete payload.reasoning;
  delete payload.thinking;
  delete payload.output_config;
  delete payload.enable_thinking;
  if (payload.chat_template_kwargs && typeof payload.chat_template_kwargs === "object")
    delete payload.chat_template_kwargs.enable_thinking;
  if (payload.config && typeof payload.config === "object") delete payload.config.thinkingConfig;
  if (payload.generationConfig && typeof payload.generationConfig === "object")
    delete payload.generationConfig.thinkingConfig;
  if (payload.additionalModelRequestFields && typeof payload.additionalModelRequestFields === "object") {
    delete payload.additionalModelRequestFields.reasoning_effort;
    delete payload.additionalModelRequestFields.reasoning;
    delete payload.additionalModelRequestFields.thinking;
  }
}

export default function (pi) {
  pi.on("before_provider_request", (event, ctx) => {
    if (process.env.AGENT_LAB_THINKING !== "off") return;
    const map = ctx && ctx.model && ctx.model.thinkingLevelMap;
    if (map && typeof map.off === "string") return;
    // No real off value (or an unlisted model): send no reasoning setting, as v0.10.0 did.
    const payload = event && event.payload;
    if (!payload || typeof payload !== "object") return;
    stripReasoning(payload);
    return payload;
  });
  const provider = process.env.AGENT_LAB_PROVIDER || "";
  const key = process.env.AGENT_LAB_KEY || "";
  if (!provider) return;
  pi.registerProvider(provider, { apiKey: "$AGENT_LAB_KEY" });
  if (!key || process.env.AGENT_LAB_REFRESH !== "1") return;
  pi.on("session_start", async (_event, ctx) => {
    try {
      const signal = AbortSignal.timeout(12000);
      const result = await ctx.modelRegistry.refresh({ allowNetwork: true, force: true, signal });
      if (result && (result.aborted || (result.errors && result.errors.size > 0)))
        throw new Error("refresh failed");
      ctx.ui.notify("agentlab-models:refreshed", "info");
    } catch (e) {
      ctx.ui.notify("agentlab-models:failed", "warning");
    }
  });
}
