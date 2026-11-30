# Claude Code

Claude Code works through Tollgate with the request review on. A recorded
session is replayed in the build, so a field Tollgate would refuse fails a
test before it reaches you ([ADR 0020](../adr/0020-agent-clients-and-skills.md)).

## Point it at Tollgate

Set these before starting Claude Code, or put them in the `env` block of
`~/.claude/settings.json`:

```sh
ANTHROPIC_BASE_URL=https://tollgate.example.com/anthropic
ANTHROPIC_AUTH_TOKEN=<the tenant key from keys create>
```

Claude Code adds `/v1/messages` to the base URL. The key goes in the
`Authorization` header, and a subscription sign-in is not used while it is set.

To make requests stricter than the tenant's default data class:

```sh
ANTHROPIC_CUSTOM_HEADERS="X-Tollgate-Data-Class: confidential"
```

## Models

Claude Code asks for models by their Anthropic names, such as
`claude-opus-5-5`, and uses a smaller model for background work. Give the
tenant models with those names, or choose names with `ANTHROPIC_MODEL` and
`ANTHROPIC_DEFAULT_HAIKU_MODEL`:

```yaml
providers:
  anthropic: { format: anthropic, baseUrl: https://api.anthropic.com, apiKey: "${env:ANTHROPIC_API_KEY}", region: us }

models:
  claude-opus-5-5: { provider: anthropic, upstream: claude-opus-5-5 }
  claude-haiku-4-5: { provider: anthropic, upstream: claude-haiku-4-5 }

tenants:
  developers:
    models: [claude-opus-5-5, claude-haiku-4-5]
    dataClass: internal
    policy: coding
```

The examples here use the data classes `tollgate init` writes:
`dataClasses: [public, internal, confidential]`. The prices come from the
bundled catalog. Claude Code keeps its system prompt in the cache for an
hour, and Tollgate charges those cache writes at the `cacheWrite1h` rate:
twice the input price unless you set it.

## Policy

The tenant's policy needs a data-class guard that lets its class reach the
provider's region:

```yaml
policies:
  coding:
    guards:
      - type: data-class
        regions: { public: [us], internal: [us] }
```

Claude Code's web search runs at Anthropic, so it is refused unless the
policy allows `web-search` for the data class:

```yaml
policies:
  coding:
    guards:
      - type: data-class
        regions: { public: [us], internal: [us] }
    features:
      web-search: [internal]
```

A config that allows web search loads only when each of the tenant's
Anthropic models has a `price.webSearch`, per 1,000 searches, and a
`maxWebSearches`, the most searches one request may make. A written `price`
replaces the catalog's, so write the token rates out too.
`tollgate prices show anthropic claude-opus-5-5` prints them. The search price
here is an example; check it against Anthropic's current price:

```yaml
models:
  claude-opus-5-5:
    provider: anthropic
    upstream: claude-opus-5-5
    price: { input: 4, output: 20, cacheRead: 0.2, cacheWrite: 5, webSearch: 10 }
    maxWebSearches: 5
  claude-haiku-4-5:
    provider: anthropic
    upstream: claude-haiku-4-5
    price: { input: 1, output: 5, cacheRead: 0.1, cacheWrite: 1.25, webSearch: 10 }
    maxWebSearches: 5
```

Everything else Claude Code sends is reviewed and allowed, including tools
added mid-conversation, which are checked like any other tool. The context
Claude Code sends to Anthropic's tool-use safeguards, such as folder names,
git remotes and a user identity, goes through redaction like the prompt.
