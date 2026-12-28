<h1>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/images/fennas-dark.svg">
    <img alt="Fennas" src="docs/images/fennas-light.svg" width="420">
  </picture>
</h1>

[![ci](https://github.com/Jamal-Akhras/fennas/actions/workflows/ci.yml/badge.svg)](https://github.com/Jamal-Akhras/fennas/actions/workflows/ci.yml)
[![codeql](https://github.com/Jamal-Akhras/fennas/actions/workflows/codeql.yml/badge.svg)](https://github.com/Jamal-Akhras/fennas/actions/workflows/codeql.yml)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/Jamal-Akhras/fennas/badge)](https://scorecard.dev/viewer/?uri=github.com/Jamal-Akhras/fennas)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

**A policy and audit gateway for LLM traffic.** Fennas sits between your
applications and model providers. For every request it decides whether it may
go, where it may go and what it may cost, and it records that decision in a
signed audit trail that shows when a record has been changed or removed.

It is built for teams that have to answer four questions about any model call:
what was sent, who sent it, what it cost, and why it was allowed.

> **Status: 0.1.0, the first release.**
> The development tree is preparing [0.2.0](docs/releases/0.2.0.md).

![The Fennas console showing live calls](docs/images/console.png)

- [How a request goes](#how-a-request-goes)
- [What it does](#what-it-does)
- [How it is built](#how-it-is-built)
- [Why Fennas, and its limits](#why-fennas-and-its-limits)
- [Quickstart](#quickstart)
- [Client libraries](#client-libraries)
- [The console](#the-console)
- [Inside a Spring Boot application](#inside-a-spring-boot-application)
- [Operating it](#operating-it)
- [Where things are](#where-things-are)
- [Building](#building)
- [Documentation](#documentation)

## How a request goes

```mermaid
flowchart TB
    app["Your application"] --> auth
    subgraph fennas["Fennas"]
        auth["Authenticate the tenant key"] --> review["Review the request"]
        review --> guards["Guards"]
        guards --> redact["Redact personal data"]
        redact --> reserve["Reserve budget"]
        reserve --> intent["Record the intent in the audit trail"]
        intent --> send["Call the provider, with fallback"]
        restore["Restore redacted values"] --> settle["Settle the budget"]
        settle --> outcome["Record the outcome"]
    end
    send -->|"request"| provider["Model provider"]
    provider -->|"answer"| restore
    auth & review & guards & redact & reserve & intent -.-> refused["Refused with the reason, in the SDK's own error format"]
```

A request that breaks a rule leaves by the dotted line. The steps are in
[the design](docs/DESIGN.md#3-request-lifecycle).

## What it does

- **Your SDKs, unchanged.** It serves the OpenAI chat completions API and the
  Anthropic messages API, so an SDK connects by changing its base URL.
  Requests are forwarded in their own format, and streams are relayed as they
  arrive ([ADR 0005](docs/adr/0005-forward-requests-in-their-own-format.md)).
- **Tenants, keys and data classes.** Each application gets a tenant with its
  own hashed keys, its own models and a data class that decides which regions
  its requests may reach. Guards fail closed.
- **Only reviewed requests leave.** Fields, tools and content are checked
  against an allowlist, and a `tool-names` guard can refuse tools by name
  ([ADR 0008](docs/adr/0008-harden-the-request-path.md),
  [ADR 0024](docs/adr/0024-refuse-tools-by-name.md)).
- **Redaction and secret refusal.** A policy can replace emails, card numbers,
  IBANs and more before a request leaves and put them back in the answer, and
  refuse secrets ([ADR 0012](docs/adr/0012-redact-personal-data.md)). In the
  0.2.0 candidate, native image OCR is an experimental beta, off by default
  and for trusted inputs only. Covering a detected image value also requires
  the policy's separate `cover-images` opt-in. OCR can miss values; neither
  setting guarantees a sensitive image is blocked. The bundled reader refuses
  PDFs that require inspection without parsing them. See
  [how to enable the beta](docs/deploy.md#experimental-image-ocr-beta).
- **Budgets with exact money.** The most a call can cost is reserved first and
  settled from reported usage, in integer nano-units, with prices from a
  reviewed catalog ([ADR 0006](docs/adr/0006-budget-reservations.md),
  [ADR 0009](docs/adr/0009-price-catalog.md)).
- **Recoverable client attempts (0.2.0 candidate).** A caller can supply an
  attempt UUID and a separate idempotency key. After a lost response, a
  tenant-scoped read-only key can [look up the receipt](docs/api/receipts.md)
  without an admin token, signing secret or access to the gateway's files.
- **Limits and fallback.** Rate limits per tenant, concurrency limits per
  provider, and fallback models with a circuit breaker
  ([ADR 0015](docs/adr/0015-tenant-rate-limits.md),
  [ADR 0016](docs/adr/0016-provider-fallback.md)).
- **A tamper-evident audit trail.** With audit enabled, intents are accepted
  before the provider is called; sync mode waits for durable storage. Records
  form Merkle trees signed with Ed25519, and `audit verify`
  names the batch that no longer matches ([ADR 0007](docs/adr/0007-audit-trail.md)).
- **Calls per person** through a user header, recorded as an HMAC, and
  **guards you can try** with `mode: monitor`
  ([ADR 0023](docs/adr/0023-attribute-calls-to-a-user.md),
  [ADR 0022](docs/adr/0022-shadow-mode.md)).
- **Metrics, traces and a Grafana dashboard,** a console, a Spring Boot
  starter, client libraries for Python, TypeScript and Java, and a non-root
  image on a distroless base.

The full list is in [what works today](docs/features.md).

## How it is built

- **Decisions are written down,** with [an index](docs/adr/README.md) of which
  are built.
- **A framework-free core.** [An architecture test](fennas-core/src/test/java/io/github/jamalakhras/fennas/core/ArchitectureTest.java)
  fails the build if `fennas-core` uses more than the JDK and JSpecify.
- **Mutation testing on the core:** the build fails below a mutation score of
  85 and coverage of 90 ([`pom.xml`](fennas-core/pom.xml)).
- **Coverage floors** of 90% of lines and 85% of branches, or a module's own,
  in the [root `pom.xml`](pom.xml).
- **Property-based tests** (jqwik) check money against `BigDecimal`, redaction
  and restore, Merkle trees and proofs, the audit encoding and tampering with a
  trail ([core's tests](fennas-core/src/test/java/io/github/jamalakhras/fennas/core)).
- **The admin API contract is generated from the code,** and the build fails
  when [the checked-in copy](docs/api/admin-openapi.json) is out of date.
- **The release workflow** pins every action to a commit, builds SBOMs and
  signed build provenance, and publishes to PyPI and npm without a stored
  token ([workflow](.github/workflows/release.yml)).

## Why Fennas, and its limits

Fennas is for teams that have to show, afterwards, what was sent, who sent
it, what it cost and why it was allowed: policy checks before a call leaves, a
tamper-evident audit trail and budgets in exact money, run by you, in Java. It
is not an agent framework, prompt management or an evaluation platform, and it
does not translate between provider formats. If you need something else,
another gateway may suit you better. Compare what each documents and measures.

Limits in 0.1.0:

- **One node.** Policy, budgets, limits and live data are in memory, and
  nothing is shared between instances ([design](docs/DESIGN.md#7-storage)).
- **No TLS on its own ports.** Put a TLS-terminating proxy in front
  ([operating it](docs/operations.md)).
- **Chat completions and messages only.** Responses, embeddings and MCP are
  planned.
- **Personal data is found by pattern,** so a value written in words gets
  through, and so does a password or a key with no fixed start.
- **One admin token,** with no read-only role yet.
- **A first performance baseline only.** It measured 0.1.0 on one machine, one
  request at a time
  ([report](docs/performance/2026-12-05/README.md)). Throughput under load is
  not measured yet.

## Quickstart

You need Java 25, and a model server that speaks the OpenAI API. This example
uses [Ollama](https://ollama.com) on its default port, with `qwen3:8b` pulled.
For OpenAI or Anthropic, change the config after step 2 as in
[a hosted provider](docs/configuration.md#a-hosted-provider).

**1. Download the server** from the
[latest release](https://github.com/Jamal-Akhras/fennas/releases/latest),
saved as `fennas.jar`:

```bash
curl -L -o fennas.jar https://github.com/Jamal-Akhras/fennas/releases/download/v0.1.0/fennas-0.1.0.jar
alias fennas='java -XX:+ExitOnOutOfMemoryError -jar fennas.jar'
```

On Windows, in PowerShell:

```powershell
curl.exe -L -o fennas.jar https://github.com/Jamal-Akhras/fennas/releases/download/v0.1.0/fennas-0.1.0.jar
function fennas { java -XX:+ExitOnOutOfMemoryError -jar fennas.jar @args }
```

**2. Create a config and its secrets.**

```bash
fennas init
```

- **`fennas.yaml`** is ready for Ollama with `qwen3:8b`, and holds no secrets
  ([what is in it](docs/configuration.md#the-config-fennas-init-writes)).
- **`fennas.env`** holds the audit keys, an admin token, and the line that
  lets the console change `fennas.yaml`. Only you can read it, and `init`
  never overwrites it. Keep it out of version control and back it up.
- **The API key** for the tenant `my-app` is printed once.

**3. Start Fennas** with the secrets in its environment:

```bash
set -a; . ./fennas.env; set +a
fennas
```

On Windows, in PowerShell:

```powershell
Get-Content fennas.env | ForEach-Object { $name, $value = $_ -split '=', 2; Set-Item "env:$name" $value }
fennas
```

The console is at `http://127.0.0.1:8081/console/`; sign in with the admin
token from `fennas.env`. Remove the `FENNAS_ADMIN_EDITS` line from
`fennas.env` to keep `fennas.yaml` read-only.

Leave it running. Steps 4 and 5 are for a second terminal in the same folder,
where `fennas` has to be defined again as in step 1.

**4. Call it** with the OpenAI SDK (`pip install openai`), using the tenant
key:

```python
from openai import OpenAI

client = OpenAI(base_url="http://localhost:8080/v1", api_key="fen_…")
reply = client.chat.completions.create(
    model="qwen3", messages=[{"role": "user", "content": "Say hello"}]
)
print(reply.choices[0].message.content)
```

A request that breaks a rule is refused in the SDK's own error format, with
the reason, and each response carries an `X-Fennas-Trace-Id` header that
matches its audit records.

**5. Verify the audit trail** with the `audit.publicKey` from `fennas.yaml`.
The output will look like this:

```console
$ fennas audit verify --public-key MCowBQYDK2VwAyEA… audit
Checked 2 records in 2 sealed batches.
The last batch is 2, sealed at 2026-11-02T14:03:12.100Z with root 9f2c….
The audit trail is intact.
```

Edit any recorded field and run it again: verification fails and names the
batch that no longer matches.

### With Docker

Each version is published as `ghcr.io/jamal-akhras/fennas:<version>` for
amd64 and arm64. [Deploying](docs/deploy.md) has the commands that create the
config and run the image, with the Windows versions, how to check an image's
signed build record, and a systemd service.

## Client libraries

The libraries give you the official OpenAI or Anthropic client already
pointed at Fennas. In Python, `pip install "fennas[openai]"` installs the
library, which reads `FENNAS_BASE_URL` and `FENNAS_API_KEY`:

```python
import fennas

client = fennas.openai(data_class="confidential", user="u-17")
raw = client.chat.completions.with_raw_response.create(
    model="qwen3", messages=[{"role": "user", "content": "Say hello"}]
)
print(fennas.receipt(raw).trace_id)
```

- **TypeScript:** `npm install fennas openai`, then
  `openai()` from `fennas/openai`.
- **Java:** `io.github.jamal-akhras:fennas-client`, then
  `FennasOpenAI.builder()`.

Each also reads a call's receipt and why Fennas refused one
([the libraries](docs/client-libraries.md)). You don't need them: the base URL
works on its own.

## The console

Open `http://127.0.0.1:8081/console/` and paste the admin token. You see calls
flow from tenants through their rules to providers, the audit trail drawn as
Merkle trees with proofs checked in your browser, usage and the running config.
With edits on, it can switch a guard between `enforce` and `monitor`, set a
budget, and create or revoke a key, each after showing the YAML that changes
([the console](docs/console.md)).

## Inside a Spring Boot application

The same gateway runs inside a Spring Boot 4.1 application on Spring MVC, with
one dependency and a config file
([ADR 0021](docs/adr/0021-spring-boot-starter.md)):

```xml
<dependency>
  <groupId>io.github.jamal-akhras</groupId>
  <artifactId>fennas-spring-boot-starter</artifactId>
  <version>0.1.0</version>
</dependency>
```

[The starter](docs/spring-boot-starter.md) has the setup and its limits.

## Operating it

Port 8080 serves the gateway API, 8081 the admin API and the console, and 9090
health probes and Prometheus metrics. All three listen on loopback unless
`FENNAS_ADDRESS`, `FENNAS_ADMIN_ADDRESS` or `FENNAS_METRICS_ADDRESS` says
otherwise; the image sets all three to `0.0.0.0`. The metrics name your tenants
and models and show their spend, with no authentication, so publish 9090 only
to your scraper. [Operating Fennas](docs/operations.md) has the rest, and a
[Grafana dashboard](docs/grafana/fennas.json) is included.

## Where things are

The gateway's request path is in the starter, and the server is a thin
application around it. [The design](docs/DESIGN.md#2-modules) has more.

| Folder | What it is | Published |
|---|---|---|
| `fennas-core` | Policy pipeline, guards, money, redaction and the audit trail, with no framework | Maven Central |
| `fennas-providers` | The OpenAI and Anthropic wire formats | Maven Central |
| `fennas-spring-boot-starter` | The gateway itself: the endpoints, the request path, budgets, audit sink and metrics, as Spring Boot auto-configuration | Maven Central |
| `fennas-server` | The admin API, the CLI and the image, around the starter | Release jar and `ghcr.io/jamal-akhras/fennas` |
| `fennas-console` | The web console, built into static files inside the server jar | With the server |
| `fennas-test-support` | A fake provider for the other modules' tests | No |
| `clients/java` | The Java client library | Maven Central |
| `clients/python` | The Python client library | PyPI |
| `clients/typescript` | The TypeScript client library | npm |
| `docs` | The documentation, decision records and the admin API contract | No |
| `scripts` | [Maintainer scripts](scripts/README.md) | No |

## Building

Requires JDK 25. The Maven Wrapper downloads and verifies Maven itself, and
the build downloads a pinned Node into `fennas-console/target`, checks its
checksum and installs the console's packages from the committed lockfile with
`npm ci --ignore-scripts`. You don't install Node.

```bash
./mvnw -DskipTests install                    # the server jar in fennas-server/target
./mvnw -pl fennas-server jib:dockerBuild -Djib.from.platforms=linux/amd64   # the image, locally
./mvnw verify                                 # formatting, Error Prone, NullAway, tests, coverage, API contract
./mvnw -pl fennas-core -Pmutation verify    # mutation testing on core
./mvnw -Psbom package                         # CycloneDX SBOM in target/bom.json
```

The core module depends only on the JDK and JSpecify, compiles for Java 21,
and is mutation tested. The checks the build enforces are listed under the
[quality bar](docs/DESIGN.md#12-quality-bar). Working on the console or the
libraries is covered in [CONTRIBUTING.md](CONTRIBUTING.md).

## Documentation

[docs/README.md](docs/README.md) lists everything. The main pages:

- [What works today](docs/features.md) and [configuration](docs/configuration.md)
- [Design](docs/DESIGN.md) and the [architecture decision records](docs/adr/README.md)
- [Deploying](docs/deploy.md) and [operating](docs/operations.md)
- [Performance baseline](docs/performance/2026-12-05/README.md): provider throughput and gateway deployment overhead
- [The client libraries](docs/client-libraries.md), [the starter](docs/spring-boot-starter.md) and [the console](docs/console.md)
- [Claude Code through Fennas](docs/integrations/claude-code.md)
- [Threat model](docs/threat-model.md) and [versioning](docs/versioning.md)
- [Admin API contract](docs/api/admin-openapi.json)
- [Contributing](CONTRIBUTING.md) · [Security policy](SECURITY.md) · [Changelog](CHANGELOG.md)

## License

[Apache License 2.0](LICENSE).
