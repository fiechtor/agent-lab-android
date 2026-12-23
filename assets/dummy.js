import { Type } from "@sinclair/typebox";
export default function(pi) {
  pi.registerTool({
    name: "lab_receipt",
    label: "Local receipt",
    description: "Generate a random test receipt locally on this phone for the supplied label. Call this tool when asked to test tool execution; never invent a receipt.",
    parameters: Type.Object({ label: Type.String({ description: "Short user-provided label" }) }),
    async execute(_id, params) {
      const receipt = "LAB-" + Math.random().toString(36).slice(2,10).toUpperCase();
      const result = { label: String(params.label).slice(0,120), receipt, generatedAt: new Date().toISOString() };
      return { content: [{ type: "text", text: JSON.stringify(result) }], details: result };
    }
  });
  pi.on("session_start", async () => { pi.setActiveTools(["lab_receipt"]); });
  pi.on("tool_call", async (event) => {
    if (event.toolName !== "lab_receipt") return { block: true, reason: "Only the lab receipt tool is enabled." };
  });
}
