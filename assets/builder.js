// Agent Lab Builder extension: the tools only the built-in Builder profile gets.
// Drafts live in the Builder's workspace; calls go to the app, which stages exact copies
// and stores pending submissions or proposals. Nothing is approved here.
import { Type } from "typebox";

const BUILDER = "agentlab-builder:v1";

const SubmitSkillParams = Type.Object({
  path: Type.String({ description: "Folder in your workspace containing SKILL.md" }),
  reason: Type.String({ description: "Why the owner should approve this skill" }),
});

const ProposeParams = Type.Object({
  reason: Type.String({ description: "Why the owner should accept these profile changes" }),
  changes: Type.Array(Type.Any(), {
    description: "Changes, each an object with a type: create_profile, edit_profile, delete_profile, set_grant, add_rule, delete_rule, pick_skill, unpick_skill, pick_server, unpick_server, remove_skill, pick_extension, unpick_extension, remove_extension",
  }),
});

const TestExtensionParams = Type.Object({
  path: Type.String({ description: "Folder in your workspace containing manifest.json and index.js" }),
});

const SubmitExtensionParams = Type.Object({
  path: Type.String({ description: "Folder in your workspace containing manifest.json and index.js" }),
  reason: Type.String({ description: "Why the owner should approve this extension" }),
});

async function call(ctx, tool, params) {
  const answer = await ctx.ui.input(BUILDER, JSON.stringify({ tool, params: params ?? {} }));
  if (typeof answer !== "string" || answer.length === 0)
    throw new Error("The app did not answer the Builder tool.");
  let result;
  try { result = JSON.parse(answer); } catch (e) { throw new Error("The app sent an invalid Builder answer."); }
  if (!result || !result.ok) throw new Error(result && result.text ? result.text : "The Builder tool failed.");
  return { content: [{ type: "text", text: result.text || "Done." }], details: {} };
}

export default function (pi) {
  pi.registerTool({
    name: "submit_skill",
    label: "Submit skill",
    description: "Submit a skill folder from your workspace for the owner's approval. The folder must contain a SKILL.md with a valid name and description. An exact copy is kept in the app's pending list; it does not become active until the owner approves it. Submitting the same skill name again proposes an update.",
    promptSnippet: "submit_skill: submit a skill folder from your workspace for the owner's approval",
    promptGuidelines: ["Use submit_skill after writing a skill under your workspace; wait for the owner's approval before claiming it is available."],
    parameters: SubmitSkillParams,
    executionMode: "sequential",

    async execute(_toolCallId, params, _signal, _onUpdate, ctx) {
      return call(ctx, "submit_skill", params);
    },
  });

  pi.registerTool({
    name: "propose_profile_changes",
    label: "Propose profile changes",
    description: "Propose changes to agent profiles for the owner to review and accept in part or reject. One JSON object per change: create_profile (name, provider, model, optional systemPrompt, thinking), edit_profile (profile plus at least one of name, systemPrompt, provider, model, thinking), delete_profile (profile), set_grant (profile, tool, level off|ask|allow), add_rule or delete_rule (profile, tool, args object of argument values), pick_skill or unpick_skill (profile, skill), pick_server or unpick_server (profile, server), remove_skill (skill), pick_extension or unpick_extension (profile, extension), remove_extension (extension). profile is a profile name, its id, or self for the Builder. New profiles made in the same proposal can be targeted by their new name in later changes. A rule needs an Ask grant on its tool. You cannot add an MCP server, change the Builder's own tools, delete the Builder, or see any token or key. Nothing applies until the owner ticks changes and taps Apply.",
    promptSnippet: "propose_profile_changes: suggest profile, grant, rule, skill, extension or server-pick changes for the owner's approval",
    promptGuidelines: ["Use propose_profile_changes for changes to profiles; the owner accepts or rejects each change and nothing applies until then."],
    parameters: ProposeParams,
    executionMode: "sequential",

    async execute(_toolCallId, params, _signal, _onUpdate, ctx) {
      return call(ctx, "propose_profile_changes", params);
    },
  });

  pi.registerTool({
    name: "test_extension",
    label: "Test extension",
    description: "Run the extension folder in your workspace in a separate test process without the provider key. The owner sees what changed since the last test and any settings form, and must tap for every run. An extension folder has manifest.json (name, description, tools, settings) and index.js exporting a default function that receives pi and may only call pi.registerTool for tools listed in the manifest. At runtime the extension can read its settings JSON from the file named by AGENT_LAB_EXTENSION_SETTINGS, keyed by extension name. No third-party packages. The test result is kept for the owner's approval screen.",
    promptSnippet: "test_extension: run a draft extension after the owner taps, without the provider key",
    promptGuidelines: ["Use test_extension before submit_extension; every run needs the owner's tap and the result is shown at approval."],
    parameters: TestExtensionParams,
    executionMode: "sequential",

    async execute(_toolCallId, params, _signal, _onUpdate, ctx) {
      return call(ctx, "test_extension", params);
    },
  });

  pi.registerTool({
    name: "submit_extension",
    label: "Submit extension",
    description: "Submit an extension folder from your workspace for the owner's approval. The folder must contain manifest.json and index.js, and its files must be readable UTF-8 text (each at most 64 KiB, at most 100 files and 512 KiB in total). An extension only adds tools; it may not use the phone_ or mcp__ prefix, clash with built-in tools, use third-party packages, or register anything not listed in manifest.json. An exact copy is kept in the app's pending list; it does not become active until the owner approves it. Submitting the same extension name again proposes an update.",
    promptSnippet: "submit_extension: submit an extension folder from your workspace for the owner's approval",
    promptGuidelines: ["Use submit_extension after writing and testing an extension under your workspace; wait for the owner's approval before claiming it is available."],
    parameters: SubmitExtensionParams,
    executionMode: "sequential",

    async execute(_toolCallId, params, _signal, _onUpdate, ctx) {
      return call(ctx, "submit_extension", params);
    },
  });
}
