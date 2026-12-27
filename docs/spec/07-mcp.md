# MCP servers (#13)

- One shared list. Only the owner adds, edits or deletes servers, by form or by pasting `mcpServers` JSON. Deleting one removes it and its grants from every profile.
- Streamable HTTP only. `https://` anywhere; `http://` only to private or VPN IP addresses, with a warning that the token is not encrypted by HTTP itself.
- One fixed header, `Authorization`, and no other; no OAuth. Any other header name is refused in the form and in pasted JSON, and a stored one is never sent. The engine follows redirects and drops only `Authorization` when a redirect leaves the origin (measured with Pi-Bolt 1.6.0, checked by the smoke test).
- Tokens are encrypted with the Android Keystore, passed as environment variables and referenced as `${VAR}` in the generated `mcp.json`. URLs with a query string are refused, since a URL is stored and shown in the clear.
- A profile picks servers and is granted tools one by one, Ask by default.
- The app fetches a server's tool list itself, when added and on refresh. New tools stay off.
- A selected server that is down: the session starts without its tools and says which.
- A profile with no server gets `--no-mcp`. With `--no-extensions`, MCP needs `-e builtin:mcp`. Use `direct` exposure.
- The app's own tool-list request needs cleartext enabled in the manifest; the address rule is then enforced in code.
- A server may also offer skills (MCP Skills extension). Fetching its tools lists them too; the app imports them as reviewed copies (see [skills](10-skills-extensions-builder.md)), and the engine never loads them from the server. Skills are asked for with protocol 2026-07-28 first, since ha-mcp offers them only there; tools keep the session handshake.
- Planned server: Home Assistant (`/api/mcp/assist` with a long-lived token; not tried).
