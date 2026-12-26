// Agent Lab provider auth bridge. Registers the selected built-in provider with the key the
// app supplies in memory (AGENT_LAB_KEY); Pi's auth.json stays unused and no key is logged.
// AGENT_LAB_REFRESH=1 reloads the engine's model catalogs once on start for the Refresh action.
export default function (pi) {
  const provider = process.env.AGENT_LAB_PROVIDER || "";
  const key = process.env.AGENT_LAB_KEY || "";
  if (!provider) return;
  pi.registerProvider(provider, { apiKey: "$AGENT_LAB_KEY" });
  if (!key || process.env.AGENT_LAB_REFRESH !== "1") return;
  pi.on("session_start", async (_event, ctx) => {
    try {
      const signal = AbortSignal.timeout(12000);
      await ctx.modelRegistry.refresh({ allowNetwork: true, force: true, signal });
      ctx.ui.notify("agentlab-models:refreshed", "info");
    } catch (e) {
      ctx.ui.notify("agentlab-models:failed", "warning");
    }
  });
}
