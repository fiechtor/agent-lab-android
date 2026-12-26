// Agent Lab gate extension. Asks the app before every tool call and blocks without a clear yes.
// Also replaces bash so its environment lacks AGENT_LAB_KEY and the MCP tokens, and calls cc-safety-net's
// checkCommand so a guarded command always reaches the app as a tap-only confirmation.
import { createBashTool } from "@earendil-works/pi-coding-agent";
import { checkCommand } from "./ccsn/api.js";

const GATE = "agentlab-gate:v1";
const READY = "agentlab-gate:ready";
const PHONE_PREFIX = "phone_";
const PHONE_EXT = process.env.AGENT_LAB_PHONE_EXT || "";

// The chat tells a refused call from a failed one by this prefix, also in a reopened session.
function refuse(reason) {
  return { block: true, reason: reason.startsWith("Refused: ") ? reason : "Refused: " + reason };
}

function guardHit(event, ctx) {
  if (event.toolName !== "bash") return null;
  const command = event.input && typeof event.input.command === "string" ? event.input.command : "";
  try {
    const result = checkCommand({ command, cwd: ctx.cwd || process.cwd() });
    if (!result || result.kind !== "deny") return null;
    return {
      ruleId: typeof result.ruleId === "string" ? result.ruleId : "",
      reason: typeof result.reason === "string" ? result.reason : "",
    };
  } catch (e) {
    return { ruleId: "guard.error", reason: "The command guard could not check this command." };
  }
}

export default function (pi) {
  function ownedByPhoneBridge(name) {
    if (!PHONE_EXT) return false;
    const tool = pi.getAllTools().find((candidate) => candidate.name === name);
    return !!tool && !!tool.sourceInfo && tool.sourceInfo.path === PHONE_EXT;
  }

  pi.registerTool(createBashTool(process.cwd(), {
    spawnHook: ({ command, cwd, env }) => {
      const next = { ...env };
      // Provider credentials and extra fields stay out of shell commands, like MCP tokens.
      for (const name of Object.keys(next)) {
        if (name.startsWith("AGENT_LAB_") || name.startsWith("AGENTLAB_MCP_") || name.startsWith("AGENTLAB_EXT")
          || name === "AZURE_OPENAI_BASE_URL" || name === "AZURE_OPENAI_RESOURCE_NAME"
          || name === "AWS_REGION" || name === "AWS_DEFAULT_REGION"
          || name === "CLOUDFLARE_ACCOUNT_ID" || name === "CLOUDFLARE_GATEWAY_ID"
          || name === "GOOGLE_CLOUD_PROJECT" || name === "GOOGLE_CLOUD_LOCATION") delete next[name];
      }
      return { command, cwd, env: next };
    },
  }));

  pi.on("tool_call", async (event, ctx) => {
    if (typeof event.toolName === "string" && event.toolName.startsWith(PHONE_PREFIX)) {
      if (!ownedByPhoneBridge(event.toolName)) {
        return refuse("Only Agent Lab's phone bridge may use the phone_ prefix.");
      }
      // The bridge asks the app for the grant, confirmation and Android access when the tool runs.
      return undefined;
    }
    let answer;
    try {
      const guard = guardHit(event, ctx);
      const payload = { tool: event.toolName, toolCallId: event.toolCallId, args: event.input ?? {} };
      if (guard) payload.guard = guard;
      answer = await ctx.ui.input(GATE, JSON.stringify(payload));
    } catch (e) {
      return refuse("The gate could not reach the app, so the call was refused.");
    }
    if (typeof answer !== "string" || answer.length === 0) {
      return refuse("The owner did not answer, so the call was refused.");
    }
    let decision;
    try { decision = JSON.parse(answer); } catch (e) {
      return refuse("The gate received an invalid answer, so the call was refused.");
    }
    if (decision && decision.allow === true) return undefined;
    const reason = decision && typeof decision.reason === "string" && decision.reason
      ? decision.reason
      : "The call was refused.";
    return refuse(reason);
  });

  pi.on("session_start", async (event, ctx) => {
    // Fire-and-forget readiness signal to the app. Without it the session does not start.
    ctx.ui.notify(READY, "info");
  });
}
