// Agent Lab gate extension. Asks the app before every tool call and blocks without a clear yes.
const GATE = "agentlab-gate:v1";
const READY = "agentlab-gate:ready";

export default function (pi) {
  pi.on("tool_call", async (event, ctx) => {
    let answer;
    try {
      const payload = JSON.stringify({ tool: event.toolName, args: event.input ?? {} });
      answer = await ctx.ui.input(GATE, payload);
    } catch (e) {
      return { block: true, reason: "The gate could not reach the app, so the call was refused." };
    }
    if (typeof answer !== "string" || answer.length === 0) {
      return { block: true, reason: "The owner did not answer, so the call was refused." };
    }
    let decision;
    try { decision = JSON.parse(answer); } catch (e) {
      return { block: true, reason: "The gate received an invalid answer, so the call was refused." };
    }
    if (decision && decision.allow === true) return undefined;
    const reason = decision && typeof decision.reason === "string" && decision.reason
      ? decision.reason
      : "The call was refused.";
    return { block: true, reason };
  });

  pi.on("session_start", async (event, ctx) => {
    // Fire-and-forget readiness signal to the app. Without it the session does not start.
    ctx.ui.notify(READY, "info");
  });
}
