// Agent Lab routed-command context bridge. The app invokes this extension command with a
// compact JSON payload after carrying out a spoken command; it appends the record as a hidden
// custom message for the next model request without starting a turn, even while streaming.
export default function (pi) {
  pi.registerCommand("agentlab-route", {
    description: "Append an Agent Lab routed-command record to the session context",
    handler: async (args) => {
      let payload;
      try { payload = JSON.parse(args); } catch (e) { return; }
      if (!payload || typeof payload !== "object" || typeof payload.context !== "string" || !payload.context) return;
      pi.sendMessage({
        customType: "agentlab-route",
        content: payload.context,
        display: false,
        details: payload.details && typeof payload.details === "object" ? payload.details : {},
      }, { triggerTurn: false });
    },
  });
}
