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
    description: "Changes, each an object with a type: create_profile, edit_profile, delete_profile, set_grant, add_rule, delete_rule, pick_skill, unpick_skill, pick_server, unpick_server, remove_skill",
  }),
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
    description: "Propose changes to agent profiles for the owner to review and accept in part or reject. One JSON object per change: create_profile (name, provider, model, optional systemPrompt, thinking), edit_profile (profile plus at least one of name, systemPrompt, provider, model, thinking), delete_profile (profile), set_grant (profile, tool, level off|ask|allow), add_rule or delete_rule (profile, tool, args object of argument values), pick_skill or unpick_skill (profile, skill), pick_server or unpick_server (profile, server), remove_skill (skill). profile is a profile name, its id, or self for the Builder. New profiles made in the same proposal can be targeted by their new name in later changes. A rule needs an Ask grant on its tool. You cannot add an MCP server, change the Builder's own tools, delete the Builder, or see any token or key. Nothing applies until the owner ticks changes and taps Apply.",
    promptSnippet: "propose_profile_changes: suggest profile, grant, rule, skill or server-pick changes for the owner's approval",
    promptGuidelines: ["Use propose_profile_changes for changes to profiles; the owner accepts or rejects each change and nothing applies until then."],
    parameters: ProposeParams,
    executionMode: "sequential",

    async execute(_toolCallId, params, _signal, _onUpdate, ctx) {
      return call(ctx, "propose_profile_changes", params);
    },
  });
}
