# Architecture decision records

Each record explains one decision with lasting consequences: the context, what
was decided, what else was considered, and what follows from it. A record that
is accepted is not always built yet; the last column says what is built. "Yes"
means in 0.1.0. The status column repeats the header of each record. A
record that amends another names it, and the other may not name it back.

| ADR | Decision | Status | Built |
|---|---|---|---|
| [0001](0001-runtime-and-build.md) | Runtime and build | Accepted | Yes |
| [0002](0002-module-boundaries.md) | Module boundaries | Accepted | Yes |
| [0003](0003-money-representation.md) | Money as integer nano-units | Accepted | Yes |
| [0004](0004-studio-and-admin-api.md) | An API-first admin surface with a server-rendered Studio | Accepted, amended by [ADR 0025](0025-console-as-a-static-app.md) and [ADR 0029](0029-config-in-the-console.md) | The admin API and its OpenAPI contract. Studio is not built: the console replaces it ([ADR 0025](0025-console-as-a-static-app.md)) |
| [0005](0005-forward-requests-in-their-own-format.md) | Forward requests in their own format | Accepted, amended by [ADR 0008](0008-harden-the-request-path.md) | Yes |
| [0006](0006-budget-reservations.md) | Budget reservations | Accepted, amended by [ADR 0008](0008-harden-the-request-path.md) and [ADR 0009](0009-price-catalog.md) | Yes |
| [0007](0007-audit-trail.md) | A signed, batch-chained audit trail | Accepted, amended by [ADR 0009](0009-price-catalog.md), [ADR 0019](0019-mcp-through-fennas.md), [ADR 0022](0022-shadow-mode.md), [ADR 0023](0023-attribute-calls-to-a-user.md) and [ADR 0028](0028-audit-trail-through-the-admin-api.md) | Yes |
| [0008](0008-harden-the-request-path.md) | Harden the request path | Accepted, amended by [ADR 0010](0010-streaming.md), [ADR 0036](0036-check-every-string-in-a-request.md) and [ADR 0038](0038-read-images-and-pdfs.md) | Yes |
| [0009](0009-price-catalog.md) | A reviewed price catalog | Accepted | Yes |
| [0010](0010-streaming.md) | Streaming | Accepted | Yes |
| [0011](0011-report-costs.md) | Report costs | Accepted | Yes |
| [0012](0012-redact-personal-data.md) | Redact personal data | Accepted, amended by [ADR 0036](0036-check-every-string-in-a-request.md), [ADR 0038](0038-read-images-and-pdfs.md), [ADR 0039](0039-take-secret-patterns-from-a-maintained-rule-set.md) and [ADR 0040](0040-find-dates-of-birth-addresses-and-labelled-names-without-a-model.md) | Yes |
| [0013](0013-custom-detectors.md) | Detectors of your own | Accepted, amended by [ADR 0039](0039-take-secret-patterns-from-a-maintained-rule-set.md) and [ADR 0040](0040-find-dates-of-birth-addresses-and-labelled-names-without-a-model.md) | Yes |
| [0014](0014-measure-performance.md) | Measure provider performance and gateway overhead separately | Accepted | A first harness and report for 0.1.0; the fuller suite is planned |
| [0015](0015-tenant-rate-limits.md) | Tenant rate limits | Accepted | Yes |
| [0016](0016-provider-fallback.md) | Provider fallback | Accepted | Yes |
| [0017](0017-metrics-traces-and-usage.md) | Metrics, traces and usage | Accepted, amended by [ADR 0023](0023-attribute-calls-to-a-user.md) and [ADR 0027](0027-live-data-for-the-console.md) | Yes |
| [0018](0018-responses-and-embeddings.md) | The Responses API and embeddings | Accepted | No |
| [0019](0019-mcp-through-fennas.md) | MCP tool calls through Fennas | Accepted, amended 2026-12-07 | No |
| [0020](0020-agent-clients-and-skills.md) | Agent clients and skills | Accepted | Claude Code only |
| [0021](0021-spring-boot-starter.md) | A Spring Boot starter that embeds the gateway | Accepted | Yes |
| [0022](0022-shadow-mode.md) | Shadow mode for guards | Accepted, amends [ADR 0007](0007-audit-trail.md) | Yes |
| [0023](0023-attribute-calls-to-a-user.md) | Attribute calls to a user | Accepted, amends [ADR 0007](0007-audit-trail.md) and [ADR 0017](0017-metrics-traces-and-usage.md) | Yes |
| [0024](0024-refuse-tools-by-name.md) | Refuse tools by name | Accepted | Yes |
| [0025](0025-console-as-a-static-app.md) | The console is a static app on the admin port | Accepted, amends [ADR 0004](0004-studio-and-admin-api.md) | Yes: the `fennas-console` module, served at `/console/` with its security headers. Browser tests run in CI, and Dependabot and CodeQL cover npm |
| [0026](0026-console-sign-in.md) | Sign in to the console with the admin token | Accepted | Yes: the admin token, kept in the tab. The viewer token and `GET /admin/v1/session` come after 0.1.0 |
| [0027](0027-live-data-for-the-console.md) | Live data for the console comes from the audit trail | Accepted, amended 2026-11-26, amends [ADR 0017](0017-metrics-traces-and-usage.md) | Yes: `GET /admin/v1/live` and `/admin/v1/activity` |
| [0028](0028-audit-trail-through-the-admin-api.md) | Read and prove the audit trail through the admin API | Accepted, amends [ADR 0007](0007-audit-trail.md) | Yes: the audit routes and inclusion proofs. `audit prove` comes after |
| [0029](0029-config-in-the-console.md) | The console shows the config, and changes it only by rewriting the file | Accepted, amended 2026-11-16 and by [ADR 0037](0037-edit-the-rest-of-the-config-from-the-console.md), amends [ADR 0004](0004-studio-and-admin-api.md) | Yes: the config view and four edits (a guard's mode, a tenant's budget, create a key, revoke a key) when `FENNAS_ADMIN_EDITS=file` |
| [0030](0030-pause-a-tenant.md) | Pause a tenant | Accepted | No; it is built after 0.1.0 |
| [0031](0031-client-libraries-wrap-the-official-sdks.md) | Client libraries that wrap the official SDKs | Accepted | Yes |
| [0032](0032-say-the-error-code-in-a-header.md) | Say the error code in a header, and list Anthropic models | Accepted, amends [ADR 0005](0005-forward-requests-in-their-own-format.md) | Yes |
| [0033](0033-publish-the-client-libraries.md) | Build, test and publish the client libraries from this repo | Accepted, amends [ADR 0001](0001-runtime-and-build.md) | Yes |
| [0034](0034-in-process-java-mode.md) | An in-process mode for Java, after 0.1.0 | Accepted | No; decided after the 0.1.1 performance report |
| [0035](0035-rename-the-project-to-fennas.md) | Rename the project to Fennas | Accepted, amends [ADR 0031](0031-client-libraries-wrap-the-official-sdks.md) and [ADR 0033](0033-publish-the-client-libraries.md) | Yes |
| [0036](0036-check-every-string-in-a-request.md) | Check every string in a request, and refuse what Fennas cannot rewrite | Accepted, amends [ADR 0008](0008-harden-the-request-path.md) and [ADR 0012](0012-redact-personal-data.md), amended by [ADR 0038](0038-read-images-and-pdfs.md) and [ADR 0040](0040-find-dates-of-birth-addresses-and-labelled-names-without-a-model.md) | Yes, in 0.2.0 |
| [0037](0037-edit-the-rest-of-the-config-from-the-console.md) | Edit the rest of the config from the console, one small action at a time | Accepted, amends [ADR 0029](0029-config-in-the-console.md) | The diff, tenants and policies in 0.2.0; models and providers come in 0.2.1 |
| [0038](0038-read-images-and-pdfs.md) | Read images and PDFs | Accepted, amended 2026-12-09, amends [ADR 0008](0008-harden-the-request-path.md), [ADR 0012](0012-redact-personal-data.md) and [ADR 0036](0036-check-every-string-in-a-request.md) | Implemented for 0.2.0; release measurements remain in the [checklist](../releases/0.2.0.md) |
| [0039](0039-take-secret-patterns-from-a-maintained-rule-set.md) | Take secret patterns from a maintained rule set | Accepted, amends [ADR 0012](0012-redact-personal-data.md) and [ADR 0013](0013-custom-detectors.md) | Yes, in 0.2.0 |
| [0040](0040-find-dates-of-birth-addresses-and-labelled-names-without-a-model.md) | Find dates of birth, addresses and labelled names without a model | Accepted, amends [ADR 0012](0012-redact-personal-data.md), [ADR 0013](0013-custom-detectors.md) and [ADR 0036](0036-check-every-string-in-a-request.md) | No; it is built in 0.2.0 |
