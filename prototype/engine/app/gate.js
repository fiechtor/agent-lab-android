// PROTOTYPE (#27): guard gate built on cc-safety-net's library API.
import { createBashTool } from "@earendil-works/pi-coding-agent";
import { readFileSync, existsSync } from "node:fs";
export default async function (pi) {
  const { checkCommand } = await import("./ccsn/api.js");
  const cwd = process.cwd();
  pi.registerTool(createBashTool(cwd, {
    spawnHook: ({ command, cwd, env }) => { const e = { ...env }; delete e.AGENT_LAB_KEY; return { command, cwd, env: e }; },
  }));
  pi.on("session_start", async (_e, ctx) => {
    if (!existsSync(cwd + "/cases.json")) return;
    const cases = JSON.parse(readFileSync(cwd + "/cases.json", "utf8"));
    const t = Date.now();
    const out = cases.map((c) => { try { const r = checkCommand({ command: c, cwd }); return [r.kind, r.ruleId || ""]; } catch (x) { return ["error", String(x)]; } });
    ctx.ui.notify("CASES " + JSON.stringify({ ms: Date.now() - t, out }));
  });
  pi.on("tool_call", async (event, ctx) => {
    if (event.toolName !== "bash") return;
    const r = checkCommand({ command: event.input.command, cwd: ctx.cwd });
    if (r.kind === "allow") return;
    if (await ctx.ui.confirm("Command guard stopped this", r.ruleId + "\n" + event.input.command)) return;
    return { block: true, reason: r.reason };
  });
}
