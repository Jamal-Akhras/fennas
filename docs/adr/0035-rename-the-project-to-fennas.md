# ADR 0035: Rename the project to Fennas

Date: 2026-12-01 · Status: Accepted, amends
[ADR 0031](0031-client-libraries-wrap-the-official-sdks.md) and
[ADR 0033](0033-publish-the-client-libraries.md)

## Context

The project was called Tollgate, and nothing has been released yet. The name
`tollgate` on PyPI and on npm belongs to another project in a neighbouring
space: a policy tool for AI agents. That forced two workarounds. The packages
became `tollgate-client` (ADR 0031), and then the Python import became
`tollgate_client`, because both projects installed a package called
`tollgate` (ADR 0031, ADR 0033).

A rename after the first release would be a breaking change in every
registry, and in the config, the headers and the metrics. Before it, it costs
a find and replace.

## Decision

The project is **Fennas**, the Sindarin word for "gateway" or "doorway", from
Gandalf's words at the Doors of Durin in *The Lord of the Rings*.

- **Repository:** `Jamal-Akhras/fennas`.
- **Maven:** the group stays `io.github.jamal-akhras`. The artifacts are
  `fennas-parent`, `fennas-core`, `fennas-providers`,
  `fennas-spring-boot-starter` and `fennas-client`. The Java packages are
  `io.github.jamalakhras.fennas...`.
- **Image and jar:** `ghcr.io/jamal-akhras/fennas` and `fennas-<version>.jar`.
- **Python:** the PyPI package `fennas`, imported as `fennas`.
- **TypeScript:** the npm package `fennas`, with `fennas/openai` and
  `fennas/anthropic`.
- **Configuration:** `fennas.yaml`, the secrets file `fennas.env`, the
  variables `FENNAS_*` and the command `fennas`.
- **On the wire:** the headers `X-Fennas-*` and the metrics `fennas_*`.
- **API keys** start with `fen_`. They started with `tg_`.

## Alternatives considered

- **Keep Tollgate, with suffixed names.** It works, and it is what ADR 0031
  and ADR 0033 did. But every install line and import differs from the
  project's name, and a lookalike package stays one typo away.
- **Rename after the first release.** Every user would have to change their
  config, headers, dashboards and dependencies, and the old packages would
  stay on the registries.

## Consequences

- **Nothing published is affected,** because nothing was published.
- **The name was free** on PyPI, npm and Maven Central on the day of the
  decision, so the packages need no suffix and the Python import matches the
  package.
- **The word was coined by Tolkien.** The owner accepts that.
- **Earlier records read "Fennas" throughout,** except where ADR 0031 and
  ADR 0033 record the naming decisions as they were made. Each has a dated
  amendment that points here.
