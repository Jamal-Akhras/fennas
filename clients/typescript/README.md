# fennas

The official OpenAI and Anthropic clients for Node, already pointed at a
[Fennas](https://github.com/Jamal-Akhras/fennas) gateway. Fennas is a
policy and audit gateway for LLM traffic.

```sh
npm install fennas openai
npm install fennas @anthropic-ai/sdk
```

Install the SDK you use; both are optional peer dependencies. Node 22 or later.

```ts
import { openai } from 'fennas/openai';

const client = openai();
const reply = await client.chat.completions.create({ model: 'qwen3', messages });
```

The gateway address is the `baseURL` option, then `FENNAS_BASE_URL`, then
`http://localhost:8080`. The key is the `apiKey` option, then
`FENNAS_API_KEY`. `anthropic()` from `fennas/anthropic` works the
same way. `dataClass` and `user` options are sent with every call. The user
goes in `X-Fennas-User`, and is recorded when the tenant's `userHeader`
names that header.

## Headers

For one call, `headers()` builds the headers, and `dryRun` asks for a cost
estimate without calling the model. Costs and dry runs are for tenants with
`showCosts: true`:

```ts
import { headers } from 'fennas';

await client.chat.completions.create(
  { model: 'qwen3', messages },
  { headers: headers({ dryRun: true }) },
);
```

## Receipt

`receipt(response)` reads what Fennas said about a call: `traceId`, `cost`,
`costMax` and `outputLimited`. The two costs are `undefined` unless the tenant
has `showCosts: true`. Get the response with `.withResponse()`:

```ts
import { receipt } from 'fennas';

const { response } = await client.chat.completions
  .create({ model: 'qwen3', messages })
  .withResponse();
console.log(receipt(response).traceId);
```

## Refusal

`refusal(error)` reads why Fennas refused a call from the SDK's error: `code`,
`message`, `status`, `traceId` and `retryAfter`. It returns `undefined` for an
error that didn't come from Fennas.

```ts
import { refusal } from 'fennas';

try {
  await client.chat.completions.create({ model: 'qwen3', messages });
} catch (error) {
  const why = refusal(error);
  if (why) {
    console.log(why.code, why.traceId);
  }
}
```

The library retries nothing, logs nothing and decides nothing: a call made
without it gets the same guards, budget and audit.

## More

Source, documentation and the gateway itself: https://github.com/Jamal-Akhras/fennas

The client libraries are described in
https://github.com/Jamal-Akhras/fennas/blob/main/docs/client-libraries.md

Licensed under the Apache License 2.0:
https://github.com/Jamal-Akhras/fennas/blob/main/LICENSE
