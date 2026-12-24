// Agent Lab extension loader. Loads the approved (or draft) extensions the app copied for
// this session, wraps each pi so an extension can add only its listed tools, and reports what
// loaded so the app can show a chat notice for any extension that failed.
import { pathToFileURL } from "node:url";

const STATUS = "agentlab-ext:v1:";

export default async function (pi) {
  const entries = JSON.parse(process.env.AGENTLAB_EXTENSIONS || "[]");
  const results = [];
  for (const entry of entries) {
    const allowed = new Map((entry.tools || []).map((tool) => [tool.name, tool]));
    const pending = [];
    try {
      const mod = await import(pathToFileURL(entry.entry).href);
      const factory = mod && mod.default;
      if (typeof factory !== "function") throw new Error("index.js does not export a default function.");
      const proxy = new Proxy({}, {
        get(_target, name) {
          if (name === "registerTool") return registerTool;
          if (name === "then") return undefined;
          if (typeof name === "symbol") return undefined;
          throw new Error("An extension may only add tools; it used \"" + String(name) + "\".");
        },
        set(_target, name) {
          throw new Error("An extension may only add tools; it set \"" + String(name) + "\".");
        },
      });
      function registerTool(definition) {
        const definitionName = definition && definition.name;
        if (!definition || typeof definitionName !== "string") throw new Error("A tool needs a name.");
        const name = definitionName;
        const listed = allowed.get(name);
        if (!listed)
          throw new Error("The tool " + name + " is registered but not listed in manifest.json.");
        if (pending.some((tool) => tool.name === name))
          throw new Error("The tool " + name + " is registered twice.");
        const tool = { ...definition, name, description: listed.description };
        if (!tool.label) tool.label = name;
        tool.exposure = "direct";
        tool.defaultActive = true;
        pending.push(tool);
      }
      await factory(proxy);
      for (const tool of pending) pi.registerTool(tool);
      const names = pending.map((tool) => tool.name);
      const missing = [...allowed.keys()].filter((name) => !names.includes(name));
      results.push({ name: entry.name, ok: true, error: "", registered: names, missing });
    } catch (e) {
      results.push({
        name: entry.name, ok: false,
        error: String((e && e.message) || e || "unknown error"),
        registered: [], missing: [],
      });
    }
  }
  pi.on("session_start", async (_event, ctx) => {
    try { ctx.ui.notify(STATUS + JSON.stringify(results), "info"); } catch (_e) {}
  });
}
