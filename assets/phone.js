// Agent Lab phone tool bridge. Registers each granted phone tool and forwards its calls to the
// app, which checks the grant, asks the owner and runs the tool in its own process.
import { readFileSync } from "node:fs";

const PHONE = "agentlab-phone:v1";

export default function (pi) {
  const tools = JSON.parse(readFileSync(process.env.AGENT_LAB_PHONE_TOOLS, "utf8"));
  for (const tool of tools) {
    pi.registerTool({
      name: tool.name,
      label: tool.name,
      description: tool.description,
      parameters: tool.parameters,
      executionMode: "sequential",

      async execute(toolCallId, params, signal, _onUpdate, ctx) {
        const answer = await ctx.ui.input(PHONE, JSON.stringify({ tool: tool.name, toolCallId, args: params ?? {} }), { signal });
        if (typeof answer !== "string" || answer.length === 0) throw new Error("The app did not answer the phone tool.");
        const result = JSON.parse(answer);
        if (!result.ok) throw new Error(result.text);
        return { content: [{ type: "text", text: result.text }], details: {} };
      },
    });
  }
}
