# Versioning

Fennas uses [Semantic Versioning](https://semver.org/spec/v2.0.0.html), and
the [changelog](../CHANGELOG.md) follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Until 1.0.0, minor
versions may change the extension interfaces. This page says what each part of
Fennas promises under that rule, and where nothing is promised yet.

| Part | What the version number promises |
|---|---|
| **The gateway HTTP API** | The error codes are part of the contract from 0.1.0. A new code may be added in a minor version, and a code is not renamed or reused ([ADR 0032](adr/0032-say-the-error-code-in-a-header.md)). Nothing more is promised before 1.0. |
| **The admin API** | Its OpenAPI document, [`docs/api/admin-openapi.json`](api/admin-openapi.json), is generated from the code, and the build fails when the two disagree, so a change is always a reviewed commit ([ADR 0004](adr/0004-studio-and-admin-api.md)). That makes a change visible, not impossible: no promise is made that a route stays the same before 1.0. |
| **The config file** | No promise yet. Read the changelog before upgrading. |
| **The audit trail format** | A change to the encoding is a new version of it, and `audit verify` keeps verifying every version Fennas has written ([ADR 0007](adr/0007-audit-trail.md)). A trail written by an earlier release can still be verified. |
| **The price catalog** | It ships with each release, and nothing is fetched at runtime ([ADR 0009](adr/0009-price-catalog.md)). Prices change from release to release. |
| **The Java libraries** | `fennas-core`, `fennas-providers` and `fennas-spring-boot-starter` are on Maven Central. The starter's public types are `Gateway`, its reload result, the config and usage classes the CLI uses, and the `fennas.*` settings. Its other public classes are public for the server or for the starter's own packages, and carry no promise. Until 1.0 these may change between minor versions, and so may core's extension interfaces ([ADR 0021](adr/0021-spring-boot-starter.md)). `fennas-test-support` is not published. |
| **The client packages** | The Python and npm packages `fennas`, and the Java artifact `fennas-client`, have the gateway's version and are released by the same tag. A library works with a gateway of its own minor version or a later one. Until 1.0, nothing more is promised. Each names the vendor SDK versions it was tested with ([ADR 0033](adr/0033-publish-the-client-libraries.md)). |
| **The console** | It is part of the server jar and has no version of its own. |

## Fixes

Security fixes are made for the latest minor version, currently 0.1
([the security policy](../SECURITY.md)).

## Planned

A check of the extension interfaces for breaking changes, from the first
release, is on the [design](DESIGN.md#12-quality-bar)'s list and is not in the
build yet.
