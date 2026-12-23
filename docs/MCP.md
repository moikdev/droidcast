# MCP servers

Connect remote HTTPS [Model Context Protocol](https://modelcontextprotocol.io) servers so AI chat can call their tools. Tracked in [#30](https://github.com/moikdev/droidcast/issues/30).

## What works

- **Off by default.** MCP has its own master switch under **Settings → AI → MCP servers**. When MCP or AI is off, no server is contacted, no tool is offered, and live sessions/grants are cleared.
- **Streamable HTTP transport (JSON-RPC 2.0).** Supports `initialize`, `notifications/initialized`, paginated `tools/list`, and `tools/call` with either JSON or SSE replies and `Mcp-Session-Id` tracking. Timeouts are 15 s (60 s for tool calls) with an 8 MiB reply limit.
- **Endpoint and credential isolation.** Reuses `AiEndpoint`'s HTTPS-only policy (plain HTTP only for `localhost`/`127.0.0.1` after explicit opt-in). Same-origin redirects (up to 3) are allowed; cross-origin redirects and redirects with userinfo are refused. Custom auth header values are encrypted under an Android Keystore AES-256-GCM key bound to `(serverId, url)`, so editing a server's URL never sends the old credential to the new address. Secrets are excluded from logs, errors, and backups (`mcp` preferences stay separate from `palette`).
- **Explicit per-server trust.** Defaults to **Ask each chat**. Calling a tool opens a three-way prompt: **Always allow**, **Allow this chat**, or **Don't allow** (Escape/dismiss refuses only that call and never persists). **Never allow** is set only in Settings.
- **Namespacing and `@handle` scoping.** Derived unique `@handle` slugs namespace wire tool names as `slug__tool` (sanitized to `[A-Za-z0-9_-]`, capped at 64 characters). Prefixing a message with `@handle ` scopes the turn to that server's tools; unknown `@handles` are sent verbatim.
- **Bounded turns, no raw tool history.** Round cap options: 10, 25 (default), 50, 100, or Unlimited. Per-result output is capped at 16 KiB, cumulative turn tool output at 64 KiB, and turn history at 128 KiB. Raw tool calls/results stay strictly inside the active turn and never enter saved chat history; failed or declined calls are returned as tool error content so the model can finish honestly. Droidcast advertises no client capabilities (sampling, elicitation, roots).
- **Both AI formats.** Wired for OpenAI-compatible `tools`/`tool_calls` and Anthropic `input_schema`/`tool_use`/`tool_result` (single user turn).

## Limits and unsupported features

- **No local-process (`stdio`) servers or desktop CLIs.** Android does not run arbitrary downloaded desktop helpers (`npx`, `uvx`, Codex, Claude CLI, OpenCode).
- **No browser OAuth / RFC 7591 dynamic registration yet.** Servers currently use an optional custom auth header/Bearer token entered by the user.
- **Live-turn tool rows only.** Inline tool-use rows display during the session, but are not persisted in `ai-chats.db` after restart.
- **Tested against mock HTTP servers only.** No live third-party MCP provider was contacted in automated tests.
