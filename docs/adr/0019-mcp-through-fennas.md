# ADR 0019: MCP tool calls through Fennas

Date: 2026-11-10 · Status: Accepted, amended 2026-12-07

## Context

Agents get most of their tools from MCP servers. Those tool calls carry as much
data as the model calls do, and today Fennas sees them only indirectly:

- **Servers the client runs** (Claude Code, Cursor, the Agents SDK) reach the
  model as ordinary client tools. Fennas checks the calls and results that
  pass through a model request, but not the call to the server itself: who
  made it, which server got which arguments, and whether that server should
  have received data of that class.
- **Servers the provider runs** (`mcp_servers` on Anthropic's messages, the
  `mcp` tool on OpenAI's Responses API) are refused (ADR 0008), because the
  provider connects to a URL the request chooses and Fennas sees none of it.

MCP has its own risks on top of data leaving:

- **Tool poisoning.** A tool's description goes into the model's context. A
  server that changes a description after it was reviewed can instruct the
  model, and nothing tells you it changed.
- **Shared credentials.** Each client holds its own tokens for each server, so
  there is no one place to revoke or audit them.

## Amended on 2026-12-07: the protocol changed

This record was written against revision 2025-11-25 of the protocol. The
current revision, 2026-07-28, removed what several parts of the decision
below rest on:

- **Sessions and the handshake are gone.** There is no `initialize`, no
  `Mcp-Session-Id`, no `ping` and no `DELETE`. Each request carries its
  protocol version and the client's capabilities, and `server/discover` says
  what a server supports.
- **`GET` is gone.** A client that wants to hear about list changes opens
  `subscriptions/listen`, a POST whose answer is a stream.
- **Servers no longer send requests.** A server that wants input answers with
  a result that asks for it, and only for what the client said it can give.
- **Every request names its method and tool in headers,** and a server that
  reads the body must refuse a request whose headers disagree with it.

Claude Code speaks the new revision with HTTP servers by default. Codex still
opens with the old handshake.

The sections "The endpoints" and "Audit, metrics and traces" below are
replaced by the sections of the same name under this amendment. In "Servers in
the config", the config example and the bullets on the reviewed file and on
changed tools are replaced. "Checks on each tool call" stands, with two notes.
Everything else stands.

### Servers in the config (replaces the example and three bullets)

```yaml
mcp:
  servers:
    github:
      url: https://api.githubcopilot.com/mcp/
      token: ${env:GITHUB_MCP_TOKEN}
      region: us
      timeout: 60s
      concurrent: 4
      tools: { file: mcp/github.json, sha256: 3f1c… }

tenants:
  coder:
    mcpServers: [github]
    limits: { toolCallsPerMinute: 120 }
```

- **`token` is a reference, like a provider's `apiKey`,** and is sent as
  `Authorization: Bearer`. It replaces `headers`, because a secret in the
  config is a whole `${env:…}` reference and never part of a longer value. It
  may be left out for a server that needs none. A server that only accepts
  OAuth can't be used yet.
- **The reviewed tools are a file and its SHA-256.** The file holds the tool
  definitions as the server listed them. The digest is written in
  `fennas.yaml`, so the config's version covers the definitions, and the
  audit trail says which definitions were in force for every call.
  - A file that doesn't match its digest fails the config load, at startup and
    on a reload. Changing a tool means changing the digest, which is the
    review.
  - A server with no `tools` offers no tools.
- **`java -jar fennas.jar mcp tools <yaml> <server>`** asks the server for
  its tools, writes the file, says what changed since the file was last
  written, and prints the `tools:` line with the new digest, as `prices pin`
  prints prices (ADR 0009).
- **The list a client sees is the reviewed file,** less the tools its
  tenant's `tool-names` guard refuses. Fennas does not ask the server for its
  list when a client asks Fennas, so a server can't reach the model through a
  changed description, and a server that is down still has its tools listed.
- **Noticing a change is the command's job for now.** Run again, it shows
  what the server lists today against the reviewed file. A call to a reviewed
  tool is forwarded as the client wrote it; if the server changed that tool's
  schema, the server answers for it. Hiding a tool whose schema changed, and
  the `fennas.mcp.tools_changed` metric, follow once Fennas checks servers
  on its own.
- **A tool is left out, with a warning,** when its name has characters
  outside `A-Z a-z 0-9 _ - .`, or when its schema marks a parameter with
  `x-mcp-header`, until Fennas mirrors those parameters into headers.

### The endpoints (replaces the section)

- **`POST /mcp/{server}`** on the gateway port speaks Streamable HTTP as
  revision 2026-07-28 defines it, with the tenant's usual key as a bearer
  token. A client adds one entry per server.
  - A server the tenant doesn't have, and a server that doesn't exist, both
    answer `404`.
  - `GET` and `DELETE` answer `405`.
  - A request with an `Origin` header answers `403`. No browser page is a
    client of this endpoint.
- **There is no `POST /mcp` for all servers at once.** Clients put their own
  name for the entry in front of each tool (`mcp__github__create_issue` in
  Claude Code), so one entry for everything would rename every tool, and the
  specification now asks whoever merges servers to prefix names. One entry
  per server keeps the names a user would have without Fennas.
- **Fennas keeps no session.** Each request is checked on its own against the
  config running when it arrived. A reload applies from the next request, and
  a call in flight finishes under the config it started with, as model calls
  do.
- **Fennas is the server the client talks to, and a client of the server
  behind it.** It does not pass bytes through. It reads the client's request,
  and writes its own request to the server with its own version, name,
  capabilities and credential. Nothing in a client's `_meta` or headers
  reaches the server, and the client's key never does.
- **Tools only.** Fennas answers `server/discover`, `tools/list` and
  `tools/call`. Every other method answers `404` with `-32601`, as the
  transport asks.
  - `server/discover` says Fennas supports 2026-07-28 and tools, and nothing
    else. It does not pass on the server's `instructions`, which nobody
    reviewed.
  - Fennas tells the server it has no capabilities, so a server may not ask
    it for sampling, elicitation or roots. A result that asks for input
    anyway becomes a tool error.
- **The old handshake is refused, for now.** `initialize` answers `400` with
  the versions Fennas supports, as the specification asks of a server that
  only speaks the new revision. Clients that only speak the old one follow in
  a later step, answered without a session.
- **A call is answered in one piece.** Fennas waits for the server's answer,
  within the server's `timeout` and `fennas.max-response-size`, and returns
  it as one JSON object. Progress notifications are not relayed, and a client
  that gives up does not stop the call at the server. Both follow with
  streamed answers.

### Checks on each tool call (two notes)

- **The `tool-names` guard (ADR 0024) applies to the call,** with the name as
  the server gives it. The same lists apply to the tools a model request
  defines, where a client may write the name with its own prefix.
- **Scanning the arguments for refused values** is the second slice. It waits
  for the redaction work now in progress, and is built on it.

### Audit, metrics and traces (replaces the section)

- **A tool call has its own two records,** `tool-intent` and `tool-outcome`,
  not a new version of the intent record.
  - An intent names a model, a provider format and a reservation. A tool call
    has none of them, and every report that sums by model would have to learn
    to skip it.
  - New record types leave every existing record and its encoding as they
    are. A trail written by 0.1.0 verifies unchanged, and `audit verify`
    reads both.
- **`tool-intent`** holds the trace ID, time, tenant, key ID, server, tool,
  data class, config version, an HMAC of the request body as received, the
  guard steps with their modes, the decision, and the user's HMAC when the
  tenant names a user header (ADR 0023).
- **`tool-outcome`** holds the trace ID, time, result (`responded`,
  `unreachable`, `timed_out` or `invalid_response`), the server's HTTP status,
  whether what the client got was an error, the duration, and an HMAC of the
  result returned. No usage and no cost.
- **Binary encoding (ADR 0007):** version byte 1, record types 4 and 5.
  - `tool-intent`: ID, time, tenant, key, server and tool as text; the data
    class behind a presence byte; the config version and the request HMAC as
    32 bytes each; the steps, each as its guard, a mode byte, its decision
    and its nanoseconds; the decision; the user's HMAC behind a presence byte.
  - `tool-outcome`: ID and time; the result's code as text; the status behind
    a presence byte; one byte for the error flag; the duration in
    nanoseconds; the result HMAC behind a presence byte.
  - Golden vectors pin both.
- **There is no session ID.** The protocol has no session to name. A call is
  tied to its tenant, key and user, and to the config version that listed its
  tool.
- **Which calls are recorded:** every call to a reviewed tool that reaches a
  decision. A bad key, an unknown server, an unknown tool, a rate limit and a
  server at its concurrency limit are logged and counted, not audited, as for
  model calls (ADR 0007, ADR 0015).
- **Budgets, the usage report and the live console numbers skip these
  records** until each is taught to show them.
- **Metrics:** `fennas.mcp.calls{tenant,server,tool,result}` and the timer
  `fennas.mcp.duration{server,tool,result}`. The `tool` tag is a reviewed
  name or `unknown`, never text a caller sent.
- **Spans** follow the OpenTelemetry conventions for MCP: one client span
  named `tools/call <tool>`, with `mcp.method.name`, `gen_ai.tool.name` and
  `gen_ai.operation.name` of `execute_tool`, and no arguments or results.

### Consequences (added)

- **A client needs revision 2026-07-28,** and so does the server behind
  Fennas, until the old handshake is added on each side.
- **One entry per server in each client,** not one URL for everything. ADR
  0020's "one MCP URL" becomes one per server.
- **"Audit records for tool calls and sessions" on the roadmap** becomes
  audit records for tool calls. This record no longer depends on a version 2
  of the encoding.
- **Every tenant given a server acts as the same identity there.** A handle a
  tool hands to one tenant works for another that learns it. Give a server
  entry the narrowest token that does its job, and use two entries where two
  tenants should not share one.

## Decision

Fennas becomes an MCP gateway. Servers are declared in the config, tenants
are given the servers they may use, and every tool call is checked, limited
and audited like a model call.

The aim is that an agent can't tell Fennas is there: it adds one MCP URL,
sees the tools it would see anyway, and a refused call reads like a tool
error it can work around. Amended on 2026-12-07: one MCP URL per server, as
the amendment above says.

### Servers in the config

Amended on 2026-12-07: replaced by the section of the same name under the
amendment above.

```yaml
mcp:
  servers:
    github:
      url: https://api.githubcopilot.com/mcp/
      headers: { Authorization: "Bearer ${env:GITHUB_MCP_TOKEN}" }
      region: us
      concurrent: 4
      tools: mcp/github.json

tenants:
  coder:
    mcpServers: [github]
    limits: { toolCallsPerMinute: 120 }
```

- **A server is a destination like a provider.** It has a URL, credentials
  held by Fennas, a region for the data-class rules, a timeout and an
  optional concurrency limit (ADR 0016).
- **Only reviewed tools exist.** `tools` names a file holding the definitions
  someone reviewed, as the server listed them. Tools not in it are hidden
  from `tools/list` and refused on `tools/call`. The file is reloaded with the
  config.
- **`java -jar fennas.jar mcp tools <yaml> <server>`** connects to the server
  and writes its tools to that file, showing what changed since the last
  review. Reviewing a server means reading that change, as with the price
  catalog (ADR 0009).
- **The model sees the reviewed definitions,** not whatever the server lists
  today:
  - If only a tool's title, description or annotations changed, Fennas keeps
    serving the reviewed version and the tool keeps working. A server can't
    reach the model through a changed description, which is how tool
    poisoning works.
  - If its input or output schema changed, or it disappeared, the tool is
    hidden, because calls built from the old schema could do something else.
  - New tools stay hidden until reviewed.
  - Each change is audited once and counted in
    `fennas.mcp.tools_changed{server,tool,change}`, so operators notice and
    users don't.
- **Only Streamable HTTP upstreams are supported.** A stdio server runs on the
  client as it does today, or behind an HTTP bridge if it should be shared.

### The endpoints

Amended on 2026-12-07: replaced by the section of the same name under the
amendment above.

- **`POST /mcp`** speaks MCP's Streamable HTTP transport, with the tenant's
  usual key as a bearer token, and serves the tools of all the tenant's
  servers at once. A client adds Fennas once, as an HTTP MCP server with
  that header. Tool names stay as the servers name them; two of a tenant's
  servers offering the same name is a config error, found at load time from
  the reviewed files. A server that is down loses its own tools from the list
  and nothing else.
- **`POST /mcp/{server}`** serves one server, for clients that want to switch
  servers on and off separately.
- `DELETE` ends a session; `GET` answers `405`, which the transport allows.
- **Sessions are Fennas's own.** Fennas gives the client its own session
  ID and maps it to the tenant, the server and the upstream session, so a
  session ID is useless to another tenant. Sessions live in memory; after a
  restart the client gets `404` and starts a new session, as the specification
  says.
- **Tools only, for now.** Fennas relays `initialize`, `ping`, `tools/list`,
  `tools/call`, and the progress, logging and cancellation notifications. It
  advertises only the tools capability, answers resources and prompts with
  `-32601`, and declines the server's own requests (sampling, elicitation,
  roots) without passing them on. Sampling would let a server prompt the
  client's model, and the others can follow with their own review.

### Checks on each tool call

- **Allowed:** the tenant has the server, and the tool is reviewed and not
  hidden.
- **Data class:** the request's class comes from `X-Fennas-Data-Class` or
  the tenant's default, as for model calls. The policy's guards run with the
  server in place of the provider, so the data-class guard and rules on
  `provider.region` apply unchanged.
- **Detectors:** the policy's `refuse` list applies to the arguments. A secret
  is never sent to a tool server. Amended on 2026-12-07: not in the first
  slice; see the note on scanning arguments in the amendment above. `redact` does not apply: redaction keeps
  values from the model provider, and a tool server that is cleared for the
  data class needs the real values to do its job.
- **Limits:** a call takes a slot on the server, and counts towards the
  tenant's `toolCallsPerMinute` if it has one. It doesn't count towards
  requests per minute (ADR 0015): agents make about one tool call per model
  call, and a tenant shouldn't reach its model limit sooner because its tools
  moved behind Fennas.
- **Results** go back to the client unchanged. Anything the client sends on
  to a model goes through the chat checks there.
- **A refused call is a tool error,** a result with `isError: true` and the
  reason, so the model reads why and can try something else, as it would with
  any failing tool. Only requests the protocol itself rejects, such as an
  unknown tool, get a JSON-RPC error.

### Audit, metrics and traces

Amended on 2026-12-07: replaced by the section of the same name under the
amendment above.

- **Each tool call gets an intent and an outcome record:** endpoint `mcp`,
  the server, the tool, HMACs of the arguments and the result, and no usage or
  cost. A tool error is a `responded` outcome; the HMAC shows what was
  returned.
- **The records need their own `tool` field,** which is a new version of the
  audit encoding (ADR 0007). Session IDs need one too, so both go into one
  version 2, decided in its own ADR and built before this one. Putting the
  server in `model` and the tool in `upstream` would avoid the new version but
  mix servers in with models in every usage report.
- **Metrics:** `fennas.mcp.calls{tenant,server,tool,result}`, a duration
  timer, and the tools-changed counter. The Grafana dashboard gains a tools
  row.
- **Spans** are named `execute_tool <tool>` with the GenAI attributes for tool
  calls, and carry no arguments or results.

### MCP the provider runs stays refused

`mcp_servers` on Anthropic's messages and the `mcp` tool on the Responses API
stay refused. They could be allowed when they point at Fennas's own
endpoint, with a token for that one request and redaction carried through the
call. That needs Fennas reachable from the provider, and a token that
changes per request may defeat the provider's prompt cache. It gets its own
ADR after the Responses API (ADR 0018), once that has been measured.

## Alternatives considered

- **An allowlist of outside MCP URLs for the provider to call directly.**
  Fennas would choose where data goes but would see none of it, and could
  not audit, limit or redact the calls.
- **Allowing every tool a server offers.** Easier to set up, but a server
  could add or change a tool and reach the model without anyone reviewing it.
- **Pinning digests and hiding any tool that changes.** Safe, but a server
  that rewords a description would break agents in the middle of their work.
  Serving the reviewed definition is just as safe and nobody notices.
- **Prefixing tool names with the server's name** on `/mcp`. It avoids
  clashes, but the model sees names that differ from the server's own
  documentation and from what it saw without Fennas. Amended on 2026-12-07:
  there is no `/mcp` for all servers now, so there is nothing to prefix; each
  server has its own URL.
- **Applying redaction to tool arguments.** Most tools break when an address
  or account number becomes a placeholder. The data-class rules decide whether
  a server may see the data at all.
- **Running stdio servers inside Fennas.** It would turn the gateway into a
  place that runs commands from its config, with the access that brings.
- **Passing the client's own server credentials through.** Per-user
  credentials are useful for servers that act as the user, but they need user
  identity in Fennas. They belong with the login work for Studio (ADR 0004).
- **Amended on 2026-12-07: the official Java SDK.** It speaks 2026-07-28 since
  2.2.0 and is MIT. It depends on Project Reactor and a schema validator, and
  its classes own the transport on both sides. Fennas needs four methods and
  must own the transport to bound and rebuild every message, so it speaks the
  protocol with Jackson and the JDK client it already has.
- **Amended on 2026-12-07: folding the tools file into the config version**
  without a digest in the YAML. One line less to write, but reload, the
  console's edits and the kept versions all key on the one file's hash, and
  a tools file could then change with no reviewed line changing.
- **Amended on 2026-12-07: checking arguments against the reviewed schema.**
  It would catch a call built for a schema the server no longer has, but it
  needs a JSON Schema validator in the request path.

## Consequences

- **Remote MCP servers are usable from any client that runs MCP itself,**
  with one place to grant, revoke, limit and audit them.
- **Tool definitions are pinned,** so a change upstream shows up as an audit
  record rather than as new instructions to the model, and agents keep
  working unless a schema changed. Amended on 2026-12-07: a change upstream
  shows when `mcp tools` is run, not in the trail, until Fennas checks servers
  on its own.
- **Reviewed tool files are part of the deployment,** next to the config, and
  need reviewing when a server changes.
- **Calls act as Fennas's identity on each server,** not the user's, until
  per-user credentials exist.
- **MCP the provider runs is still refused,** until its own ADR.
- **The audit trail gains two record types** (amended on 2026-12-07), which
  every reader must accept.
- **Resources, prompts and sampling are not available through Fennas** until
  they are reviewed.
