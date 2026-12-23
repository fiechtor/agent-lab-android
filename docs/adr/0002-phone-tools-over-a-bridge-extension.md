# Phone tools reach the engine through a bridge extension, not MCP

Phone tools run in the app's own process. A Pi extension registers each granted one and forwards calls to the app over the RPC pipe (`extension_ui_request`), so the app can check the grant and confirmation before running anything. We turned down a local HTTP MCP server in the app: any app on the phone could reach its port, so it would need tokens, and it would add Ktor and Netty to a hand-written build.

## Consequences

- A dialog channel is used as a tool channel. It was tried once on the phone with a read-only call (#14).
- External MCP servers configured by the owner still use Pi's own MCP client.
