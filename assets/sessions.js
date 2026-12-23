// Agent Lab session tools: the app reads the profile's own session files and serves
// the text, so the agent gets no path and no raw file.
import { Type } from "typebox";

const SESSIONS = "agentlab-sessions:v1";

const SearchParams = Type.Object({
  query: Type.Optional(Type.String({ description: "Keyword to look for in titles and messages; leave it out to list recent sessions" })),
  limit: Type.Optional(Type.Number({ description: "How many sessions to list, up to 30 (default 10)" })),
});

const ReadParams = Type.Object({
  session: Type.String({ description: "The session name shown by search_sessions" }),
  part: Type.Optional(Type.Number({ description: "Which part to read, starting at 1" })),
});

async function bridge(ctx, tool, params) {
  const answer = await ctx.ui.input(SESSIONS, JSON.stringify({ tool, params }));
  if (typeof answer !== "string" || answer.length === 0) {
    return { content: [{ type: "text", text: "The owner did not answer." }], details: { answered: false } };
  }
  return { content: [{ type: "text", text: answer }], details: { answered: true } };
}

export default function (pi) {
  pi.registerTool({
    name: "search_sessions",
    label: "Search sessions",
    description: "Search this profile's other saved sessions by keyword, or list the recent ones with title and date. The current session and deleted ones are not included.",
    promptSnippet: "search_sessions: find this profile's other sessions by keyword, or list recent ones",
    parameters: SearchParams,
    executionMode: "sequential",

    async execute(_toolCallId, params, _signal, _onUpdate, ctx) {
      return bridge(ctx, "search_sessions", params ?? {});
    },
  });

  pi.registerTool({
    name: "read_session",
    label: "Read session",
    description: "Read one of this profile's other saved sessions, a part at a time. It shows the owner's messages, the replies and one line per tool call; no tool results or thinking.",
    promptSnippet: "read_session: read one of this profile's other sessions, a part at a time",
    parameters: ReadParams,
    executionMode: "sequential",

    async execute(_toolCallId, params, _signal, _onUpdate, ctx) {
      return bridge(ctx, "read_session", params ?? {});
    },
  });
}
