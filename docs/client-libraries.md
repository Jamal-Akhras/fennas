# The client libraries

The libraries build the official OpenAI or Anthropic client for you, with the
base URL, the tenant key and Fennas's headers set. You then call the vendor's
client as you always did. Each has the same four things:

| | Python | TypeScript | Java |
|---|---|---|---|
| Install | `pip install "fennas[openai]"` or `[anthropic]` | `npm install fennas openai` or `@anthropic-ai/sdk` | the Maven dependency below |
| A client | `fennas.openai()`, `fennas.anthropic()` | `openai()` from `fennas/openai`, `anthropic()` from `fennas/anthropic` | `FennasOpenAI.builder()`, `FennasAnthropic.builder()` |
| Headers for one call | `fennas.headers(data_class=, user=, dry_run=)` | `headers({ dataClass, user, dryRun })` | `Fennas.DATA_CLASS`, `Fennas.USER`, `Fennas.DRY_RUN` |
| What Fennas said | `fennas.receipt(raw)` | `receipt(response)` | `FennasOpenAI.receipt(response)` |
| Why it refused | `fennas.refusal(error)` | `refusal(error)` | `FennasOpenAI.refusal(e)` |

- **The address** is the argument, then `FENNAS_BASE_URL`, then
  `http://localhost:8080`. **The key** is the argument, then
  `FENNAS_API_KEY`. In Java, `builder()` reads both variables, and
  `builder(baseUrl, apiKey)` reads neither: an empty address becomes
  `http://localhost:8080`, and an empty key is an error. The libraries never
  read `OPENAI_API_KEY` or `ANTHROPIC_API_KEY`, so a vendor key can't reach
  Fennas by mistake.
- **The user** goes in `X-Fennas-User`. It is recorded when the tenant's
  `userHeader` names that header, which is what `fennas init` writes.
- **A receipt** has the trace ID, the cost, the most the call could have cost
  and the output cap if the budget lowered it. The costs, and dry runs, are
  for tenants with `showCosts: true`. **A refusal** has the code, the
  message, the status, the trace ID and `Retry-After`, and is empty for an
  error that didn't come from Fennas.
- **A library decides nothing.** It doesn't retry, log or cache, and a call
  made without it gets the same guards, budget and audit.
- **Python** needs 3.10 or later and has `async_openai` and `async_anthropic`
  too. **TypeScript** needs Node 22 or later. **Java** needs 17 or later,
  and `builder()` gives you the vendor's own builder.
- **Each package is built from this repo** by the release workflow, and
  PyPI and npm show where each one was built
  ([the security policy](../SECURITY.md)).
- Streams are the vendor's own. A stream's charged cost is a comment line the
  SDKs drop, so a client reads it from the audit trail or the usage report.

```xml
<dependency>
  <groupId>io.github.jamal-akhras</groupId>
  <artifactId>fennas-client</artifactId>
  <version>0.1.0</version>
</dependency>
```

The OpenAI and Anthropic Java SDKs are optional dependencies of
`fennas-client`, so add the one you use. These are the versions the library
is built and tested with:

```xml
<dependency>
  <groupId>com.openai</groupId>
  <artifactId>openai-java</artifactId>
  <version>4.106.0</version>
</dependency>
<dependency>
  <groupId>com.anthropic</groupId>
  <artifactId>anthropic-java</artifactId>
  <version>3.9.0</version>
</dependency>
```

The classes are in the package `io.github.jamalakhras.fennas.client`, with
no hyphen.

```ts
import { openai } from 'fennas/openai';
import { receipt, refusal } from 'fennas';

const client = openai();
const { data, response } = await client.chat.completions
  .create({ model: 'qwen3', messages })
  .withResponse();
console.log(receipt(response).traceId);
```

```java
import com.openai.client.OpenAIClient;
import com.openai.errors.OpenAIServiceException;
import io.github.jamalakhras.fennas.client.FennasOpenAI;

OpenAIClient client = FennasOpenAI.builder().build();
try {
    client.chat().completions().create(params);
} catch (OpenAIServiceException e) {
    FennasOpenAI.refusal(e).ifPresent(why -> log.warn("{} {}", why.code(), why.traceId()));
}
```
