# Operator automation

These commands are part of the standalone Fennas JAR. They run from
PowerShell or another shell without a service wrapper, client SDK, or
Actuator shutdown endpoint.

## Machine output

The commands below print one JSON object to stdout:

```json
{"schema_version":1,"command":"readiness","status":"ok","code":null,"data":{}}
```

`data` holds the command result when available. A failed command provides a
stable `code`; an HTTP failure also includes `data.http_status`.
Use the process exit code, then inspect the fields rather than parsing
human-readable messages:

| Exit | Meaning |
| --- | --- |
| 0 | Provisioned, ready, audit verified, receipt found, or stop accepted |
| 1 | The requested operation did not succeed; see `code` and any details |
| 2 | Invalid arguments or missing/unreadable credentials |

In PowerShell read `$LASTEXITCODE` immediately after the command. Existing
human-readable forms of provisioning and audit verification are unchanged.

## Provision

```powershell
java -jar fennas.jar init --json .\gateway
java -jar fennas.jar keys create --json --tenant my-app --scope receipts --out .\my-app.receipts.key
java -jar fennas.jar audit keys create --json --out .\rotated-audit.env
```

- JSON initialization writes the config, an owner-only `fennas.env` with
  server secrets, and an owner-only `fennas-tenant.key` with the default
  tenant's inference credential.
- Machine key creation writes the bearer key only to `--out`; stdout
  contains the key ID, tenant, scope, and SHA-256 config hash. Add those
  fields to the config's `keys` list and reload via the admin API. Use
  `receipts` for a reconciler and the default `inference` for model calls.
- Machine audit key creation writes the signing and HMAC secrets only to
  `--out`; stdout contains the public key and its ID. Distribute the
  public key to verifiers out of band.

The private-file commands do not replace existing files. They require a
filesystem supporting POSIX permissions or Windows ACLs. Use a directory
controlled by the running operator. Do not put the generated files or the
admin token into source control.

## Readiness, verification, and reconciliation

```powershell
java -jar fennas.jar readiness --url http://127.0.0.1:8081
java -jar fennas.jar audit verify --json --public-key $PinnedAuditKey .\gateway\audit
java -jar fennas.jar reconcile --url http://127.0.0.1:8080 --request-id $RequestUuid --key-file .\my-app.receipts.key
```

`readiness` reads `FENNAS_ADMIN_TOKEN` from the process environment and
calls `GET /admin/v1/operations/readiness` on the existing admin port. It
reports not ready once drain starts or a configured audit writer is
unhealthy. An instance with intentionally disabled auditing can be
inference-ready; a receipt-dependent deployment must also require
`data.receipts_enabled: true`.

`audit verify` checks local trail files against the supplied Ed25519 public
key and reports counts, the key ID, and the last seal if present. The
command verifies against the provided pin; use the
[receipt verification procedure](./receipts.md#verifying-a-checkpoint) with
the appropriate historical pins for individual receipts across key
rotation.

`reconcile` uses a tenant receipt-only key, from `--key-file` or the
`FENNAS_RECEIPT_KEY` environment variable. Give it either `--request-id`
or `--trace-id`. It returns the public receipt in `data`, without
retrieving an answer or dispatching to a model. Fetching a receipt does not
verify its proofs; independently check the pinned keys and signed
checkpoints as described in the [receipts API](./receipts.md).

The HTTP commands do not follow redirects; use a direct origin without a
path, query, or userinfo. Plain HTTP is accepted only on
`127.0.0.1` or `[::1]`. Use HTTPS with a trusted certificate for
other hosts.

## Drain and stop

```powershell
java -jar fennas.jar stop --url http://127.0.0.1:8081 --timeout-seconds 120
```

`stop` uses `FENNAS_ADMIN_TOKEN` and calls the authenticated
`POST /admin/v1/operations/stop` route on the admin port. The gateway
marks itself not ready, stops new inference admission, and waits for
already-admitted work. Tenant receipt reads are still available while
the application is draining.

The deadline defaults to 60 seconds (allowed range 1–300). If drain does
not complete, the command exits 1 with `drain_incomplete` and the
instance stays running in drain mode. Retry the stop when existing
work has settled. A successful result has `data.drained: true` and
`data.state: "stopping"`: the daemon has scheduled graceful shutdown
and will close the audit writer to seal its final batch. Wait for the
process to exit before starting another writer on that directory.

This is a cross-platform stop command; it does not install or register a
Windows Service.
