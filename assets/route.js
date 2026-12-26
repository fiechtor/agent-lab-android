// Agent Lab routed-command context bridge. The app invokes this extension command with a
// compact JSON payload after carrying out a spoken command; it appends the record as a hidden
// custom message for the next model request without starting a turn, even while streaming.
// A routing fallback also passes its spoken prompt here, so the hidden note is appended
// before that prompt in one ordered command (also for a new session or a queued prompt).
export default function (pi) {
  pi.registerCommand("agentlab-route", {
    description: "Append an Agent Lab routed-command record to the session context",
    handler: async (args) => {
      let payload;
      try { payload = JSON.parse(args); } catch (e) { throw new Error("Invalid Agent Lab route payload."); }
      if (!payload || typeof payload !== "object" || typeof payload.context !== "string" || !payload.context) {
        throw new Error("Invalid Agent Lab route payload.");
      }
      const fallback = payload.fallback === true;
      if (fallback && (typeof payload.prompt !== "string" || payload.prompt.length === 0)) {
        throw new Error("Missing Agent Lab fallback prompt.");
      }
      pi.sendMessage({
        customType: fallback ? "agentlab-route-note" : "agentlab-route",
        content: payload.context,
        display: false,
        details: fallback ? { prompt: payload.prompt }
          : (payload.details && typeof payload.details === "object" ? payload.details : {}),
      }, { triggerTurn: false });
      if (fallback) pi.sendUserMessage(payload.prompt);
    },
  });

  function messageText(message) {
    if (!message) return "";
    const content = message.content;
    if (typeof content === "string") return content;
    if (Array.isArray(content))
      return content.filter((part) => part && part.type === "text").map((part) => part.text || "").join("");
    return "";
  }

  // Keep a fallback note only for the request right after it (including that request's
  // tool loop); drop earlier notes once a later user request exists, and drop an orphan
  // note whose prompt never started.
  pi.on("context", async (event) => {
    const messages = event.messages;
    if (!Array.isArray(messages)) return;
    let lastUser = -1;
    for (let i = 0; i < messages.length; i++)
      if (messages[i] && messages[i].role === "user") lastUser = i;
    let changed = false;
    const filtered = messages.filter((message, index) => {
      if (!message || message.role !== "custom" || message.customType !== "agentlab-route-note") return true;
      let nextUser = -1;
      for (let i = index + 1; i < messages.length; i++)
        if (messages[i] && messages[i].role === "user") { nextUser = i; break; }
      const expected = message.details && typeof message.details.prompt === "string" ? message.details.prompt : "";
      if (nextUser >= 0 && nextUser === lastUser && expected && messageText(messages[nextUser]) === expected) return true;
      changed = true;
      return false;
    });
    if (changed) return { messages: filtered };
  });
}
