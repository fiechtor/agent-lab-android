// PROTOTYPE, throwaway. One tool for the engine path of bench.py: switch one light through bench.py's
// Home Assistant proxy, so the engine never sees the Home Assistant token.
import { Type } from "typebox";

export default function (pi) {
  pi.registerTool({
    name: "set_light",
    label: "Set light",
    description: "Switch a light in the home.",
    parameters: Type.Object({
      light: Type.Union([Type.Literal("living_room"), Type.Literal("kitchen"), Type.Literal("bedroom")]),
      action: Type.Union([Type.Literal("turn_on"), Type.Literal("turn_off"), Type.Literal("toggle")]),
    }),
    async execute(_id, params) {
      const r = await fetch(process.env.BENCH_HA_PROXY, { method: "POST", body: JSON.stringify(params) });
      return { content: [{ type: "text", text: await r.text() }], details: {} };
    },
  });
}
