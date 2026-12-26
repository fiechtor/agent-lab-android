// Agent Lab provider sign-in bridge, loaded ONLY by the short-lived tool-less login/refresh
// engine processes. It calls Pi's own oauth.login/oauth.refresh and talks to the app over
// the RPC extension-UI protocol. No credential is written to disk, logged or put in env/argv.
const ACTION = process.env.AGENT_LAB_AUTH_ACTION || "";
const PROVIDER = process.env.AGENT_LAB_PROVIDER || "";
const DEVICE_ID = process.env.AGENT_LAB_DEVICE_ID || "";
const AGENT_NAME = process.env.AGENT_LAB_AUTH_NAME || "Agent Lab";
const PROMPT_TAG = "agentlab-auth:prompt:v1";
const CREDENTIAL_TAG = "agentlab-auth:credential:v1";
const EVENT_PREFIX = "agentlab-auth:event:v1:";
const RESULT_PREFIX = "agentlab-auth:result:v1:";
const ERROR_PREFIX = "agentlab-auth:error:v1:";

function redactError(value) {
  let text;
  try { text = value && typeof value.message === "string" ? value.message : String(value == null ? "" : value); }
  catch (e) { text = "Sign in failed."; }
  text = text.replace(/(Bearer\s+)[A-Za-z0-9._~+/=-]{6,}/gi, "$1[redacted]");
  text = text.replace(/((?:access_token|refresh_token|id_token|access|refresh|client_secret|code_verifier|code|dpopKey|dpopNonce|key|secret)["']?\s*[:=]\s*["']?)([^"'\s,&}]+)/gi, "$1[redacted]");
  text = text.replace(/[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}/g, "[redacted]");
  text = text.replace(/[A-Za-z0-9_+/=-]{60,}/g, "[redacted]");
  text = text.replace(/[\u0000-\u001f\u007f]+/g, " ").trim();
  if (text.length > 240) text = text.slice(0, 240) + "…";
  return text || "Sign in failed.";
}

function rawErrorText(value) {
  let text;
  try { text = value && typeof value.message === "string" ? value.message : String(value == null ? "" : value); }
  catch (e) { text = ""; }
  let status = 0;
  try { status = Number(value && (value.status || value.statusCode)) || 0; } catch (e) { status = 0; }
  if (status > 0 && !new RegExp("\\b" + status + "\\b").test(text)) text = status + " " + text;
  return text;
}

function refreshErrorKind(value) {
  // Classify the raw error, before display redaction truncates it.
  const text = rawErrorText(value).toLowerCase();
  if (/(fetch failed|network|timed out|timeout|enotfound|econnrefused|econnreset|socket|tls|ssl|certificate|dns|offline|temporarily|too many requests|rate limit|\b403\b|\b404\b|\b408\b|\b409\b|\b425\b|\b429\b|\b5\d\d\b)/.test(text))
    return "retryable";
  if (/\b401\b/.test(text)) return "rejected";
  if (/(invalid_grant|invalid_token|token_revoked|access_denied|refresh_token_reused|invalid_client|unauthorized_client|sign in again)/.test(text))
    return "rejected";
  return "retryable";
}

function notifyMarked(ctx, prefix, value) {
  ctx.ui.notify(prefix + JSON.stringify(value), "info");
}

export default function (pi) {
  pi.on("session_start", async (_event, ctx) => {
    try {
      if (!PROVIDER) throw new Error("No provider selected.");
      const provider = ctx.modelRegistry.getProvider(PROVIDER);
      if (!provider || !provider.auth || !provider.auth.oauth)
        throw new Error("This provider does not support sign in.");
      const oauth = provider.auth.oauth;
      if (ACTION === "login") {
        const interaction = {
          signal: new AbortController().signal,
          prompt(prompt) {
            const payload = {
              type: prompt.type,
              message: prompt.message || "",
              placeholder: prompt.placeholder || "",
              options: Array.isArray(prompt.options)
                ? prompt.options.map((o) => ({ id: o.id, label: o.label, description: o.description || "" }))
                : [],
            };
            return new Promise((resolve, reject) => {
              let done = false;
              const onAbort = () => finish(reject, new Error("Login cancelled"));
              const finish = (fn, value) => {
                if (done) return;
                done = true;
                if (prompt.signal) prompt.signal.removeEventListener("abort", onAbort);
                fn(value);
              };
              if (prompt.signal) {
                if (prompt.signal.aborted) { onAbort(); return; }
                prompt.signal.addEventListener("abort", onAbort, { once: true });
              }
              ctx.ui.input(PROMPT_TAG, JSON.stringify(payload)).then(
                (answer) => {
                  if (typeof answer !== "string") finish(reject, new Error("Login cancelled"));
                  else finish(resolve, answer);
                },
                (error) => finish(reject, error)
              );
            });
          },
          notify(event) { notifyMarked(ctx, EVENT_PREFIX, event); },
        };
        const credential = await oauth.login(interaction, {
          getDeviceId: () => DEVICE_ID,
          agentName: AGENT_NAME,
        });
        notifyMarked(ctx, RESULT_PREFIX, credential);
      } else if (ACTION === "refresh") {
        const raw = await ctx.ui.input(CREDENTIAL_TAG, PROVIDER);
        if (typeof raw !== "string" || raw.length === 0) throw new Error("Sign in again");
        let credential;
        try { credential = JSON.parse(raw); }
        catch (e) { throw new Error("Sign in again"); }
        try {
          const refreshed = await oauth.refresh(credential, AbortSignal.timeout(90000));
          notifyMarked(ctx, RESULT_PREFIX, refreshed);
        } catch (e) {
          const kind = refreshErrorKind(e);
          notifyMarked(ctx, ERROR_PREFIX, { kind, message: kind === "rejected" ? "Sign in again" : redactError(e) });
        }
      } else {
        throw new Error("Unknown sign-in action.");
      }
    } catch (e) {
      const kind = ACTION === "refresh" ? refreshErrorKind(e) : "login";
      const message = ACTION === "refresh" && kind === "rejected" ? "Sign in again" : redactError(e);
      notifyMarked(ctx, ERROR_PREFIX, { kind, message });
    }
  });
}
