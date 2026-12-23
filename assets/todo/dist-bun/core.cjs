// @bun @bun-cjs
(function(exports, require, module, __filename, __dirname) {var __create = Object.create;
var __getProtoOf = Object.getPrototypeOf;
var __defProp = Object.defineProperty;
var __getOwnPropNames = Object.getOwnPropertyNames;
var __getOwnPropDesc = Object.getOwnPropertyDescriptor;
var __hasOwnProp = Object.prototype.hasOwnProperty;
function __accessProp(key) {
  return this[key];
}
var __toESMCache_node;
var __toESMCache_esm;
var __toESM = (mod, isNodeMode, target) => {
  var canCache = mod != null && typeof mod === "object";
  if (canCache) {
    var cache = isNodeMode ? __toESMCache_node ??= new WeakMap : __toESMCache_esm ??= new WeakMap;
    var cached = cache.get(mod);
    if (cached)
      return cached;
  }
  target = mod != null ? __create(__getProtoOf(mod)) : {};
  const to = isNodeMode || !mod || !mod.__esModule || !__hasOwnProp.call(mod, "default") ? __defProp(target, "default", { value: mod, enumerable: true }) : target;
  if (mod && typeof mod === "object" || typeof mod === "function") {
    for (let key of __getOwnPropNames(mod))
      if (!__hasOwnProp.call(to, key))
        __defProp(to, key, {
          get: __accessProp.bind(mod, key),
          enumerable: true
        });
  }
  if (canCache)
    cache.set(mod, to);
  return to;
};
var __toCommonJS = (from) => {
  var entry = (__moduleCache ??= new WeakMap).get(from), desc;
  if (entry)
    return entry;
  entry = __defProp({}, "__esModule", { value: true });
  if (from && typeof from === "object" || typeof from === "function") {
    for (var key of __getOwnPropNames(from))
      if (!__hasOwnProp.call(entry, key))
        __defProp(entry, key, {
          get: __accessProp.bind(from, key),
          enumerable: !(desc = __getOwnPropDesc(from, key)) || desc.enumerable
        });
  }
  __moduleCache.set(from, entry);
  return entry;
};
var __moduleCache;
var __commonJS = (cb, mod) => () => (mod || cb((mod = { exports: {} }).exports, mod), mod.exports);
var __returnValue = (v) => v;
function __exportSetter(name, newValue) {
  this[name] = __returnValue.bind(null, newValue);
}
var __export = (target, all) => {
  for (var name in all)
    __defProp(target, name, {
      get: all[name],
      enumerable: true,
      configurable: true,
      set: __exportSetter.bind(all, name)
    });
};
var __esm = (fn, res, err) => () => {
  if (fn)
    try {
      res = fn(fn = 0);
    } catch (e) {
      err = [e];
    }
  if (err)
    throw err[0];
  return res;
};

// pi-host:typebox
var require_typebox = __commonJS(function(exports2, module2) {
  module2.exports = globalThis[Symbol.for("opensec-pi-todo@2.13.2:host-modules")]("typebox");
});

// pi-host:typebox/value
var require_value = __commonJS(function(exports2, module2) {
  module2.exports = globalThis[Symbol.for("opensec-pi-todo@2.13.2:host-modules")]("typebox/value");
});

// node_modules/@juicesharp/rpiv-config/config.ts
function expandTilde(p) {
  if (p === "~")
    return import_node_os.homedir();
  if (p.startsWith("~/"))
    return import_node_path.join(import_node_os.homedir(), p.slice(2));
  return p;
}
function defaultConfigDir() {
  return import_node_path.join(import_node_os.homedir(), ".config");
}
function resolveConfigDir() {
  const xdg = readEnvVar("XDG_CONFIG_HOME");
  if (!xdg)
    return defaultConfigDir();
  const expanded = expandTilde(xdg);
  return import_node_path.isAbsolute(expanded) ? expanded : defaultConfigDir();
}
function legacyConfigPath(name, file = "config.json") {
  return import_node_path.join(defaultConfigDir(), name, file);
}
function configPath(name, file = "config.json") {
  return import_node_path.join(resolveConfigDir(), name, file);
}
function loadJsonConfig(path) {
  if (!import_node_fs.existsSync(path))
    return {};
  try {
    const parsed = JSON.parse(import_node_fs.readFileSync(path, "utf-8"));
    if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed))
      return {};
    return parsed;
  } catch (err) {
    console.warn(`rpiv-config: invalid JSON at ${path}, using default ({}) \u2014 ${err.message}`);
    return {};
  }
}
function loadJsonConfigWithLegacyFallback(name, file = "config.json") {
  const xdgPath = configPath(name, file);
  if (import_node_fs.existsSync(xdgPath)) {
    return loadJsonConfig(xdgPath);
  }
  return loadJsonConfig(legacyConfigPath(name, file));
}
function validateGuidanceFields(fields) {
  if (!fields || typeof fields !== "object")
    return {};
  const g = fields;
  const result = {};
  if (typeof g.promptSnippet === "string" && g.promptSnippet.length > 0) {
    result.promptSnippet = g.promptSnippet;
  }
  if (Array.isArray(g.promptGuidelines) && g.promptGuidelines.length > 0 && g.promptGuidelines.every((s) => typeof s === "string" && s.length > 0)) {
    result.promptGuidelines = g.promptGuidelines;
  }
  if (typeof g.description === "string" && g.description.length > 0) {
    result.description = g.description;
  }
  return result;
}
function readEnvVar(key, fallback) {
  return process.env[key]?.trim() || fallback;
}
var import_node_fs, import_node_os, import_node_path, import_typebox, import_value, GuidanceFieldsSchema;
var init_config = __esm(() => {
  import_node_fs = require("fs");
  import_node_os = require("os");
  import_node_path = require("path");
  import_typebox = __toESM(require_typebox(), 1);
  import_value = __toESM(require_value(), 1);
  GuidanceFieldsSchema = import_typebox.Type.Object({
    promptSnippet: import_typebox.Type.Optional(import_typebox.Type.String()),
    promptGuidelines: import_typebox.Type.Optional(import_typebox.Type.Array(import_typebox.Type.String())),
    description: import_typebox.Type.Optional(import_typebox.Type.String())
  }, { additionalProperties: true });
});

// node_modules/@juicesharp/rpiv-config/index.ts
var init_rpiv_config = __esm(() => {
  init_config();
});

// node_modules/@juicesharp/rpiv-i18n/i18n.ts
function getRuntime() {
  const g = globalThis;
  let rt = g[I18N_RUNTIME_KEY];
  if (!rt) {
    rt = { registry: new Map, activeLocale: undefined, activeStrings: new Map };
    g[I18N_RUNTIME_KEY] = rt;
  }
  return rt;
}
function pickStringsForLocale(byLocale, locale) {
  if (locale && locale !== DEFAULT_FALLBACK_LOCALE) {
    const overlay = byLocale.get(locale);
    const base = byLocale.get(DEFAULT_FALLBACK_LOCALE) ?? {};
    if (overlay)
      return Object.freeze({ ...base, ...overlay });
    return base;
  }
  return byLocale.get(DEFAULT_FALLBACK_LOCALE) ?? {};
}
function rebuildActive() {
  const rt = getRuntime();
  rt.activeStrings.clear();
  for (const [namespace, byLocale] of rt.registry) {
    rt.activeStrings.set(namespace, pickStringsForLocale(byLocale, rt.activeLocale));
  }
  writeRegistry();
}
function snapshotForGlobal() {
  const snapshot = {};
  for (const [namespace, strings] of getRuntime().activeStrings) {
    snapshot[namespace] = strings;
  }
  return Object.freeze(snapshot);
}
function writeRegistry() {
  const state = Object.freeze({
    locale: getRuntime().activeLocale,
    namespaces: snapshotForGlobal()
  });
  globalThis[I18N_STATE_KEY] = state;
}
function registerStrings(namespace, byLocale) {
  const map = new Map;
  for (const [code, strings] of Object.entries(byLocale)) {
    map.set(code, Object.freeze({ ...strings }));
  }
  getRuntime().registry.set(namespace, map);
  rebuildActive();
}
function tr(namespace, key, fallback) {
  const strings = getRuntime().activeStrings.get(namespace);
  if (!strings)
    return fallback;
  const value = strings[key];
  return typeof value === "string" && value.length > 0 ? value : fallback;
}
function scope(namespace) {
  return (key, fallback) => tr(namespace, key, fallback);
}
function applyLocale(locale) {
  getRuntime().activeLocale = locale;
  rebuildActive();
}
function loadLocaleConfig() {
  return loadJsonConfigWithLegacyFallback("rpiv-i18n", "locale.json");
}
function parseLangEnv(value) {
  if (!value)
    return;
  const lang = value.split("_")[0]?.split(".")[0];
  if (!lang || lang === "C" || lang === "POSIX")
    return;
  return lang;
}
function detectLocaleFromConfigAndEnv() {
  const config = loadLocaleConfig();
  if (config.locale)
    return config.locale;
  return parseLangEnv(process.env.LANG) ?? parseLangEnv(process.env.LC_ALL);
}
var I18N_STATE_KEY, I18N_RUNTIME_KEY, LOCALE_CONFIG_PATH, DEFAULT_FALLBACK_LOCALE = "en", SUPPORTED_LOCALES;
var init_i18n = __esm(() => {
  init_rpiv_config();
  I18N_STATE_KEY = Symbol.for("rpiv-i18n");
  I18N_RUNTIME_KEY = Symbol.for("rpiv-i18n.runtime");
  LOCALE_CONFIG_PATH = configPath("rpiv-i18n", "locale.json");
  SUPPORTED_LOCALES = [
    { code: "de", label: "Deutsch" },
    { code: DEFAULT_FALLBACK_LOCALE, label: "English" },
    { code: "es", label: "Espa\xF1ol" },
    { code: "fr", label: "Fran\xE7ais" },
    { code: "pt", label: "Portugu\xEAs" },
    { code: "pt-BR", label: "Portugu\xEAs (Brasil)" },
    { code: "ru", label: "\u0420\u0443\u0441\u0441\u043A\u0438\u0439" },
    { code: "uk", label: "\u0423\u043A\u0440\u0430\u0457\u043D\u0441\u044C\u043A\u0430" },
    { code: "zh", label: "\u4E2D\u6587" }
  ];
  applyLocale(detectLocaleFromConfigAndEnv());
});

// config.ts
function setConfigWarningSink(sink) {
  warningSink = sink;
}
function warnOnce(message) {
  if (warnedMessages.has(message))
    return;
  if (warnedMessages.size >= MAX_WARNED_MESSAGES)
    warnedMessages.clear();
  warnedMessages.add(message);
  if (warningSink) {
    try {
      warningSink(message);
      return;
    } catch {}
  }
  console.warn(message);
}
function statFile(path) {
  try {
    return import_node_fs3.statSync(path, { throwIfNoEntry: false }) ?? undefined;
  } catch {
    return;
  }
}
function locateConfig() {
  const xdgPath = configPath(CONFIG_NAME);
  const xdgStat = statFile(xdgPath);
  if (xdgStat)
    return { path: xdgPath, stat: xdgStat };
  const legacyPath = import_node_path2.join(import_node_os2.homedir(), ".config", CONFIG_NAME, "config.json");
  const legacyStat = legacyPath === xdgPath ? undefined : statFile(legacyPath);
  return legacyStat ? { path: legacyPath, stat: legacyStat } : undefined;
}
function parseConfigFile(path) {
  let text;
  try {
    text = import_node_fs3.readFileSync(path, "utf-8");
  } catch (err) {
    warnOnce(`rpiv-todo: cannot read config ${path}, using defaults \u2014 ${err.message}`);
    return {};
  }
  try {
    const parsed = JSON.parse(text);
    if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed))
      return {};
    return parsed;
  } catch (err) {
    warnOnce(`rpiv-todo: invalid JSON at ${path}, using defaults \u2014 ${err.message}`);
    return {};
  }
}
function readConfig() {
  const found = locateConfig();
  if (!found) {
    cached = undefined;
    return {};
  }
  const { path, stat } = found;
  if (cached && cached.path === path && cached.mtimeMs === stat.mtimeMs && cached.ctimeMs === stat.ctimeMs && cached.size === stat.size && cached.ino === stat.ino) {
    return cached.config;
  }
  const config = parseConfigFile(path);
  cached = { path, mtimeMs: stat.mtimeMs, ctimeMs: stat.ctimeMs, size: stat.size, ino: stat.ino, config };
  return config;
}
function loadConfig() {
  return { ...readConfig() };
}
function getMaxWidgetLines() {
  const config = readConfig();
  const lines = config.maxWidgetLines;
  if (typeof lines !== "number" || lines < 3)
    return DEFAULT_MAX_WIDGET_LINES;
  return lines;
}
function isStaleReminderEnabled() {
  return readConfig().staleReminder !== false;
}
function isValidCollapseKeySpec(spec) {
  if (!spec)
    return false;
  if (spec.startsWith("+") || spec.endsWith("+") || spec.includes("++"))
    return false;
  const parts = spec.split("+");
  const base = parts[parts.length - 1] ?? "";
  const modifiers = parts.slice(0, -1);
  if (modifiers.length !== new Set(modifiers).size)
    return false;
  if (!modifiers.every((m) => MODIFIERS.has(m)))
    return false;
  return base.length === 1 ? /[a-z0-9_\-!@#$%^&*()|~`'":;,./<>?[\]{}=\\]/.test(base) : SPECIAL_KEYS.has(base);
}
function resolveCollapseKey() {
  const config = readConfig();
  const raw = typeof config.collapseKey === "string" ? config.collapseKey.trim().toLowerCase() : undefined;
  if (raw === undefined || raw === "")
    return DEFAULT_COLLAPSE_KEY;
  if (raw === COLLAPSE_KEY_OFF)
    return COLLAPSE_KEY_OFF;
  return isValidCollapseKeySpec(raw) ? raw : DEFAULT_COLLAPSE_KEY;
}
var import_node_fs3, import_node_os2, import_node_path2, DEFAULT_MAX_WIDGET_LINES = 12, DEFAULT_COLLAPSE_KEY = "ctrl+shift+t", COLLAPSE_KEY_OFF = "off", CONFIG_NAME = "rpiv-todo", warningSink, warnedMessages, MAX_WARNED_MESSAGES = 64, cached, SPECIAL_KEYS, MODIFIERS;
var init_config2 = __esm(() => {
  init_rpiv_config();
  import_node_fs3 = require("fs");
  import_node_os2 = require("os");
  import_node_path2 = require("path");
  warnedMessages = new Set;
  SPECIAL_KEYS = new Set([
    "escape",
    "esc",
    "enter",
    "return",
    "tab",
    "space",
    "backspace",
    "delete",
    "insert",
    "clear",
    "home",
    "end",
    "pageup",
    "pagedown",
    "up",
    "down",
    "left",
    "right",
    ...Array.from({ length: 12 }, (_, i) => `f${i + 1}`)
  ]);
  MODIFIERS = new Set(["ctrl", "shift", "alt", "super"]);
});

// state/i18n-bridge.ts
function formatStatusLabel(status) {
  switch (status) {
    case "pending":
      return t("status.pending", STATUS_LABEL_PENDING);
    case "in_progress":
      return t("status.in_progress", STATUS_LABEL_IN_PROGRESS);
    case "completed":
      return t("status.completed", STATUS_LABEL_COMPLETED);
    case "deleted":
      return t("status.deleted", STATUS_LABEL_DELETED);
  }
}
var I18N_NAMESPACE = "@juicesharp/rpiv-todo", t, STATUS_LABEL_PENDING = "pending", STATUS_LABEL_IN_PROGRESS = "in progress", STATUS_LABEL_COMPLETED = "completed", STATUS_LABEL_DELETED = "deleted";
var init_i18n_bridge = __esm(() => {
  init_i18n();
  t = scope(I18N_NAMESPACE);
});

// state/state.ts
var EMPTY_STATE;
var init_state = __esm(() => {
  EMPTY_STATE = { tasks: [], nextId: 1 };
});

// state/store.ts
function sid(ctx) {
  return ctx.sessionManager.getSessionId() ?? "";
}
function freshState() {
  return { tasks: [...EMPTY_STATE.tasks], nextId: EMPTY_STATE.nextId };
}
function slotFor(sessionId) {
  return sessions.get(sessionId) ?? freshState();
}
function getState(sessionId) {
  return slotFor(sessionId);
}
function replaceState(sessionId, next) {
  sessions.set(sessionId, next);
}
function commitState(sessionId, next) {
  sessions.set(sessionId, next);
}
function evictSession(sessionId) {
  sessions.delete(sessionId);
}
function getRenderState() {
  return slotFor(activeRenderSession);
}
function setActiveRenderSession(sessionId) {
  activeRenderSession = sessionId;
}
function getActiveRenderSession() {
  return activeRenderSession;
}
function clearActiveRenderSession() {
  activeRenderSession = "";
}
var sessions, activeRenderSession = "";
var init_store = __esm(() => {
  init_state();
  sessions = new Map;
});

// state/selectors.ts
function selectVisibleTasks(state) {
  return state.tasks.filter((t) => t.status !== "deleted");
}
function selectTasksByStatus(state) {
  const visible = selectVisibleTasks(state);
  return {
    pending: visible.filter((t) => t.status === "pending"),
    inProgress: visible.filter((t) => t.status === "in_progress"),
    completed: visible.filter((t) => t.status === "completed")
  };
}
function selectTodoCounts(state) {
  const groups = selectTasksByStatus(state);
  return {
    total: groups.pending.length + groups.inProgress.length + groups.completed.length,
    pending: groups.pending.length,
    inProgress: groups.inProgress.length,
    completed: groups.completed.length
  };
}
function selectShowTaskIds(state) {
  return selectVisibleTasks(state).some((t) => t.blockedBy && t.blockedBy.length > 0);
}
function selectTaskSubjectById(state, id) {
  return state.tasks.find((t) => t.id === id)?.subject;
}
function selectOverlayLayout(state, budget) {
  const all = selectVisibleTasks(state);
  if (all.length <= budget) {
    return { visible: all, hiddenCompleted: 0, truncatedTail: 0 };
  }
  const innerBudget = budget - 1;
  const nonCompleted = all.filter((t) => t.status !== "completed");
  const totalCompleted = all.length - nonCompleted.length;
  if (nonCompleted.length <= innerBudget) {
    const kept = new Set(nonCompleted);
    for (const t of all) {
      if (kept.size >= innerBudget)
        break;
      if (t.status === "completed")
        kept.add(t);
    }
    const visible = all.filter((t) => kept.has(t));
    const shownCompleted = visible.filter((t) => t.status === "completed").length;
    return { visible, hiddenCompleted: totalCompleted - shownCompleted, truncatedTail: 0 };
  }
  const visible = nonCompleted.slice(0, innerBudget);
  const truncatedTail = nonCompleted.length - innerBudget;
  return { visible, hiddenCompleted: totalCompleted, truncatedTail };
}
function selectHasActive(state) {
  return selectVisibleTasks(state).some((t) => t.status === "in_progress" || t.status === "pending");
}
var ACTIVE_STATUSES;
var init_selectors = __esm(() => {
  ACTIVE_STATUSES = new Set(["pending", "in_progress"]);
});

// tool/sanitize.ts
function sanitizeTerminalText(value) {
  return value.replace(/(?:\u001b\[|\u009b)[0-?]*[ -/]*[@-~]/g, "").replace(/(?:\u001b\]|\u009d)[^\u0007\u009c\u001b]*(?:\u0007|\u009c|\u001b\\)?/g, "").replace(/\u001b./g, "").replace(/[\u2028\u2029]/g, " ").replace(/[\u0000-\u001f\u007f-\u009f]/g, (character) => character === `
` || character === "\r" || character === "\t" ? " " : "").replace(/[\u200e\u200f\u202a-\u202e\u2066-\u2069]/g, "");
}

// pi-host:@earendil-works/pi-ai
var require_pi_ai = __commonJS(function(exports2, module2) {
  module2.exports = globalThis[Symbol.for("opensec-pi-todo@2.13.2:host-modules")]("@earendil-works/pi-ai");
});

// pi-host:@earendil-works/pi-tui
var require_pi_tui = __commonJS(function(exports2, module2) {
  module2.exports = globalThis[Symbol.for("opensec-pi-todo@2.13.2:host-modules")]("@earendil-works/pi-tui");
});

// view/format.ts
function overlayStatusGlyph(status, theme) {
  switch (status) {
    case "pending":
      return theme.fg("dim", "\u25CB");
    case "in_progress":
      return theme.fg("warning", "\u25D0");
    case "completed":
      return theme.fg("success", "\u2713");
    case "deleted":
      return theme.fg("error", "\u2717");
  }
}
function formatOverlayTaskLine(t, theme, showId) {
  const glyph = overlayStatusGlyph(t.status, theme);
  const subjectColor = t.status === "in_progress" ? "accent" : t.status === "completed" || t.status === "deleted" ? "muted" : "text";
  let subject = theme.fg(subjectColor, sanitizeTerminalText(t.subject));
  if (t.status === "completed" || t.status === "deleted") {
    subject = theme.strikethrough(subject);
  }
  let line = `${glyph}`;
  if (showId)
    line += ` ${theme.fg("dim", `#${t.id}`)}`;
  line += ` ${subject}`;
  if (t.status === "in_progress" && t.activeForm) {
    line += ` ${theme.fg("muted", `(${sanitizeTerminalText(t.activeForm)})`)}`;
  }
  if (t.blockedBy && t.blockedBy.length > 0) {
    line += ` ${theme.fg("muted", `\u26D3 ${t.blockedBy.map((id) => `#${id}`).join(",")}`)}`;
  }
  return line;
}
function formatCommandTaskLine(t, glyph) {
  const form = t.status === "in_progress" && t.activeForm ? ` (${sanitizeTerminalText(t.activeForm)})` : "";
  const block = t.blockedBy?.length ? `    \u26D3 ${t.blockedBy.map((id) => `#${id}`).join(",")}` : "";
  return `  ${glyph} #${t.id} ${sanitizeTerminalText(t.subject)}${form}${block}`;
}
function renderTodoCall(args, theme, state) {
  const glyph = ACTION_GLYPH[args.action] ?? args.action;
  let text = theme.fg("toolTitle", theme.bold("todo ")) + theme.fg("muted", glyph);
  if (args.action === "create" && args.subject) {
    text += ` ${theme.fg("dim", sanitizeTerminalText(args.subject))}`;
  } else if ((args.action === "update" || args.action === "get" || args.action === "delete") && args.id !== undefined) {
    const subject = selectTaskSubjectById(state, args.id);
    text += ` ${theme.fg("accent", subject ? sanitizeTerminalText(subject) : `#${args.id}`)}`;
  } else if (args.action === "list" && args.status) {
    text += ` ${theme.fg("muted", formatStatusLabel(args.status))}`;
  }
  return new import_pi_tui.Text(text, 0, 0);
}
function renderTodoResult(result, theme) {
  const details = result.details;
  let status;
  if (details) {
    const params = details.params;
    switch (details.action) {
      case "create":
        status = details.tasks[details.tasks.length - 1]?.status;
        break;
      case "update":
        status = params.status ?? details.tasks.find((t) => t.id === params.id)?.status;
        break;
      case "delete":
        status = details.tasks.find((t) => t.id === params.id)?.status;
        break;
      case "list":
      case "get":
      case "clear":
        break;
    }
  }
  if (status) {
    return new import_pi_tui.Text(theme.fg(STATUS_COLOR[status], `${STATUS_GLYPH[status]} ${formatStatusLabel(status)}`), 0, 0);
  }
  return new import_pi_tui.Text(theme.fg("success", "\u2713"), 0, 0);
}
var import_pi_tui, STATUS_GLYPH, STATUS_COLOR, ACTION_GLYPH;
var init_format = __esm(() => {
  init_i18n_bridge();
  init_selectors();
  import_pi_tui = __toESM(require_pi_tui(), 1);
  STATUS_GLYPH = {
    pending: "\u25CB",
    in_progress: "\u25D0",
    completed: "\u25CF",
    deleted: "\u2298"
  };
  STATUS_COLOR = {
    pending: "dim",
    in_progress: "warning",
    completed: "success",
    deleted: "muted"
  };
  ACTION_GLYPH = {
    create: "+",
    update: "\u2192",
    delete: "\xD7",
    get: "\u203A",
    list: "\u2630",
    clear: "\u2205"
  };
});

// todo-overlay.ts
var exports_todo_overlay = {};
__export(exports_todo_overlay, {
  TodoOverlay: () => TodoOverlay
});

class TodoOverlay {
  uiCtx;
  widgetRegistered = false;
  tui;
  hiddenCompletedTaskIds = new Set;
  lastNextId;
  collapsed = false;
  setUICtx(ctx) {
    if (ctx !== this.uiCtx) {
      this.uiCtx = ctx;
      this.widgetRegistered = false;
      this.tui = undefined;
    }
  }
  update() {
    if (!this.uiCtx)
      return;
    const snapshot = this.getSnapshot();
    const visible = this.selectOverlayTasks(snapshot);
    if (visible.length === 0) {
      if (this.widgetRegistered) {
        this.uiCtx.setWidget(WIDGET_KEY, undefined);
        this.widgetRegistered = false;
        this.tui = undefined;
      }
      return;
    }
    if (!this.widgetRegistered) {
      this.uiCtx.setWidget(WIDGET_KEY, (tui, factoryTheme) => {
        this.tui = tui;
        return {
          render: (width) => this.renderWidget(this.uiCtx?.theme ?? factoryTheme, width),
          invalidate: () => {}
        };
      }, { placement: "aboveEditor" });
      this.widgetRegistered = true;
    } else {
      this.tui?.requestRender();
    }
  }
  resetCompletedDisplayState() {
    this.hiddenCompletedTaskIds.clear();
    this.lastNextId = undefined;
  }
  hideCompletedTasksFromPreviousTurn() {
    this.hideAllCompleted();
  }
  hideFinishedList() {
    const tasks = this.getSnapshot().tasks.filter((task) => task.status !== "deleted");
    if (tasks.length === 0 || tasks.some((task) => task.status !== "completed"))
      return;
    this.hideAllCompleted();
  }
  hideAllCompleted() {
    let changed = false;
    for (const task of this.getSnapshot().tasks) {
      if (task.status === "completed" && !this.hiddenCompletedTaskIds.has(task.id)) {
        this.hiddenCompletedTaskIds.add(task.id);
        changed = true;
      }
    }
    if (changed)
      this.update();
  }
  toggleCollapse() {
    this.collapsed = !this.collapsed;
    this.tui?.requestRender(true);
  }
  isRegistered() {
    return this.widgetRegistered;
  }
  getSnapshot() {
    const state = getRenderState();
    if (this.lastNextId !== undefined && state.nextId < this.lastNextId) {
      this.resetCompletedDisplayState();
    }
    this.lastNextId = state.nextId;
    const completedTaskIds = new Set(state.tasks.filter((task) => task.status === "completed").map((task) => task.id));
    for (const taskId of this.hiddenCompletedTaskIds) {
      if (!completedTaskIds.has(taskId))
        this.hiddenCompletedTaskIds.delete(taskId);
    }
    return { tasks: [...state.tasks], nextId: state.nextId };
  }
  selectOverlayTasks(snapshot) {
    return snapshot.tasks.filter((task) => task.status !== "deleted" && !this.shouldHideCompletedTask(task));
  }
  shouldHideCompletedTask(task) {
    return task.status === "completed" && this.hiddenCompletedTaskIds.has(task.id);
  }
  renderWidget(theme, width) {
    const snapshot = this.getSnapshot();
    const overlayTasks = this.selectOverlayTasks(snapshot);
    if (overlayTasks.length === 0)
      return [];
    const overlayState = { tasks: overlayTasks, nextId: snapshot.nextId };
    const truncate = (line) => import_pi_tui2.truncateToWidth(line, width, "\u2026");
    const counts = selectTodoCounts(overlayState);
    const hasActive = selectHasActive(overlayState);
    const showIds = selectShowTaskIds(overlayState);
    const headingColor = hasActive ? "accent" : "dim";
    const headingIcon = hasActive ? "\u25CF" : "\u25CB";
    const headingText = `${t("overlay.heading", OVERLAY_HEADING)} (${counts.completed}/${counts.total})`;
    const heading = truncate(`${theme.fg(headingColor, headingIcon)} ${theme.fg(headingColor, headingText)}`);
    if (this.collapsed) {
      const key = resolveCollapseKey();
      const hint = key === COLLAPSE_KEY_OFF ? t("overlay.collapsed", OVERLAY_COLLAPSED) : t("overlay.expandHint", OVERLAY_EXPAND_HINT).replace("{key}", key);
      return this.withTrailingSpacer([heading, truncate(`${theme.fg("dim", "\u2514\u2500")} ${theme.fg("dim", hint)}`)]);
    }
    const lines = [heading];
    const bodyBudget = this.uiCtx?.getToolsExpanded?.() === true ? overlayTasks.length : getMaxWidgetLines() - 1;
    const layout = selectOverlayLayout(overlayState, bodyBudget);
    for (const task of layout.visible) {
      lines.push(truncate(`${theme.fg("dim", "\u251C\u2500")} ${formatOverlayTaskLine(task, theme, showIds)}`));
    }
    if (layout.hiddenCompleted === 0 && layout.truncatedTail === 0) {
      const last = lines.length - 1;
      lines[last] = lines[last].replace("\u251C\u2500", "\u2514\u2500");
      return this.withTrailingSpacer(lines);
    }
    const totalHidden = layout.hiddenCompleted + layout.truncatedTail;
    const overflowParts = [];
    if (layout.hiddenCompleted > 0)
      overflowParts.push(`${layout.hiddenCompleted} ${formatStatusLabel("completed")}`);
    if (layout.truncatedTail > 0)
      overflowParts.push(`${layout.truncatedTail} ${formatStatusLabel("pending")}`);
    const more = t("overlay.more", OVERLAY_MORE);
    const summary = overflowParts.length > 0 ? `+${totalHidden} ${more} (${overflowParts.join(", ")})` : `+${totalHidden} ${more}`;
    lines.push(truncate(`${theme.fg("dim", "\u2514\u2500")} ${theme.fg("dim", summary)}`));
    return this.withTrailingSpacer(lines);
  }
  withTrailingSpacer(lines) {
    if (lines.length === 0)
      return lines;
    lines.push("");
    return lines;
  }
  dispose() {
    if (this.uiCtx)
      this.uiCtx.setWidget(WIDGET_KEY, undefined);
    this.widgetRegistered = false;
    this.tui = undefined;
    this.uiCtx = undefined;
    this.collapsed = false;
    this.resetCompletedDisplayState();
  }
}
var import_pi_tui2, WIDGET_KEY = "rpiv-todos", OVERLAY_HEADING = "Todos", OVERLAY_MORE = "more", OVERLAY_EXPAND_HINT = "{key} to expand", OVERLAY_COLLAPSED = "collapsed";
var init_todo_overlay = __esm(() => {
  init_config2();
  init_i18n_bridge();
  init_selectors();
  init_store();
  init_format();
  import_pi_tui2 = __toESM(require_pi_tui(), 1);
});

// index.ts
var exports_rpiv_todo = {};
__export(exports_rpiv_todo, {
  PREWARM_DELAY_MS: () => PREWARM_DELAY_MS,
  default: () => rpiv_todo_default,
  isStaleOverlayModuleError: () => isStaleOverlayModuleError,
  makeTodoOverlayLoader: () => makeTodoOverlayLoader,
  registerLocales: () => registerLocales
});
module.exports = __toCommonJS(exports_rpiv_todo);

// node_modules/@juicesharp/rpiv-i18n/loader.ts
init_i18n();
var import_node_fs2 = require("fs");
var import_node_url = require("url");
function registerLocalesFromDir(namespace, packageUrl, options) {
  const label = options?.label ?? namespace;
  const byLocale = {};
  for (const { code } of SUPPORTED_LOCALES) {
    byLocale[code] = loadOneLocale(packageUrl, code, label);
  }
  registerStrings(namespace, byLocale);
}
function loadOneLocale(packageUrl, code, label) {
  try {
    const filePath = import_node_url.fileURLToPath(new URL(`./locales/${code}.json`, packageUrl));
    return JSON.parse(import_node_fs2.readFileSync(filePath, "utf-8"));
  } catch (err) {
    console.warn(`${label}: failed to load locales/${code}.json \u2014 falling back to English (${err.message})`);
    return {};
  }
}

// index.ts
init_config2();

// reminder.ts
var ACTIVE_REMINDER_TURNS = 3;
var PENDING_REMINDER_TURNS = 6;
var REMINDER_MAX_TASKS = 10;
function openTasks(tasks) {
  return tasks.filter((task) => task.status === "in_progress" || task.status === "pending");
}
function clean(value) {
  return value.replace(/[\r\n]+/g, " ").replace(/<\/?system-reminder>/gi, "").trim();
}
function buildReminder(tasks) {
  const open = openTasks(tasks).sort((a, b) => Number(b.status === "in_progress") - Number(a.status === "in_progress") || a.id - b.id);
  const lines = open.slice(0, REMINDER_MAX_TASKS).map((task) => `- #${task.id} [${task.status}] ${clean(task.subject)}`);
  if (open.length > REMINDER_MAX_TASKS)
    lines.push(`- \u2026 and ${open.length - REMINDER_MAX_TASKS} more`);
  return [
    "<system-reminder>",
    "The todo list still has open tasks that have not been updated for a while:",
    ...lines,
    "If any of them are done, mark them completed with the todo tool now. If any are no longer needed, delete them. Otherwise carry on with them. Do not mention this reminder to the user.",
    "</system-reminder>"
  ].join(`
`);
}

class ReminderCadence {
  sessions = new Map;
  cadence(sessionId) {
    let cadence = this.sessions.get(sessionId);
    if (!cadence) {
      cadence = { turn: 0, lastTodoTurn: 0, reminded: false, due: false };
      this.sessions.set(sessionId, cadence);
    }
    return cadence;
  }
  onTurnStart(sessionId) {
    this.cadence(sessionId).turn++;
  }
  onTodoUsed(sessionId) {
    const cadence = this.cadence(sessionId);
    cadence.lastTodoTurn = cadence.turn;
    cadence.reminded = false;
    cadence.due = false;
  }
  onRunSettled(sessionId, tasks) {
    const cadence = this.cadence(sessionId);
    if (!cadence.reminded && tasks.some((task) => task.status === "in_progress"))
      cadence.due = true;
  }
  take(sessionId, tasks) {
    const cadence = this.cadence(sessionId);
    if (cadence.reminded)
      return;
    const open = openTasks(tasks);
    if (open.length === 0) {
      cadence.due = false;
      return;
    }
    const interval = open.some((task) => task.status === "in_progress") ? ACTIVE_REMINDER_TURNS : PENDING_REMINDER_TURNS;
    if (!cadence.due && cadence.turn - cadence.lastTodoTurn < interval)
      return;
    cadence.reminded = true;
    cadence.due = false;
    return buildReminder(tasks);
  }
  evict(sessionId) {
    this.sessions.delete(sessionId);
  }
}

// index.ts
init_i18n_bridge();

// state/replay.ts
init_state();
function isTaskDetails(value) {
  if (!value || typeof value !== "object")
    return false;
  const v = value;
  return Array.isArray(v.tasks) && typeof v.nextId === "number";
}
function replayFromBranch(ctx) {
  let result = { tasks: [...EMPTY_STATE.tasks], nextId: EMPTY_STATE.nextId };
  for (const entry of ctx.sessionManager.getBranch()) {
    const e = entry;
    if (e.type !== "message")
      continue;
    const msg = e.message;
    if (msg?.role !== "toolResult" || msg.toolName !== "todo")
      continue;
    if (!isTaskDetails(msg.details))
      continue;
    result = {
      tasks: msg.details.tasks.map((t) => ({ ...t })),
      nextId: msg.details.nextId
    };
  }
  return result;
}

// index.ts
init_store();

// todo.ts
init_config2();
init_i18n_bridge();
init_selectors();

// state/invariants.ts
var VALID_TRANSITIONS = {
  pending: new Set(["in_progress", "completed", "deleted"]),
  in_progress: new Set(["pending", "completed", "deleted"]),
  completed: new Set(["deleted"]),
  deleted: new Set
};
function isTransitionValid(from, to) {
  if (from === to)
    return true;
  return VALID_TRANSITIONS[from].has(to);
}

// state/task-graph.ts
function detectCycle(taskList, taskId, newBlockedBy) {
  const edges = new Map;
  for (const t of taskList) {
    if (t.id === taskId) {
      const merged = new Set([...t.blockedBy ?? [], ...newBlockedBy]);
      edges.set(t.id, [...merged]);
    } else {
      edges.set(t.id, t.blockedBy ? [...t.blockedBy] : []);
    }
  }
  const visiting = new Set;
  const visited = new Set;
  const hasCycleFrom = (node) => {
    if (visiting.has(node))
      return true;
    if (visited.has(node))
      return false;
    visiting.add(node);
    for (const nb of edges.get(node) ?? []) {
      if (hasCycleFrom(nb))
        return true;
    }
    visiting.delete(node);
    visited.add(node);
    return false;
  };
  for (const node of edges.keys()) {
    if (hasCycleFrom(node))
      return true;
  }
  return false;
}
function deriveBlocks(taskList) {
  const blocks = new Map;
  for (const t of taskList) {
    for (const dep of t.blockedBy ?? []) {
      const arr = blocks.get(dep) ?? [];
      arr.push(t.id);
      blocks.set(dep, arr);
    }
  }
  return blocks;
}

// state/state-reducer.ts
function errorResult(state, message) {
  return { state, op: { kind: "error", message } };
}
function sameNumberList(a, b) {
  const x = a ?? [];
  const y = b ?? [];
  return x.length === y.length && x.every((v, i) => v === y[i]);
}
function sameRecord(a, b) {
  return JSON.stringify(a ?? null) === JSON.stringify(b ?? null);
}
function taskChanged(before, after) {
  return before.subject !== after.subject || before.status !== after.status || before.description !== after.description || before.activeForm !== after.activeForm || before.owner !== after.owner || !sameNumberList(before.blockedBy, after.blockedBy) || !sameRecord(before.metadata, after.metadata);
}
function applyTaskMutation(state, action, params) {
  switch (action) {
    case "create": {
      if (!params.subject?.trim()) {
        return errorResult(state, "subject required for create");
      }
      if (params.blockedBy?.length) {
        for (const dep of params.blockedBy) {
          const depTask = state.tasks.find((t) => t.id === dep);
          if (!depTask)
            return errorResult(state, `blockedBy: #${dep} not found`);
          if (depTask.status === "deleted")
            return errorResult(state, `blockedBy: #${dep} is deleted`);
        }
      }
      const newTask = {
        id: state.nextId,
        subject: params.subject,
        status: "pending"
      };
      if (params.description)
        newTask.description = params.description;
      if (params.activeForm)
        newTask.activeForm = params.activeForm;
      if (params.blockedBy?.length)
        newTask.blockedBy = [...params.blockedBy];
      if (params.owner)
        newTask.owner = params.owner;
      if (params.metadata)
        newTask.metadata = { ...params.metadata };
      const newTasks = [...state.tasks, newTask];
      return {
        state: { tasks: newTasks, nextId: state.nextId + 1 },
        op: { kind: "create", taskId: newTask.id }
      };
    }
    case "update": {
      if (params.id === undefined)
        return errorResult(state, "id required for update");
      const idx = state.tasks.findIndex((t) => t.id === params.id);
      if (idx === -1)
        return errorResult(state, `#${params.id} not found`);
      const current = state.tasks[idx];
      const hasMutation = params.subject !== undefined || params.description !== undefined || params.activeForm !== undefined || params.status !== undefined || params.owner !== undefined || params.metadata !== undefined || params.addBlockedBy && params.addBlockedBy.length > 0 || params.removeBlockedBy && params.removeBlockedBy.length > 0;
      if (!hasMutation)
        return errorResult(state, "update requires at least one mutable field: subject, description, activeForm, status, owner, metadata, addBlockedBy, or removeBlockedBy");
      let newStatus = current.status;
      if (params.status !== undefined) {
        if (!isTransitionValid(current.status, params.status)) {
          return errorResult(state, `illegal transition ${current.status} \u2192 ${params.status}`);
        }
        newStatus = params.status;
      }
      let newBlockedBy = current.blockedBy ? [...current.blockedBy] : [];
      if (params.removeBlockedBy?.length) {
        const toRemove = new Set(params.removeBlockedBy);
        newBlockedBy = newBlockedBy.filter((dep) => !toRemove.has(dep));
      }
      if (params.addBlockedBy?.length) {
        for (const dep of params.addBlockedBy) {
          if (dep === current.id)
            return errorResult(state, `cannot block #${current.id} on itself`);
          const depTask = state.tasks.find((t) => t.id === dep);
          if (!depTask)
            return errorResult(state, `addBlockedBy: #${dep} not found`);
          if (depTask.status === "deleted")
            return errorResult(state, `addBlockedBy: #${dep} is deleted`);
          if (!newBlockedBy.includes(dep))
            newBlockedBy.push(dep);
        }
        if (detectCycle(state.tasks, current.id, newBlockedBy)) {
          return errorResult(state, "addBlockedBy would create a cycle in the blockedBy graph");
        }
      }
      let newMetadata = current.metadata;
      if (params.metadata !== undefined) {
        const merged = { ...current.metadata ?? {} };
        for (const [k, v] of Object.entries(params.metadata)) {
          if (v === null)
            delete merged[k];
          else
            merged[k] = v;
        }
        newMetadata = Object.keys(merged).length ? merged : undefined;
      }
      const updated = { ...current, status: newStatus };
      if (params.subject !== undefined)
        updated.subject = params.subject;
      if (params.description !== undefined)
        updated.description = params.description;
      if (params.activeForm !== undefined)
        updated.activeForm = params.activeForm;
      if (params.owner !== undefined)
        updated.owner = params.owner;
      if (newBlockedBy.length)
        updated.blockedBy = newBlockedBy;
      else
        delete updated.blockedBy;
      if (newMetadata === undefined)
        delete updated.metadata;
      else
        updated.metadata = newMetadata;
      const newTasks = [...state.tasks];
      newTasks[idx] = updated;
      return {
        state: { tasks: newTasks, nextId: state.nextId },
        op: {
          kind: "update",
          id: updated.id,
          fromStatus: current.status,
          toStatus: newStatus,
          changed: taskChanged(current, updated)
        }
      };
    }
    case "list": {
      return {
        state,
        op: {
          kind: "list",
          includeDeleted: params.includeDeleted === true,
          ...params.status !== undefined ? { statusFilter: params.status } : {}
        }
      };
    }
    case "get": {
      if (params.id === undefined)
        return errorResult(state, "id required for get");
      const task = state.tasks.find((t) => t.id === params.id);
      if (!task)
        return errorResult(state, `#${params.id} not found`);
      return { state, op: { kind: "get", task } };
    }
    case "delete": {
      if (params.id === undefined)
        return errorResult(state, "id required for delete");
      const idx = state.tasks.findIndex((t) => t.id === params.id);
      if (idx === -1)
        return errorResult(state, `#${params.id} not found`);
      const current = state.tasks[idx];
      if (current.status === "deleted")
        return errorResult(state, `#${current.id} is already deleted`);
      const updated = { ...current, status: "deleted" };
      const newTasks = [...state.tasks];
      newTasks[idx] = updated;
      return {
        state: { tasks: newTasks, nextId: state.nextId },
        op: { kind: "delete", id: updated.id, subject: updated.subject }
      };
    }
    case "clear": {
      const count = state.tasks.length;
      return {
        state: { tasks: [], nextId: 1 },
        op: { kind: "clear", count }
      };
    }
  }
}

// todo.ts
init_store();

// tool/response-envelope.ts
function formatListLine(t) {
  const block = t.blockedBy?.length ? ` \u26D3 ${t.blockedBy.map((id) => `#${id}`).join(",")}` : "";
  const form = t.status === "in_progress" && t.activeForm ? ` (${sanitizeTerminalText(t.activeForm)})` : "";
  return `[${t.status}] #${t.id} ${sanitizeTerminalText(t.subject)}${form}${block}`;
}
function formatGetLines(task, state) {
  const blocks = deriveBlocks(state.tasks).get(task.id) ?? [];
  const lines = [`#${task.id} [${task.status}] ${sanitizeTerminalText(task.subject)}`];
  if (task.description)
    lines.push(`  description: ${sanitizeTerminalText(task.description)}`);
  if (task.activeForm)
    lines.push(`  activeForm: ${sanitizeTerminalText(task.activeForm)}`);
  if (task.blockedBy?.length) {
    lines.push(`  blockedBy: ${task.blockedBy.map((id) => `#${id}`).join(", ")}`);
  }
  if (blocks.length) {
    lines.push(`  blocks: ${blocks.map((id) => `#${id}`).join(", ")}`);
  }
  if (task.owner)
    lines.push(`  owner: ${sanitizeTerminalText(task.owner)}`);
  return lines.join(`
`);
}
function formatContent(op, state) {
  switch (op.kind) {
    case "create": {
      const t = state.tasks.find((x) => x.id === op.taskId);
      if (!t)
        return `Created #${op.taskId}`;
      return `Created #${t.id}: ${sanitizeTerminalText(t.subject)} (pending)`;
    }
    case "update": {
      if (!op.changed) {
        return `No change: #${op.id} already matches the requested values (status: ${op.toStatus})`;
      }
      const transition = op.fromStatus !== op.toStatus ? ` (${op.fromStatus} \u2192 ${op.toStatus})` : "";
      return `Updated #${op.id}${transition}`;
    }
    case "delete":
      return `Deleted #${op.id}: ${sanitizeTerminalText(op.subject)}`;
    case "clear":
      return `Cleared ${op.count} tasks`;
    case "list": {
      let view = state.tasks;
      if (!op.includeDeleted)
        view = view.filter((t) => t.status !== "deleted");
      if (op.statusFilter)
        view = view.filter((t) => t.status === op.statusFilter);
      return view.length === 0 ? "No tasks" : view.map(formatListLine).join(`
`);
    }
    case "get":
      return formatGetLines(op.task, state);
    case "error":
      return `Error: ${op.message}`;
  }
}
function buildToolResult(action, params, state, op) {
  const text = formatContent(op, state);
  const details = {
    action,
    params,
    tasks: state.tasks,
    nextId: state.nextId,
    ...op.kind === "error" ? { error: op.message } : {}
  };
  return { content: [{ type: "text", text }], details };
}

// tool/types.ts
var import_pi_ai = __toESM(require_pi_ai(), 1);
var import_typebox2 = __toESM(require_typebox(), 1);
var TOOL_NAME = "todo";
var TOOL_LABEL = "Todo";
var COMMAND_NAME = "todos";
var ERR_REQUIRES_INTERACTIVE = "/todos requires interactive mode";
var MSG_NO_TODOS = "No todos yet. Ask the agent to add some!";
var TodoParamsSchema = import_typebox2.Type.Object({
  action: import_pi_ai.StringEnum(["create", "update", "list", "get", "delete", "clear"]),
  subject: import_typebox2.Type.Optional(import_typebox2.Type.String({ description: "Task subject line (required for create)" })),
  description: import_typebox2.Type.Optional(import_typebox2.Type.String({ description: "Long-form task description" })),
  activeForm: import_typebox2.Type.Optional(import_typebox2.Type.String({
    description: "Present-continuous spinner label shown while status is in_progress (e.g. 'writing tests')"
  })),
  status: import_typebox2.Type.Optional(import_pi_ai.StringEnum(["pending", "in_progress", "completed", "deleted"], {
    description: "Set this task's status (update): one of pending, in_progress, completed, deleted. When action is list, filters returned tasks by this status."
  })),
  blockedBy: import_typebox2.Type.Optional(import_typebox2.Type.Array(import_typebox2.Type.Number(), {
    description: "Initial blockedBy ids (create only)"
  })),
  addBlockedBy: import_typebox2.Type.Optional(import_typebox2.Type.Array(import_typebox2.Type.Number(), {
    description: "Task ids to add to blockedBy (update only, additive merge)"
  })),
  removeBlockedBy: import_typebox2.Type.Optional(import_typebox2.Type.Array(import_typebox2.Type.Number(), {
    description: "Task ids to remove from blockedBy (update only, additive merge)"
  })),
  owner: import_typebox2.Type.Optional(import_typebox2.Type.String({ description: "Agent/owner assigned to this task" })),
  metadata: import_typebox2.Type.Optional(import_typebox2.Type.Record(import_typebox2.Type.String(), import_typebox2.Type.Unknown(), {
    description: "Arbitrary metadata; pass null value for a key to delete that key on update"
  })),
  id: import_typebox2.Type.Optional(import_typebox2.Type.Number({
    description: "Task id (required for update, get, delete)"
  })),
  includeDeleted: import_typebox2.Type.Optional(import_typebox2.Type.Boolean({
    description: "If true, list action returns deleted (tombstoned) tasks as well. Default: false."
  }))
});

// todo.ts
init_format();
init_store();
var SECTION_PENDING = "\u2500\u2500 Pending \u2500\u2500";
var SECTION_IN_PROGRESS = "\u2500\u2500 In Progress \u2500\u2500";
var SECTION_COMPLETED = "\u2500\u2500 Completed \u2500\u2500";
var DEFAULT_PROMPT_SNIPPET = "Manage a task list to track multi-step progress";
var DEFAULT_PROMPT_GUIDELINES = [
  "Use `todo` for complex work with 3+ steps, when the user gives you a list of tasks, or immediately after receiving new instructions to capture requirements. Skip it for single trivial tasks and purely conversational requests.",
  "When starting a task from the todo list, mark it in_progress BEFORE beginning work. Mark it completed IMMEDIATELY when done \u2014 never batch completions. Exactly one task in_progress at a time.",
  "Never mark a task completed if tests are failing, the implementation is partial, or you hit unresolved errors \u2014 keep it in_progress and create a new task for the blocker instead.",
  "Task status is a 4-state machine: pending \u2192 in_progress \u2192 completed, plus deleted as a tombstone. Pass activeForm (present-continuous label, e.g. 'researching existing tool') when marking in_progress.",
  `To change a task's status, call update with the task id and the target status, e.g. {"action":"update","id":3,"status":"completed"} or {"action":"update","id":3,"status":"in_progress","activeForm":"writing tests"}. status is the field that changes the task; an update without a mutable field (status or another) is rejected.`,
  "Use blockedBy to express dependencies (A is blocked by B). On create, pass blockedBy as the initial set. On update, use addBlockedBy / removeBlockedBy (additive merge \u2014 do not resend the full array). Cycles are rejected.",
  "list hides tombstoned (deleted) tasks by default; pass includeDeleted:true to see them. Pass status to filter by a single status.",
  "Subject must be short and imperative (e.g. 'Research existing tool'); description is for long-form detail. activeForm is a present-continuous label shown while in_progress."
];
function registerTodoTool(pi) {
  const guidance = validateGuidanceFields(loadConfig().guidance);
  pi.registerTool({
    name: TOOL_NAME,
    label: TOOL_LABEL,
    description: "Manage a task list for tracking multi-step progress. Actions: create (new task), update (change status/fields/dependencies), list (all tasks, optionally filtered by status), get (single task details), delete (tombstone), clear (reset all). Status: pending \u2192 in_progress \u2192 completed, plus deleted tombstone. Use this to plan and track multi-step work like research, design, and implementation.",
    promptSnippet: guidance.promptSnippet ?? DEFAULT_PROMPT_SNIPPET,
    promptGuidelines: guidance.promptGuidelines ?? DEFAULT_PROMPT_GUIDELINES,
    parameters: TodoParamsSchema,
    async execute(_toolCallId, params, _signal, _onUpdate, ctx) {
      const result = applyTaskMutation(getState(sid(ctx)), params.action, params);
      commitState(sid(ctx), result.state);
      return buildToolResult(params.action, params, result.state, result.op);
    },
    renderCall(args, theme, _context) {
      return renderTodoCall(args, theme, getRenderState());
    },
    renderResult(result, _opts, theme, _context) {
      return renderTodoResult(result, theme);
    }
  });
}
function registerTodosCommand(pi) {
  pi.registerCommand(COMMAND_NAME, {
    description: "Show all todos on the current branch, grouped by status",
    handler: async (_args, ctx) => {
      if (!ctx.hasUI) {
        ctx.ui.notify(t("command.requires_interactive", ERR_REQUIRES_INTERACTIVE), "error");
        return;
      }
      const state = getState(sid(ctx));
      const visible = selectVisibleTasks(state);
      if (visible.length === 0) {
        ctx.ui.notify(t("command.no_todos", MSG_NO_TODOS), "info");
        return;
      }
      const groups = selectTasksByStatus(state);
      const counts = selectTodoCounts(state);
      const header = [];
      if (counts.completed > 0)
        header.push(`${counts.completed}/${counts.total} ${formatStatusLabel("completed")}`);
      if (counts.inProgress > 0)
        header.push(`${counts.inProgress} ${formatStatusLabel("in_progress")}`);
      if (counts.pending > 0)
        header.push(`${counts.pending} ${formatStatusLabel("pending")}`);
      const lines = [header.join(" \xB7 ")];
      if (groups.pending.length > 0) {
        lines.push(t("command.section.pending", SECTION_PENDING));
        for (const task of groups.pending)
          lines.push(formatCommandTaskLine(task, "\u25CB"));
      }
      if (groups.inProgress.length > 0) {
        lines.push(t("command.section.in_progress", SECTION_IN_PROGRESS));
        for (const task of groups.inProgress)
          lines.push(formatCommandTaskLine(task, "\u25D0"));
      }
      if (groups.completed.length > 0) {
        lines.push(t("command.section.completed", SECTION_COMPLETED));
        for (const task of groups.completed)
          lines.push(formatCommandTaskLine(task, "\u2713"));
      }
      ctx.ui.notify(lines.join(`
`), "info");
    }
  });
}

// index.ts
var PREWARM_DELAY_MS = 2000;
var STALE_OVERLAY_MESSAGE = "Todo overlay module cache is stale; restart Pi";
function isStaleOverlayModuleError(e) {
  return String(e).includes(STALE_OVERLAY_MESSAGE);
}
function makeTodoOverlayLoader(importOverlay = () => Promise.resolve().then(() => (init_todo_overlay(), exports_todo_overlay))) {
  let memo;
  return async () => {
    memo ??= importOverlay();
    const current = memo;
    let mod;
    try {
      mod = await current;
    } catch (error) {
      if (memo === current)
        memo = undefined;
      throw error;
    }
    if (typeof mod.TodoOverlay !== "function") {
      const keys = JSON.stringify(Object.keys(mod));
      throw new Error(`${STALE_OVERLAY_MESSAGE} (resolved namespace keys: ${keys})`);
    }
    return mod;
  };
}
function registerLocales(packageUrl) {
  try {
    registerLocalesFromDir(I18N_NAMESPACE, packageUrl, { label: "rpiv-todo" });
  } catch {}
}
function isStaleCtxError(e) {
  return /stale after session replacement/.test(String(e));
}
function formatError(e) {
  return e instanceof Error ? e.message : String(e);
}
var MAX_WARNED_MESSAGES2 = 64;
function warnOnce2(seen, message, ui) {
  if (seen.has(message))
    return;
  if (seen.size >= MAX_WARNED_MESSAGES2)
    seen.clear();
  seen.add(message);
  if (ui) {
    try {
      ui.notify(message, "warning");
      return;
    } catch {}
  }
  console.warn(message);
}
function rpiv_todo_default(pi, importOverlay = () => Promise.resolve().then(() => (init_todo_overlay(), exports_todo_overlay))) {
  const warnedMessages = new Set;
  let todoOverlay;
  const loadTodoOverlay = makeTodoOverlayLoader(importOverlay);
  let uiCtx;
  let lifecycleGeneration = 0;
  const reminders = new ReminderCadence;
  function sidOf(ctx) {
    if (!ctx)
      return;
    try {
      if (!ctx.sessionManager)
        return;
      return sid(ctx);
    } catch (e) {
      if (!isStaleCtxError(e))
        throw e;
      return;
    }
  }
  async function updateTodoOverlay(resetCompletedDisplayState = false, generation = lifecycleGeneration) {
    const hasVisibleTasks = getRenderState().tasks.some((task) => task.status !== "deleted");
    if (!uiCtx || !todoOverlay && !hasVisibleTasks)
      return;
    const { TodoOverlay } = await loadTodoOverlay();
    if (generation !== lifecycleGeneration || !uiCtx)
      return;
    todoOverlay ??= new TodoOverlay;
    todoOverlay.setUICtx(uiCtx);
    if (resetCompletedDisplayState) {
      todoOverlay.resetCompletedDisplayState();
      todoOverlay.hideFinishedList();
    }
    todoOverlay.update();
  }
  registerTodoTool(pi);
  registerTodosCommand(pi);
  const collapseKey = resolveCollapseKey();
  if (collapseKey !== COLLAPSE_KEY_OFF) {
    pi.registerShortcut(collapseKey, {
      description: "Collapse or expand the todo overlay",
      handler: (ctx) => {
        if (!ctx.hasUI || !todoOverlay?.isRegistered())
          return;
        todoOverlay.toggleCollapse();
      }
    });
  }
  const replayAndRefresh = async (ctx, resetHidden) => {
    let isForeground = false;
    try {
      const id = sid(ctx);
      replaceState(id, replayFromBranch(ctx));
      isForeground = id === getActiveRenderSession();
    } catch (e) {
      if (!isStaleCtxError(e))
        throw e;
    }
    if (isForeground)
      await updateTodoOverlay(resetHidden);
  };
  pi.on("session_start", async (_event, ctx) => {
    let id;
    try {
      id = sid(ctx);
      replaceState(id, replayFromBranch(ctx));
    } catch (e) {
      if (!isStaleCtxError(e))
        throw e;
      return;
    }
    if (!ctx.hasUI)
      return;
    if (getActiveRenderSession() === "")
      setActiveRenderSession(id);
    if (id !== getActiveRenderSession())
      return;
    const generation = ++lifecycleGeneration;
    uiCtx = ctx.ui;
    const ui = ctx.ui;
    setConfigWarningSink((message) => {
      queueMicrotask(() => warnOnce2(warnedMessages, message, ui));
    });
    await updateTodoOverlay(true, generation);
  });
  pi.on("session_compact", async (_event, ctx) => {
    await replayAndRefresh(ctx, false);
  });
  pi.on("session_tree", async (_event, ctx) => {
    await replayAndRefresh(ctx, true);
  });
  pi.on("session_shutdown", async (_event, ctx) => {
    let s;
    try {
      s = sid(ctx);
    } catch (e) {
      if (!isStaleCtxError(e))
        throw e;
      s = "";
    }
    evictSession(s);
    reminders.evict(s);
    if (s === "" || s === getActiveRenderSession()) {
      lifecycleGeneration++;
      uiCtx = undefined;
      setConfigWarningSink(undefined);
      try {
        todoOverlay?.dispose();
      } finally {
        todoOverlay = undefined;
        clearActiveRenderSession();
      }
    }
  });
  pi.on("tool_execution_end", async (event, ctx) => {
    if (event.toolName !== TOOL_NAME)
      return;
    const id = sidOf(ctx);
    if (id !== undefined)
      reminders.onTodoUsed(id);
    if (event.isError)
      return;
    try {
      await updateTodoOverlay();
    } catch (e) {
      if (isStaleOverlayModuleError(e))
        throw e;
      let ui;
      try {
        ui = ctx?.hasUI ? ctx.ui : undefined;
      } catch {
        ui = undefined;
      }
      warnOnce2(warnedMessages, `[rpiv-todo] overlay refresh failed (will retry on next update): ${formatError(e)}`, ui);
    }
  });
  const prewarmTimer = setTimeout(() => void loadTodoOverlay().catch(() => {
    return;
  }), PREWARM_DELAY_MS);
  prewarmTimer.unref?.();
  pi.on("agent_start", async (_event, ctx) => {
    if (sidOf(ctx) !== getActiveRenderSession())
      return;
    todoOverlay?.hideCompletedTasksFromPreviousTurn();
  });
  const onRunEnded = async (_event, ctx) => {
    const id = sidOf(ctx);
    if (id === undefined)
      return;
    reminders.onRunSettled(id, getState(id).tasks);
    if (id === getActiveRenderSession())
      todoOverlay?.hideFinishedList();
  };
  pi.on("agent_end", onRunEnded);
  pi.on("agent_settled", onRunEnded);
  pi.on("turn_start", async (_event, ctx) => {
    const id = sidOf(ctx);
    if (id !== undefined)
      reminders.onTurnStart(id);
  });
  pi.on("context", async (event, ctx) => {
    if (!isStaleReminderEnabled())
      return;
    const id = sidOf(ctx);
    if (id === undefined)
      return;
    const text = reminders.take(id, getState(id).tasks);
    if (!text)
      return;
    return {
      messages: [...event.messages, { role: "user", content: [{ type: "text", text }], timestamp: Date.now() }]
    };
  });
}
})
