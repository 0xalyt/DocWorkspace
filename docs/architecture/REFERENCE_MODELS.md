# Reference models — what is worth adopting, and what is noise

The rule applied here: a model earns its place only if it changes a decision or prevents a class of
bug. Models that would only add vocabulary are listed as rejected, with the reason.

## 1. OSI reference model

**Adopt as a diagnostic taxonomy for connection failures, not as an architecture.**

DocWorkspace is a TCP/IP application (HTTP/1.1 over TLS). OSI is a conceptual model; the real stack
has four layers (link, internet, transport, application) plus TLS as a shim between transport and
application. Using OSI's seven layers to *name the layer where a failure happened* is genuinely useful,
because the current `HostFailure` classification already does something like it and users see
"address not reachable" for three different causes.

Layer-by-layer mapping, failure modes and diagnostics live in `OSI_NETWORK_MAPPING.md`. The outcome we
adopt: **every connection error names its layer and the next action**, e.g. "Your phone has no route to
that address (network layer). Check that the PC is on the same network or that the mesh VPN is up."

## 2. C4 model

**Adopt for documentation and for scoping changes.** Context → Container → Component → Deployment, with
dynamic diagrams for the four flows that matter (pair, browse, edit-save, offline-reconnect). This is
the vocabulary the two apps and any future relay should be argued about in. See `C4_ARCHITECTURE.md`.

C4 also exposes a real design problem: today the *file index*, the *HTTP surface* and the *op ledger*
are one Rust crate with no internal boundaries. That is acceptable at 10k LOC, and C4 makes the seam
visible without demanding a rewrite.

## 3. Domain-Driven Design (light)

**Adopt bounded contexts as module boundaries; reject aggregates/services theatre.**

Candidate contexts, mapped onto code that exists:

| Context | Current home | Owns |
| --- | --- | --- |
| Identity | `identity.rs`, `devices` | host key, device tokens, revocation |
| Pairing | `pairing_sessions`, `pair()` | code issuance/consumption, lockout |
| Filesystem inventory | `index.rs`, `files`, `roots` | what exists, revisions, hashes |
| Content transfer | `server.rs` file routes, `HostApi` | bytes in/out, size cap, hash headers |
| Operations | `ops.rs`, `outbox` | intent → commit, idempotency, conflicts |
| Revisions & recovery | `versions`, `recovery.rs`, `backups/` | snapshots, restore, crash resolution |
| Sharing & permissions | `roots.access_mode`, `resource_devices` | who may do what where |
| Reach/transport | `server.rs` TLS + the phone's `HostApi` | routes, pinning, failure classification |

They already have distinct tables and distinct failure modes — which is the real test for a context.
What is missing is **explicit contracts**: e.g. the phone's `create` op must not know about the index's
internals, only the op contract. Today it mostly doesn't; that should be preserved as features land.

**Reject:** microservices, event sourcing, separate databases per context. A single-process host with a
single SQLite file is the correct shape for a desktop product.

## 4. State machines

**Adopt, and enforce in tests.** Three already exist implicitly; they should be explicit and shared:

1. **Connection**: `UNKNOWN → CHECKING → ONLINE | OFFLINE`, plus `RECONNECTING`. Today Android has
   `Connection.{CHECKING, ONLINE, OFFLINE}` with no "how" (LAN/remote/relay) and no reconnect schedule.
2. **Operation**: `INTENT_RECEIVED → APPLYING → COMMITTED | REJECTED | CONFLICT | UNKNOWN_RECOVERY`
   (host) and `QUEUED → SYNCING → ACKNOWLEDGED | FAILED | UNKNOWN` (phone). Both are implemented and
   tested; the missing piece is that *ambiguous* states have no user-facing resolution surface beyond
   `retryUnknown`.
3. **Editing session**: `CLEAN → DIRTY → SAVING → COMMITTED | CONFLICT` — currently inferred in the UI
   from draft rows and a `docDirty` flag rather than modelled.

Explicit machines buy testability: every illegal transition is a test, and the UI can render the state
it is actually in.

## 5. Threat modelling

**Adopt (STRIDE) and make it part of the definition of done for any new endpoint.** The filesystem is
being controlled remotely; the threat model must list assets, boundaries and residual risk in product
terms. See `SECURITY_THREAT_MODEL.md`. This already caught a real gap: revision snapshots are plaintext
on the same disk as the originals.

## 6. Event-driven architecture

**Adopt in one narrow place: a change feed.** A `GET /v1/events` WSS stream of `file.created`,
`file.changed`, `file.deleted`, `conflict.raised` replaces polling for the phone's list and makes
"live" truthful. Not a broker, not Kafka, not an event bus for internal modules.

**Reject:** event sourcing for the op ledger. The ledger is already an append-only intent log with a
state column; full event sourcing would add replay complexity for no user-visible gain.

## 7. CQRS

**Reject for now, with one exception.** Reads (tree/list) and writes (ops) already take different paths,
which is the useful part of CQRS. Splitting into separate models would mean a second schema and
eventual consistency for a single-user desktop app — cost without benefit.

Exception worth taking: the **search** feature should read from an index-shaped projection (a table of
paths and names, updated on scan/op) rather than walking the filesystem per query.

## 8. Hexagonal / clean architecture

**Adopt the dependency direction only.** The filesystem and the network are the two "ports" that must be
mockable in tests: `paths.rs` and `index.rs` already isolate the filesystem, and `integration_journey.rs`
exercises the network as an adapter. Do not introduce ports-and-adapters ceremony for the DB.

## 9. Observability

**Adopt three signals, sized for a desktop product:** a bounded ring buffer of structured host events
(with no file contents), a per-connection diagnostic panel in Settings, and a one-tap "export
diagnostics" that produces a redacted file. Today the host has almost no logging beyond startup, which
is why diagnosing the create failure required a device DB pull.

## 10. Reliability engineering

**Adopt: bounded retries with jitter, explicit ambiguity handling, idempotency keys, and a written
failure budget.** The outbox already does retries and idempotency; what is missing is surfacing when
the budget is exhausted in a way a user can act on, and measuring how often ops end `UNKNOWN`.

## The smallest useful set

| Model | Use it for | Do not use it for |
| --- | --- | --- |
| OSI (taxonomy) | naming the layer a connection failed at | claiming seven layers exist in code |
| C4 | docs, boundaries, onboarding engineers | diagramming every function |
| DDD (light) | module ownership and contracts | services, aggregates, event sourcing |
| State machines | connection, operation, editing session | modelling every UI toggle |
| STRIDE | every new endpoint and stored asset | security theatre checklists |
| Change feed | making the phone live | internal messaging |
| Observability (3 signals) | support and diagnosis | telemetry that leaves the device |
