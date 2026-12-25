# MCP servers

Connect remote HTTPS [Model Context Protocol](https://modelcontextprotocol.io) servers so AI chat can call their tools. Tracked in [#30](https://github.com/moikdev/droidcast/issues/30).

## What works

- **Off by default.** MCP has its own master switch under **Settings → AI → MCP servers**. When MCP or AI is off, AI chat contacts no server and offers no tool, and live sessions/grants are cleared. **Test** and **Test connection** always contact the server you test.
- **What is sent, and when.** With MCP on, pressing **Send** asks each enabled server for its tools (only one with `@handle`). The list is then reused until the app restarts, the server fails, or you edit the server or turn it off. The AI provider gets the tool names, descriptions and schemas. A tool gets the arguments the model writes, and its result goes to the AI provider. An empty chat says so before you send.
- **Streamable HTTP transport (JSON-RPC 2.0).** Supports `initialize`, `notifications/initialized`, paginated `tools/list`, and `tools/call` with either JSON or SSE replies. Droidcast offers version `2025-11-25` and also accepts `2025-06-18` and `2025-03-26`, then sends the agreed version and `Mcp-Session-Id` with each request. A session that the server has ended is replaced once, and the request is sent again.
- **Time and size limits.** A reply must be complete within about 15 s (60 s for tool calls), even if the server keeps sending. A JSON reply can be 8 MiB, and one event in a stream 1,000,000 characters. A server can offer up to 200 tools with 256,000 characters of descriptions and schemas in total. A tool with a schema over 32,000 characters is left out, and so is a tool whose name has invisible or control characters.
- **Endpoint and credential isolation.** Reuses `AiEndpoint`'s HTTPS-only policy (plain HTTP only for `localhost`/`127.0.0.1` after explicit opt-in). Same-origin redirects (up to 3) are allowed; cross-origin redirects and redirects with userinfo are refused. Custom auth header values are encrypted under an Android Keystore AES-256-GCM key bound to `(serverId, url)`, so editing a server's URL never sends the old credential to the new address. Secrets are excluded from logs and backups (`mcp` preferences stay separate from `palette`), and removed from errors and tool results if a server repeats them. While a credential is typed, Android blocks screenshots of the form.
- **Browser sign-in.** See [below](#browser-sign-in).
- **Explicit per-server trust.** Defaults to **Ask each chat**. Calling a tool opens a prompt that shows the server's address, the tool, and everything that would be sent to it, with invisible characters written out. **Always allow** and **Allow this chat** cover every tool on that server. **Don't allow** refuses only that call, and so does Escape. **Stop reply** ends the whole reply. If the server is edited, turned off or removed while the prompt is open, the call is refused. If that happens while the tool runs, its result is not passed on. Both allow buttons start working after the prompt has been on screen for a moment, so a tap meant for something else cannot grant access. **Never allow** is set only in Settings.
- **Namespacing and `@handle` scoping.** Derived unique `@handle` slugs namespace wire tool names as `slug__tool` (sanitized to `[A-Za-z0-9_-]`, capped at 64 characters). Prefixing a message with `@handle ` scopes the turn to that server's tools; upper and lower case don't matter, and unknown `@handles` are sent verbatim.
- **Whole replies.** What the model writes before and between tool calls stays in the reply.
- **Bounded turns, no raw tool history.** Round cap options: 10, 25 (default), 50, 100, or Unlimited. Per-result output is capped at 16 KiB, cumulative turn tool output at 64 KiB, and turn history at 128 KiB. Raw tool calls/results stay strictly inside the active turn and never enter saved chat history. A saved chat keeps only the server name, the tool name and how the call ended (done, failed or stopped), so a chat you open again still shows which tools ran. Failed or declined calls are returned as tool error content so the model can finish honestly. Droidcast advertises no client capabilities (sampling, elicitation, roots).
- **Both AI formats.** Wired for OpenAI-compatible `tools`/`tool_calls` and Anthropic `input_schema`/`tool_use`/`tool_result` (single user turn).

## Browser sign-in

Choose **Browser sign-in** when you add or edit a server, then **Save and sign in**. Droidcast follows the [MCP authorization specification](https://modelcontextprotocol.io/specification/2025-11-25/basic/authorization):

1. It asks the server without a token, reads the `resource_metadata` address and scope from the 401 reply, and then the protected resource metadata (RFC 9728) and the sign-in service's metadata (RFC 8414 or OpenID Connect discovery).
2. It uses the client ID you typed, or registers itself where the service offers that (RFC 7591).
3. It shows which host you will sign in to. Nothing opens until you confirm.
4. Your browser opens the page. The request has PKCE (S256), a random state and the `resource` it is for.
5. The browser returns to `dev.tinycast.android:/oauth`, and Droidcast exchanges the code for a token.

Tokens are renewed when they expire, and once if the server refuses one. If renewal is refused, or the saved sign-in can't be read any more, you are signed out and asked to sign in again. A token that can't be renewed is used until the server refuses it. **Sign out** deletes the tokens from this device. It doesn't end the access at the service.

**What is checked**

- Every address in the metadata must be HTTPS on a public host name. IP addresses and local names are accepted only if the server you typed is itself local. HTTP is accepted only on this device, and only for a server that you allowed to use it. No request follows a redirect. A reply can be 256 KiB and must be complete within 30 s.
- The metadata must describe this server's address or a path above it on the same host. The service must name itself as the server named it, apart from a slash at the end. Its sign-in page must be on its own host, a parent domain or a subdomain.
- An answer counts only with the exact redirect address and state, once, within 5 minutes. If it names a service, that must be the right one.
- One sign-in at a time, shared with extensions. Closing the settings screen cancels it. Rotating the screen doesn't.
- Tokens, the registration and a typed client secret are encrypted with the Android Keystore for that server and address. Changing the address deletes them. They are never sent on a redirect to another origin, and they stay out of backups and logs.

**Limits**

- **The redirect address is not the one Tinycast uses.** Tinycast listens on `http://127.0.0.1:4962/callback`. Droidcast uses a private address that Android gives back to the app, because it already does this for extensions. The specification asks for `localhost` or HTTPS, so a service can refuse to register Droidcast. Then register `dev.tinycast.android:/oauth` there yourself and type the client ID, if the service allows such an address.
- Another app could claim the same redirect address. It could then stop a sign-in, but not use the code, because it doesn't have the PKCE secret.
- No Client ID Metadata Documents, device sign-in, or asking for more scopes later. A server without metadata isn't supported.
- If Android ends Droidcast while the browser is open, start the sign-in again.
- Droidcast keeps its registration with a service after you sign out. If the service has deleted it, remove the server here and add it again.
- Changing a server from a header to browser sign-in deletes the saved header value, even if the sign-in then fails. The form says so before you save.
- A public host name that resolves to a private address isn't detected. HTTPS still requires a valid certificate for that name.

## Limits and unsupported features

- **No local-process (`stdio`) servers or desktop CLIs.** Android does not run arbitrary downloaded desktop helpers (`npx`, `uvx`, Codex, Claude CLI, OpenCode).
- **No MCP `2026-07-28`.** That version drops the `initialize` step and sessions. A server that supports only that version is refused with its own message; one that also supports an older version works.
- **Servers are asked one after another.** A server that doesn't answer adds about 15 s to each message until you turn it off.
- **Saved tool rows are shown above the reply**, as in the live chat. Tinycast also remembers where in the text each call happened; Droidcast doesn't.
- **Tested against local mock servers only.** No live MCP server or sign-in service was contacted. The mocks include a wrong or missing state, a mismatched issuer, metadata that points to another or a private host, a redirected or oversized reply, and a token for another server.
- **A dropped stream is not resumed.** If the connection closes during a tool call, the call fails. Droidcast does not reconnect to fetch the rest.
- **Stopping a reply does not notify the server.** Droidcast closes the connection. The server may still finish what it started.
- **Editing a server's address keeps its trust setting.** The form shows both. Its saved credential is not kept.
- **Long chats leave less room for tool output.** Earlier messages count toward the 128 KiB turn history limit.
