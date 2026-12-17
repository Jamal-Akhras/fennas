# ADR 0036: Check every string in a request, and refuse what Fennas cannot rewrite

Date: 2026-12-07 · Status: Accepted, amends [ADR 0012](0012-redact-personal-data.md) and [ADR 0008](0008-harden-the-request-path.md), amended by [ADR 0038](0038-read-images-and-pdfs.md) and [ADR 0040](0040-find-dates-of-birth-addresses-and-labelled-names-without-a-model.md)

## Context

ADR 0012 redacts and refuses values in a fixed list of places: the text of
messages, system prompts, tool results, plain-text documents and tool-call
arguments. Everything else in a request is forwarded as received. That has
four effects that a review of 0.1.0 confirmed in the code:

- **A refuse detector does not reach most of the request.** Refusal and
  redaction read the same strings. A secret or a term the policy refuses goes
  out unchecked in `user`, `metadata.user_id`, a tool name, a tool
  description, a JSON schema, `stop`, a provider's extra field, or any field
  let in by `unreviewed-fields`. ADR 0012 says "a refused value is found
  anywhere in the request". It is not.
- **Some text is missed by accident.** OpenAI `messages[].name`, a file's
  `filename`, the legacy `function_call.arguments`; Anthropic document titles
  and context, and the text quoted in citations. Keys inside a message, a
  block or a tool are not on any allowlist, so an unknown key passes the
  review and the scan.
- **A value split across two text parts is not found.** Each string is
  scanned on its own, so `jane@exa` in one part and `mple.com` in the next go
  out as written. Refusal has the same blind spot.
- **Content of an unexpected shape is neither reviewed nor redacted.** The
  review reads `content` only when it is a list. Content written as an object
  passes both the review and the scan. Both official APIs reject it, but an
  OpenAI-compatible server might not.

Not every string can be rewritten. A tool name must match the application's
handler and `tool_choice`. A schema's `pattern` is a regular expression.
OpenAI allows only letters, digits, underscores and hyphens in
`messages[].name`, so a placeholder there would be rejected. Signed thinking
blocks are rejected by the provider when changed.

The identifier fields can be rewritten, at a cost the owner accepted: the
provider sees the same placeholder for every user whose identifier was a
detected value (see the consequences).

## Decision

### The rule

**Every string in a request is scanned. Where Fennas can rewrite it safely, a
match is redacted or refused as the policy says. Where it cannot, any match
refuses the request. A short list of machine values is never scanned.**

The list in ADR 0012 stays, and grows, but it is now only the list of places
that may be rewritten.

### Three kinds of string

**1. Text: scanned and rewritten.**

- **What ADR 0012 already rewrites.**
- **OpenAI, also:** `user`, `safety_identifier` and `prompt_cache_key`;
  `messages[].function_call.arguments`, handled like
  `tool_calls[].function.arguments`; a `file` part's `filename`; `stop`, as a
  string or a list; `tools[].function.description` and
  `tools[].custom.description`; and the text inside
  `tools[].function.parameters` and `response_format.json_schema` (its
  `description` and its `schema`).
- **Anthropic, also:** `metadata.user_id`; a document's `title` and
  `context`; a `content` document whose content is one string, not blocks; the
  `cited_text` and `document_title` of a text block's citations;
  `stop_sequences`; `tools[].description` and the text inside
  `tools[].input_schema`; a tool definition added with `tool_addition`, as for
  `tools`; and the text inside `output_config.format.schema`.
- **The identifier fields are redacted like any other text.** Nothing changes
  from the user's point of view, and what reaches the provider holds no
  private data. A detected value there is replaced with its placeholder, or
  the request is refused if the detector is on the policy's `refuse` list,
  exactly as for message text.
- **Text inside a JSON schema** is every `description` string, and every
  string inside the values of `enum`, `const`, `default` and `examples`.
  Property names, `type`, `pattern`, `format`, `title`, `$ref` and the rest
  of a schema are structure, and are fixed strings (below).
- **Placeholders are numbered as before,** by first appearance in the walk,
  and the same value gets the same placeholder everywhere. A redacted stop
  sequence therefore still matches redacted output.
- **The walk follows the order of the prompt:** the identifier fields first,
  then tools and output schemas, the system prompt, messages and stop
  sequences. A new message at the end of a conversation then never changes
  the placeholders in the tools or the system prompt, and prompt caching
  keeps working. An identifier keeps the same placeholder from one turn to
  the next, so a cache key stays a cache key.
- **Answers:** citations in Anthropic answers, whole or streamed, have their
  `cited_text` and `document_title` restored, so a quote from a redacted
  document comes back as written.

**2. Fixed: scanned, never rewritten, and a match refuses.** Every other
string value in the body that is not in the third list, wherever it is and
whether or not the review knows the field:

- OpenAI `messages[].name`, because OpenAI allows only letters, digits,
  underscores and hyphens there, and a placeholder would be rejected;
- tool and function names, in definitions, in calls and in `tool_choice`;
  `response_format.json_schema.name`; the structure of a schema; an OpenAI
  custom tool's `format`;
- a provider's `extraFields`, every field let in by `unreviewed-fields`, and
  the values of unknown keys inside messages, blocks and tools.

How they are checked:

- **Both lists of the data class are run:** the `redact` detectors and the
  `refuse` detectors.
  Amended on 2026-12-09: except `date-of-birth`, `address` and `person`,
  which run only on text Fennas can rewrite, because their false matches
  would refuse requests
  ([ADR 0040](0040-find-dates-of-birth-addresses-and-labelled-names-without-a-model.md)).
- **A match refuses the request** with `403` `policy_denied`, the same
  refusal the `refuse` list gives. The message names the detector but omits
  field paths, whose keys can themselves contain private data. For example:
  "This request contains an email address in a field, where Fennas cannot
  replace it, so this policy refuses it for data class 'internal'".
- **Object keys** are checked as fixed strings only where the caller or the
  model chose them: inside tool-call arguments parsed as JSON, inside
  `tool_use.input`, and the property names of a schema. Other keys are
  protocol names and are not checked.

**3. Never scanned.**

- **Inline bytes:** an `image_url` URL that is a `data:` URL, a file's
  `file_data`, and a source's `data` when the source is `base64`. Reading them
  is the next record's work.
  Amended by ADR 0038: inline images and PDFs are now read, and a value in
  them is refused, or covered with a labelled box, as that record says
  ([ADR 0038](0038-read-images-and-pdfs.md)).
- **Anthropic `thinking` and `redacted_thinking` blocks,** whole, because the
  provider rejects a changed signed block (ADR 0012).
- **Machine values in the fields Fennas knows:** `model`, `type`, `role`,
  `id`, `tool_call_id`, `tool_use_id`, `media_type`, `file_id`, and the `url`
  of an image or a document. URLs are already gated by `remote-images` and
  `remote-documents`, and signed URLs carry key IDs that are not secrets. A
  key with one of these names inside a shape Fennas does not know is checked
  like any other string.
- **JSON numbers and booleans.** Scanning the digits of every number would
  refuse timestamps.

### Values split across parts

- **Consecutive text parts of one list are scanned as one string,** joined
  with nothing between them: the parts of an OpenAI message's `content`, and
  the text blocks of an Anthropic message, system prompt, tool result or
  content document. A part of another type between two text parts ends the
  run.
- **A match that crosses a boundary:** the placeholder goes where the match
  starts, and the rest of the value is removed from the following part or
  parts. A part may become empty; it stays in the list as empty text.
- **When nothing matches,** every part is exactly what was received.
- **A refuse detector sees the joined text too,** so a secret split in two is
  refused.
- **Not covered:** a value split across two messages, or between the system
  prompt and a message.

### The review refuses shapes it cannot read

This amends ADR 0008.

- **Content that is not text or a list is refused:** OpenAI
  `messages[].content`, and Anthropic `messages[].content`, `system` and
  `tool_result.content`. Missing or `null` content is still allowed: OpenAI
  sends `null` content with tool calls.
- **An Anthropic `image` whose source is `text` or `content` is refused.**
  The API lists only `base64`, `url` and `file` sources for images.
- **Both are plain review refusals,** `403` `policy_denied` with "… is not
  allowed", whether or not the policy has detectors.

### What does not change

- **No new config.** The `redact` and `refuse` lists of each data class
  drive everything. The rule that a stricter class never protects less is
  unchanged.
- **No change to the audit record or its versions.** Counts per detector are
  recorded as before. A refusal's message is the decision's message, as
  before.
- **`fennas.max-scan-time` works as before.** It covers the whole request,
  now including the fixed strings, and stops your own patterns.
- **The scan runs only when the policy has a detector** for the request's
  data class. A policy with none pays nothing new.
- **Restoring answers works as before.** Placeholders stay whole tokens in a
  single part.

### What an operator will notice

- **Identifiers are redacted now.** An application that puts an email address
  in `user` or `metadata.user_id`, under a policy that redacts emails for that
  class, now has it replaced with a placeholder before the request leaves,
  where 0.1.0 sent it as written. The same holds for `safety_identifier` and
  `prompt_cache_key`.
- **Some requests that 0.1.0 sent are now refused.** A request is refused
  only for a match in a string Fennas cannot rewrite, such as a tool name, a
  schema's structure, `messages[].name`, a provider's extra field or an
  unreviewed field. The message identifies the detector and reason.
- **Tool descriptions, schemas and stop sequences reach the model with
  placeholders** where they held a detected value, and answers come back
  restored.
- **The lists of what redaction does not read shrink** to: images and PDFs,
  numbers, values split across messages, thinking blocks, and content behind
  a URL or a provider file ID.

## Alternatives considered

- **Rewrite every string.** It never refuses. But a placeholder in a tool
  name breaks the application's routing and the tool-name guard, a
  placeholder inside a `pattern` changes the regular expression, and a
  placeholder in `messages[].name` is rejected by OpenAI. The strings that
  can take a placeholder are rewritten, and the rest are checked.
- **Keep leaving unreadable fields alone,** as 0.1.0 does. Nothing breaks,
  but a refuse detector stays easy to bypass: put the secret in a tool
  description.
- **Refuse any request that has a field outside the text list.** Simple and
  strict, but every request with a tool or a schema would be refused.
- **Drop the field that matched and send the rest.** The call would succeed
  but behave differently from what the client asked, with nothing to say why.
  ADR 0008 chose an explicit refusal for the same reason.
- **Scan JSON numbers.** It would find a card number written as a number,
  and refuse every timestamp and ID that passes the Luhn check.
- **Check every object key.** Keys outside tool arguments and schemas are
  names from the providers' protocols. Checking them adds false refusals and
  finds almost nothing.
- **Join parts with a space or a line break.** Then `jane@` and
  `example.com` in two parts would not match, which is the case this exists
  for. Joining with nothing can, rarely, find a value that spans two parts
  meant to be separate; the restored answer is still right.
- **Join across messages.** A placeholder would have to span messages, and a
  new turn could change how an earlier message is redacted, which breaks
  prompt caching. Stated as a limit instead.
- **A setting to let fixed matches through.** It is a new switch, and it
  would bring back the bypass this closes. An operator who wants a field sent
  as is can take the detector off that data class.
- **The identifier fields** (`user`, `safety_identifier`, `prompt_cache_key`,
  `metadata.user_id`). Decided: replace a detected value with its
  placeholder. Nothing changes from the user's point of view, and what
  reaches the provider holds no private data. Two other treatments were
  considered and not chosen:
  - **Refuse, naming the field.** Simple and loud, and what both providers
    ask for, but it breaks applications that work today.
  - **Replace it with a stable keyed pseudonym.** Users stay distinct, but it
    needs a secret key, which exists only when the audit trail is on, and a
    second way of replacing values.

## Consequences

- **A refuse detector now reaches every string Fennas does not skip on
  purpose.** ADR 0012's promise becomes true, with the limits below.
- **Some 0.1.0 requests are refused after the upgrade.** The changelog says
  so as a change in behaviour, and each refusal names the detector and explains
  why the value cannot be replaced: remove the value from the request, or take the
  detector off that class.
- **Identifiers sent as written by 0.1.0 are now redacted.** The changelog
  says so too.
- **The provider can no longer tell some users apart.** Every user whose
  identifier was a detected value reaches the provider with the same
  placeholder, so its per-user abuse tracking and its cache keys treat them
  as one. The owner accepts this. An application that wants users kept
  distinct sends an identifier that holds no detected value, such as a UUID
  or a hash.
- **False refusals move to new places.** A schema `title` or an extra field
  that happens to look like a phone number now refuses where it used to pass.
  The message names the path.
- **More strings are scanned.** Built-in detectors are linear, so the time
  grows with the size of the request, as before. A request near
  `fennas.max-scan-time` may now reach it.
- **Placeholder numbers can differ from 0.1.0** for the same request, because
  more places are rewritten and tools come first. Clients never see the
  numbers. A prompt cache built by 0.1.0 may miss once.
- **Answers with citations are restored,** which also fixes 0.1.0: a quote
  from a redacted plain-text document came back as placeholders.
- **A client that sends content as an object is refused,** where 0.1.0 sent
  it unread.

### The limits that remain

- **Images and PDFs** sent inline are not read (the next record).
- Amended by ADR 0038: they are read now. What remains is listed there:
  handwriting and small text, a value split across two images, text drawn
  as shapes in a PDF, QR codes, and files attached inside a PDF
  ([ADR 0038](0038-read-images-and-pdfs.md)).
- **Numbers** are not read, so a card number sent as a JSON number passes.
- **A value split across two messages,** or between the system prompt and a
  message, is not found.
- **Thinking blocks** are not read.
- **Content behind a URL or a provider file ID** never passes through Fennas.
- **Keys** are checked only in tool arguments, tool inputs and schema
  property names.
- **A placeholder typed into a fixed field,** such as `[EMAIL_1]` in a tool
  name, is sent as written, because a fixed field is never rewritten.
- **Patterns miss things,** as ADR 0012 says.
- **Dates of birth, addresses and names in fixed strings** are not checked
  (amended on 2026-12-09,
  [ADR 0040](0040-find-dates-of-birth-addresses-and-labelled-names-without-a-model.md)).
