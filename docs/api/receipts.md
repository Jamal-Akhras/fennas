# Tenant receipts API

Use these read-only routes on the regular Fennas gateway address. They
return evidence about attempts, not the original prompt or answer.
No client SDK, admin credential, signing secret, or audit-directory
access is needed.

## Credentials and identifiers

Issue a separate tenant key for reconciliation. With managed config
edits enabled, an admin can create one with
`POST /admin/v1/tenants/{tenant}/keys?scope=receipts` and the usual
`If-Match` header. With file-based provisioning, run
`fennas keys create --tenant <name>`, add its generated entry under
`keys` in the config, and add `scope: receipts` before loading it.
Deliver the generated key to the reconciler, not the calling application.
Store and rotate both credentials separately.

Receipt readers authenticate with `Authorization: Bearer <receipt-key>`.
A receipt key cannot call models, list models, or authenticate to the
admin API. A key with omitted `scope`, or `scope: inference`, cannot
read receipts. Results are restricted to the tenant of the key; there
is no tenant parameter or wildcard.

Use a fresh client-generated UUID in `X-Fennas-Request-Id` on each
logical inference attempt. Save it before making the HTTP request.
Fennas generates a different UUID, returned in `X-Fennas-Trace-Id`.
Use the client ID to reconcile an attempt when its response and trace
header were lost. A correlation ID is not an idempotency key; for
duplicate-dispatch protection also supply an `Idempotency-Key` when
making the original call. Do not generate a new idempotency key just
because a response was lost.

## Lookup

| Method and route | Input |
| --- | --- |
| `GET /v1/receipts/by-request/{uuid}` | Client request UUID |
| `GET /v1/receipts/by-trace/{uuid}` | Gateway trace UUID |
| `POST /v1/receipts/batch` | JSON body of at most 16 KiB, containing 1–100 lookups |

Batch lookup does not write anything. Each lookup must contain exactly
one of `request_id` and `trace_id`:

```json
{
  "lookups": [
    {"request_id": "8b322111-7c03-4096-b395-0d829f14d7c5"},
    {"trace_id": "e74dbfcb-52e8-453c-a6d0-9fc98233231a"}
  ]
}
```

Single lookups return the receipt on HTTP 200. Batch results use the
same order as the input; each entry in `results` has a `status`
(`found`, `not_found`, `expired`, or `unavailable`) and a
`receipt` or null.
For a single lookup:

| HTTP | Meaning |
| --- | --- |
| 400 | Malformed identifier or batch body |
| 401 | Missing, invalid, or wrong-scope tenant credential |
| 404 `receipt_not_found` | No retained evidence for the supplied identifier |
| 410 `receipt_expired` | The tenant's retained record is outside the lookup window |
| 413 | Batch body larger than 16 KiB |
| 503 `receipt_unavailable` | Receipt history is unavailable; no event is being attested |

By default, lookup has no additional time limit on retained records. Set
the optional positive Spring property `fennas.receipts.lookup-retention`
(for example `30d`) to limit visibility from the claim's timestamp. At
that age, a lookup of known evidence owned by the caller's tenant returns
410 without building or returning receipt proofs. This window limits lookup only: it
does not delete audit records or free an idempotency key for reuse.

The receipt index is bounded to 10,000 retained tracked attempts by
default. Set the positive integer Spring property
`fennas.receipts.max-indexed-attempts` to size it for the planned
workload and memory budget. At capacity, new tracked attempts are
refused before dispatch; existing receipt lookups and idempotent
replays remain available. Startup fails rather than silently dropping
evidence if the retained directory exceeds the configured capacity.
The lookup time limit does not free index slots. Do not delete history
to reset capacity while depending on its idempotency protection.

A missing, other-tenant, removed, or pre-receipt-format identifier
returns the same 404. The UUID does not carry a timestamp, and once
records are removed Fennas cannot establish whether the UUID ever existed.
If auditing is off, lookup returns 503. If the writer is known unhealthy,
retained evidence can still be returned with `audit_status: "unavailable"`;
a missing point lookup is then a 503, not a definitive not-found.
Neither absence nor a partial record means no dispatch, zero charge,
or permission to retry. All receipt responses set `Cache-Control: no-store`.

## Interpreting evidence

A receipt has `schema_version: 1`, `audit_status`, an `intent`
checkpoint, and the `latest` later checkpoint if one was recorded.
Read `latest.record` when present, otherwise `intent.record`.
The record contains the canonical `id` (trace UUID), optional
`requestId`, tenant, endpoint, UTC timestamp, `dryRun`, and per-attempt
`sequence`. `recovered: true` indicates the gateway read the attempt
back from durable history. A receipt is not an attempt replay or a
vendor invoice.

| Evidence field | Meaning |
| --- | --- |
| `admission` | `PENDING`, `ADMITTED`, `REFUSED`, or `ESTIMATE` |
| `dispatch` | `NOT_DISPATCHED` only when the record supports it; `DISPATCHED` or `UNKNOWN` otherwise |
| `result` | `PENDING`, `SUCCESS`, `FAILURE`, `UNKNOWN`, or `ESTIMATE` |
| `accounting` | `PENDING`, `ZERO`, `MEASURED`, `CONSERVATIVE`, or `UNKNOWN` |
| `failure` | Stable failure category or null; never upstream response text |
| `estimate`, `reserved`, `released`, `charge` | Distinct monetary values, or null when not established |
| `window`, `period` | UTC budget window start date and period, when known |

Amounts are objects such as `{"amount":"0.000012345","currency":"USD"}`.
Use exact decimal arithmetic. Amounts have a scale of at most nine
fractional places; null is not zero. A conservative charge can retain a
reservation without claiming knowledge of actual vendor usage. An intent
without a later checkpoint (or a latest result of `PENDING` or `UNKNOWN`)
does not attest the final disposition. Reconcile before retrying.

`retry_safety` is a convenience derived from the latest record, not a
separate signed assertion. `do_not_redispatch` reflects recorded
dispatch; `no_dispatch_attested` requires a sealed terminal failure or
estimate that explicitly records no dispatch. A connection refusal before
submission can provide that evidence. If the transport fails after possible
submission, observed HTTP headers establish dispatch; without headers
dispatch is unknown and retry safety is `inconclusive`. Verify the
checkpoint before trusting the attestation.
An identical idempotency-key replay can retrieve status without another
dispatch. Neither absent evidence nor a nonterminal checkpoint authorizes
making a fresh-key request.

## Operator charge adjustments

On the **admin port**, send
`POST /admin/v1/tenants/{tenant}/receipts/{traceId}/adjustments`
with the admin bearer token and `Content-Type: application/json`.
The trace is the gateway UUID, not the inference request UUID. Neither
tenant inference nor receipt credentials can make this write.
The body accepts exactly these five fields (at most 1 KiB):

```json
{
  "adjustment_id": "f5a5fb38-3ec0-46ec-9527-ab6942396162",
  "expected_current": "0.000012345",
  "corrected_total": "0.000011",
  "currency": "USD",
  "reason": "RECONCILIATION"
}
```

Amounts are nonnegative decimal strings with at most nine fractional
places, in the original charge's currency. This is a replacement total,
not a delta; it must differ from the expected amount. For the first correction, compare against the original
charge; for subsequent corrections, compare against the latest corrected
total. Use a new adjustment UUID per correction, but retry an uncertain
submission with the same UUID and values. A successful write or identical
retry returns HTTP 200 with that correction and its signed proof. HTTP 400
means invalid input, 404 means no retained receipt for that tenant and
trace, 409 means a stale expected amount, conflicting UUID, or ineligible
receipt, and 503 means the caller did not receive confirmation. A 503
or a lost HTTP response is **not** proof that the correction failed to
commit. Look up the receipt and reuse the same adjustment UUID and
amounts when retrying; do not issue a new correction to compensate for
missing evidence. The only reason is `RECONCILIATION`; arbitrary notes
and request content are not accepted.

A correction waits for in-flight inference for the affected tenant, not for
every tenant's streams. A busy tenant, a gateway-wide drain, or a budget
recount can still delay or refuse it. Retry an uncertain submission with
the original adjustment UUID.

Only a retained, admitted attempt with a known gateway charge and a
single authenticated outcome can be corrected. This includes a terminal
timeout or transport loss with a conservatively retained reservation even
when dispatch is unknown: correcting the charge does not establish whether
the provider received the request or whether retrying is safe. Fallback aggregates,
pending attempts, unknown charges, dry runs, and legacy unsealed records
are not eligible. When writing against a receipt sealed before
signing-key rotation, configure the old public key in
`audit.trustedPreviousPublicKeys` on the gateway.

Point and batch receipt lookups include an `adjustment` only when the
attempt has a retained correction. It carries the latest correction's
`record`, `seal_state`, `proof` and `seal`. Once verified, the effective
amount is `adjustment.record.correctedTotal`. Without a correction, use
the original checkpoint evidence. The original checkpoint and its
`charge` are unchanged; a correction does not retry inference, change
its result, or attest provider usage. It does not extend the tenant's
lookup window. Save any proof needed beyond the configured retention period.

## Verifying a checkpoint

Each checkpoint contains `record`, `seal_state`, and nullable `proof`
and `seal`. `pending` means the record is available but its batch
has not sealed; poll the same identifier. `unavailable` means the
gateway could not supply proof (for example, a recovered record from an
old unsealed batch), not that the record is invalid or
that an event with no record occurred. `sealed` means inclusion
material is attached; the reader still decides which public keys to
trust and verifies the bytes.

Pin the Ed25519 public key out of band. The operator can provide the
configured `audit.publicKey` (base64 of DER SubjectPublicKeyInfo).
Keep a trusted list of both old and new pins across Ed25519 signing-key
rotation; select the pin by `seal.key_id`, not by whatever key is
current when polling. Reject unknown key IDs until independently
provisioned. The ID is the first eight bytes of SHA-256 of the public
key's DER bytes, rendered as 16 lowercase hex characters. The HMAC key
identifier in the signed seal is opaque;
verifiers never need the HMAC secret or any request HMAC.

Signing-key rotation and HMAC rotation are different operations. Prior
signatures still verify with the pinned old public key. If the HMAC
secret also changes, Fennas may no longer be able to validate an
existing idempotency fingerprint: an identical POST can return 409
instead of replaying the receipt reference. The claim is not evicted and
the attempt is not redispatched. Recover it by client UUID or gateway
trace. Keep the HMAC material stable over the retry horizon your
deployment promises.

1. Check that the receipt identity matches the expected tenant and
   request or trace UUID. Decode `proof.encoding` from standard base64.
   Encode the visible `record` using the layout below and require
   byte-for-byte equality, or decode the bytes and match every signed
   field to the JSON. Never verify a detached hash while trusting an
   unchecked JSON amount or status.
2. Compute the leaf as SHA-256 of byte 0 followed by the canonical
   record bytes, and compare it with `proof.leafHash`. Apply the
   RFC 6962 inclusion path at the zero-based `proof.index` in the
   tree of `proof.size` leaves. Each inner node is SHA-256 of byte 1,
   then the left hash and then the right hash (decoded hex bytes).
   Require the reached root to equal both `proof.root` and `seal.root`,
   and require `proof.size == seal.records`.
3. Independently check that the pinned key's identifier is
   `seal.key_id`. Verify the base64-decoded Ed25519 `seal.signature`
   over the canonical seal bytes below, using that pinned key.
   Verify both checkpoints separately when both claim to be sealed.

If present, `audit_intent` and `audit_outcome` reference ordinary
audit records. Their `leaf_hash` must match a verified v5 checkpoint's
`intentHash` or `outcomeHash`. A sealed reference carries a Merkle
path from that hash and its own seal. Check the path, root, record count
and signature as above. The original ordinary-record bytes are not
disclosed; the available proof establishes membership of the
committed hash, not its hidden content.

Verify an adjustment with the same inclusion and seal checks using its
own `proof` and `seal`. Require the visible record to match its
canonical bytes and independently verify the original checkpoint.
Match the adjustment's `tenant` and `id` to the original checkpoint,
and `originalOutcomeHash` to the original checkpoint's `outcomeHash`.
If verifying a chain of saved adjustments, match each later
`previousAdjustmentHash` to its predecessor's verified leaf hash
and its `expectedCurrent` to that predecessor's `correctedTotal`.
The first adjustment has a null predecessor and its `expectedCurrent`
matches the original `charge`. Keep old trusted signing pins across
rotation: the adjustment and original checkpoint may have different
`key_id` values, even when obtained in the same lookup after a restart.

The proof only establishes inclusion of the given event in that
signed batch. It does not establish that no later event or batch
exists. Save signed receipts or externally record a trusted last
seal when detecting trail truncation matters.

### Canonical byte layout

Integers are big-endian. A text value is a u32 byte count followed
by UTF-8 bytes. Optional values use byte 0 for null or byte 1 followed
by the value. An instant is i64 Unix seconds followed by u32
nanoseconds within the second. A money value is currency text followed
by i64 amount in nanounits (decimal amount times 1,000,000,000).

- **Attempt record:** bytes 5, 4; text `id`; instant `time`; text
  `tenant`; optional text `requestId`; text `endpoint`; boolean byte
  `dryRun`; u32 `sequence`; text `admission`, `dispatch`, `result`,
  `accounting`; optional text `failure`; optional money `estimate`,
  `reserved`, `released`, `charge`; optional text `window` in
  YYYY-MM-DD and `period`; optional text `requestCommitment`,
  `claimCommitment`, `intentHash`, and `outcomeHash`. The commitments
  bind the bounded original body and any private replay metadata without
  revealing either.
- **Charge adjustment:** bytes 6, 5; text `id`; instant `time`; text
  `tenant`; text `adjustmentId` (lowercase canonical UUID); instant
  `settledAt`; money `expectedCurrent` and `correctedTotal`; 32
  decoded hex bytes for `originalOutcomeHash`; optional text
  `previousAdjustmentHash` (lowercase hex); text `reason`. The visible
  record has `v: 6` and `type: "charge_adjustment"`.
- **Seal:** bytes 1, 3; i64 `batch`; u32 `records`; instant `time`;
  32 decoded hex bytes each for `previous` and `root`; text `key_id`
  and `hmac_key_id`. The signature itself is not part of the signed
  bytes. Existing 0.1.0 trail records and seals retain their legacy
  encodings; this lookup does not manufacture v5 records for them.

This API does not yet provide filtered or cursor-based history, task-level
budget reporting, or provider/routing provenance.
