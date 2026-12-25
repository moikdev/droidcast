# MCP servers

Connect remote HTTPS [Model Context Protocol](https://modelcontextprotocol.io) servers so AI chat can call their tools. Tracked in [#30](https://github.com/moikdev/droidcast/issues/30).

## What works

- **Off by default.** MCP has its own master switch under **Settings → AI → MCP servers**. When MCP or AI is off, AI chat contacts no server and offers no tool, and live sessions/grants are cleared. **Test** and **Test connection** always contact the server you test.
- **What is sent, and when.** With MCP on, pressing **Send** asks each enabled server for its tools (only one with `@handle`). The list is then reused until the app restarts, the server fails, or you edit the server or turn it off. The AI provider gets the tool names, descriptions and schemas. A tool gets the arguments the model writes, and its result goes to the AI provider. An empty chat says so before you send.
- **Streamable HTTP transport (JSON-RPC 2.0).** Supports `initialize`, `notifications/initialized`, paginated `tools/list`, and `tools/call` with either JSON or SSE replies. Droidcast offers version `2025-11-25` and also accepts `2025-06-18` and `2025-03-26`, then sends the agreed version and `Mcp-Session-Id` with each request. A session that the server has ended is replaced once, and the request is sent again.
- **Time and size limits.** A reply must be complete within about 15 s (60 s for tool calls), even if the server keeps sending. A JSON reply can be 8 MiB, and one event in a stream 1,000,000 characters. A server can offer up to 200 tools with 256,000 characters of descriptions and schemas in total. A tool with a schema over 32,000 characters is left out, and so is a tool whose name has invisible or control characters.
- **Endpoint and credential isolation.** Reuses `AiEndpoint`'s HTTPS-only policy (plain HTTP only for `localhost`/`127.0.0.1` after explicit opt-in). Same-origin redirects (up to 3) are allowed; cross-origin redirects and redirects with userinfo are refused. Custom auth header values are encrypted under an Android Keystore AES-256-GCM key bound to `(serverId, url)`, so editing a server's URL never sends the old credential to the new address. Secrets are excluded from logs and backups (`mcp` preferences stay separate from `palette`), and removed from errors and tool results if a server repeats them. While a credential is typed, Android blocks screenshots of the form.
- **Explicit per-server trust.** Defaults to **Ask each chat**. Calling a tool opens a prompt that shows the server's address, the tool, and everything that would be sent to it, with invisible characters written out. **Always allow** and **Allow this chat** cover every tool on that server. **Don't allow** refuses only that call, and so does Escape. **Stop reply** ends the whole reply. If the server is edited, turned off or removed while the prompt is open, the call is refused. If that happens while the tool runs, its result is not passed on. Both allow buttons start working after the prompt has been on screen for a moment, so a tap meant for something else cannot grant access. **Never allow** is set only in Settings.
- **Namespacing and `@handle` scoping.** Derived unique `@handle` slugs namespace wire tool names as `slug__tool` (sanitized to `[A-Za-z0-9_-]`, capped at 64 characters). Prefixing a message with `@handle ` scopes the turn to that server's tools; upper and lower case don't matter, and unknown `@handles` are sent verbatim.
- **Whole replies.** What the model writes before and between tool calls stays in the reply.
- **Bounded turns, no raw tool history.** Round cap options: 10, 25 (default), 50, 100, or Unlimited. Per-result output is capped at 16 KiB, cumulative turn tool output at 64 KiB, and turn history at 128 KiB. Raw tool calls/results stay strictly inside the active turn and never enter saved chat history; failed or declined calls are returned as tool error content so the model can finish honestly. Droidcast advertises no client capabilities (sampling, elicitation, roots).
- **Both AI formats.** Wired for OpenAI-compatible `tools`/`tool_calls` and Anthropic `input_schema`/`tool_use`/`tool_result` (single user turn).

## Limits and unsupported features

- **No local-process (`stdio`) servers or desktop CLIs.** Android does not run arbitrary downloaded desktop helpers (`npx`, `uvx`, Codex, Claude CLI, OpenCode).
- **No MCP `2026-07-28`.** That version drops the `initialize` step and sessions. A server that supports only that version is refused with its own message; one that also supports an older version works.
- **Servers are asked one after another.** A server that doesn't answer adds about 15 s to each message until you turn it off.
- **A dropped stream is not resumed.** If the connection closes during a tool call, the call fails. Droidcast does not reconnect to fetch the rest.
- **Stopping a reply does not notify the server.** Droidcast closes the connection. The server may still finish what it started.
- **Editing a server's address keeps its trust setting.** The form shows both. Its saved credential is not kept.
- **Long chats leave less room for tool output.** Earlier messages count toward the 128 KiB turn history limit.
- **No browser OAuth / RFC 7591 dynamic registration yet.** Servers currently use an optional custom auth header/Bearer token entered by the user.
- **Live-turn tool rows only.** Inline tool-use rows display during the session, but are not persisted in `ai-chats.db` after restart.
- **Tested against mock HTTP servers only.** No live third-party MCP provider was contacted in automated tests.
