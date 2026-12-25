// Agent Lab ask extension: one tool that stops the agent and asks the owner.
// The app shows the question in a bottom sheet with the choices and a text field.
import { Type } from "typebox";

const ASK = "agentlab-ask:v1";

const AskParams = Type.Object({
  question: Type.String({ description: "The question to ask the owner" }),
  choices: Type.Optional(Type.Array(Type.String(), { description: "Short answers the owner can pick; a text field is always shown too" })),
});

export default function (pi) {
  pi.registerTool({
    name: "ask",
    label: "Ask",
    description: "Ask the owner a question and wait for the answer. Use it when a decision or a missing detail stops you; give choices when they help. The owner can always type an answer instead.",
    promptSnippet: "ask: ask the owner a question, with choices, and wait for the answer",
    promptGuidelines: ["Use ask when you need the owner's decision or a detail you cannot find, instead of guessing."],
    parameters: AskParams,
    executionMode: "sequential",

    async execute(toolCallId, params, _signal, _onUpdate, ctx) {
      const payload = JSON.stringify({
        toolCallId,
        question: params.question,
        choices: Array.isArray(params.choices) ? params.choices : [],
      });
      const answer = await ctx.ui.input(ASK, payload);
      if (typeof answer !== "string" || answer.length === 0) {
        return { content: [{ type: "text", text: "The owner did not answer." }], details: { answered: false } };
      }
      return { content: [{ type: "text", text: answer }], details: { answered: true, answer } };
    },
  });
}
