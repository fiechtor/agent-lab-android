// PROTOTYPE (issue #14). Registers the app's droid-mcp tools and forwards calls over the RPC pipe.
import { readFileSync } from "node:fs";
export default function (pi) {
  const raw = JSON.parse(readFileSync(process.env.AGENT_LAB_TOOLS, "utf8"));
  for (const t of Array.isArray(raw) ? raw : raw.tools) {
    pi.registerTool({
      name: t.name,
      label: t.name,
      description: t.description,
      parameters: t.parameters,
      async execute(_id, params, signal, _onUpdate, ctx) {
        const out = await ctx.ui.input("droidmcp:" + t.name, JSON.stringify(params), { signal });
        return { content: [{ type: "text", text: out ?? "cancelled" }] };
      }
    });
  }
}
