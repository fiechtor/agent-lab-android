# MCP servers (#13)

- One shared list. Only the owner adds, edits or deletes servers, by form or by pasting `mcpServers` JSON. Deleting one removes it and its grants from every profile.
- Streamable HTTP only. `https://` anywhere; `http://` only to private or VPN IP addresses, with a warning that the token is not encrypted by HTTP itself.
- Fixed headers only, no OAuth. Tokens are encrypted with the Android Keystore, passed as environment variables and referenced as `${VAR}` in the generated `mcp.json`.
- A profile picks servers and is granted tools one by one, Ask by default.
- The app fetches a server's tool list itself, when added and on refresh. New tools stay off.
- A selected server that is down: the session starts without its tools and says which.
- A profile with no server gets `--no-mcp`. With `--no-extensions`, MCP needs `-e builtin:mcp`. Use `direct` exposure.
- The app's own tool-list request needs cleartext enabled in the manifest; the address rule is then enforced in code.
- Planned server: Home Assistant (`/api/mcp/assist` with a long-lived token; not tried).
