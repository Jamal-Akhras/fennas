# Documentation

Start with the [README](../README.md) for what Fennas is and the quickstart.

## Using Fennas

- [What works today](features.md): implemented features, with links to the decisions behind them.
- [Configuration](configuration.md): `fennas.yaml`, the config `fennas init` writes, a hosted provider, reloads and edits.
- [Deploying](deploy.md): the Docker image and a systemd service.
- [Operating](operations.md): ports, who can connect, metrics, traces, the admin token, reloads, usage and budgets, audit modes.
- [The console](console.md): the web app on the admin port, signing in and editing config.
- [The client libraries](client-libraries.md): for Python, TypeScript and Java.
- [Inside a Spring Boot application](spring-boot-starter.md): the starter.
- [Claude Code through Fennas](integrations/claude-code.md): pointing a coding agent at Fennas. Integrations of other tools will go in the same folder.

## Reference

- [Performance baseline](performance/2026-12-05/README.md): OpenAI, local-model and fixed-provider measurements, raw data and reproduction commands.
- [Design](DESIGN.md): purpose, modules, request lifecycle, audit, money, quality bar and roadmap.
- [Threat model](threat-model.md): what Fennas protects, from whom, and what it does not protect against.
- [Versioning](versioning.md): what the version number promises for each part, and where nothing is promised yet.
- [Architecture decision records](adr/README.md): one record for each decision with lasting consequences, and the index of what is built.
- [Admin API contract](api/admin-openapi.json): the OpenAPI 3.1 document of the admin API. It is generated from the code, checked in CI, and served by a running server at `/v3/api-docs/admin` on the admin port.
- [Grafana dashboard](grafana/fennas.json): calls, refusals, spend, budgets, tokens, provider latency, fallbacks and calls in flight, from Fennas's Prometheus metrics. In Grafana, go to Dashboards, then New, then Import, upload the file and pick your Prometheus data source. The tenant, model and provider filters fill in from the metrics.

## The project

- [Contributing](../CONTRIBUTING.md)
- [Security policy](../SECURITY.md)
- [Changelog](../CHANGELOG.md)
- [Preparing 0.2.0](releases/0.2.0.md): release gates, upgrade notes and publication steps.
