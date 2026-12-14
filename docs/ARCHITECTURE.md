# LOCARIS Architecture — how the system actually works

Status: final (`v1.0`, 2026-12-14). This document is the load-bearing
reference for anyone reviving or safely modifying LOCARIS. For running it,
see `OPERATIONS.md`; for the development workflow, see
`DEVELOPER_GUIDE.md`; for history and decisions, see
`FOLLOWUP_FIX_PLAN.md` (status paragraphs) and `UI_ROLE_REDESIGN_PLAN.md`.

## 1. Shape in one paragraph

LOCARIS is a Java 21 terminal UI ("one shared frontend") over three
interchangeable node backends. The frontend (`com.locaris.tui`) depends
only on the `modules.NodeBackend` contract. Each mode node —
`nodes.Single`, `nodes.Decentralized`, `nodes.Centralized` — **is** its
backend implementation and composes its services over a `RecordStore`.
There are deliberately no per-node wrapper classes, no `SessionBackend`,
and no `TUIBackend` facade. Business rules live in services
(`com.locaris.services`); persistence behind `storage.RecordStore`;
sync behind `com.locaris.sync`. The shell (`tui/LocarisTui`, ~450 lines)
coordinates input/routing/rendering only.

```
Main -> Config (env) -> node.start(config)
  Single.start ────────┐
  Decentralized.start ─┤-> LocarisApplication.initialize(config)
  Centralized(client) ─┘      |-> ModeStores.create(config)     (store selection)
                              |-> services over the store
                              |-> owner server (single/decentralized, see §6)
                              |-> NodeBackend (node wrapper around session)
                              -> LocarisApplication.run() -> LocarisTui + Program
  Centralized(master/standby) -> CentralServer / FailoverService (no UI)
```

## 2. Modes and how they differ

| Mode | Store behind services | Sync | Multiple instances? |
|---|---|---|---|
| `single` | local `Storage` (JSON files) | none | Yes — shared-owner (see §6) |
| `decentralized` | `JGitRecordStore` over local `Storage` in a git working tree | JGit fetch/merge/push to `LOCARIS_GIT_REMOTE` | Yes — owner serves, attached instances attach |
| `centralized` client | `RemoteRecordStore` socket to master | n/a (master authoritative) | Many clients per master |
| `centralized` master/standby | local `Storage` served by `CentralServer` / `FailoverService` | standby replication (§5) | One leader; standbys replicate |

Mode selection is `LOCARIS_MODE` (`single` default). Centralized role is
`LOCARIS_CENTRALIZED_ROLE` (`master` default, `standby`, `client`).
ModeStores (`storage/ModeStores.java`) is the only composition switch on
mode for client/app composition; screens/services never branch on mode.

`BackendSession` (record nested in `modules/LocarisApplication`) carries
config + store + all services and itself implements `NodeBackend`
(`mode()` from config). The node wrappers add shape invariants:
owner shape vs attached shape (G2) — see `nodes/Single.java` /
`nodes/Decentralized.java` constructors.

## 3. Persistence: `RecordStore` and `Storage`

- `storage/RecordStore.java` — the persistence boundary: `readList`,
  `writeList`, `appendEvent(s)`, `recordStamp`, `pathStamp`,
  `readJson/writeJson`, `resolvePath`, `mapper()`. No delete op
  (deletion is whole-list rewrite); no list-files op.
- `modules/Storage.java` — local implementation. Data dir layout:
  `records/*.json` (employees, patients, folders, shelves, logs,
  notifications, requests), `config/{policies,system}.json`,
  `events/audit.jsonl` (append-only audit), `backups/`, `labels/`,
  `logs/locaris.log`. Writes are atomic (temp file + fsync + atomic
  move + dir sync). Reads are stamp-validated cached
  (`mtime|size` per file; `""` absent, `null` unknown — callers must not
  cache on null).
- **Optimistic concurrency (G5a):** `Storage` (and
  `RemoteRecordStore`) tracks the stamp of the last content read per
  file/path. A `writeList`/`writeJson` carrying a stale tracked stamp
  fails loudly (`Concurrent modification … Re-read and retry`) instead
  of silently overwriting. Writes with no prior read on that instance
  stay unconditional (legacy). `appendEvent` is append-only and exempt.
- Backups: `Storage.backup()` snapshots all record/config/audit files
  into `backups/<stamp>-<file>` + `<stamp>.complete` marker (written
  last), keeps newest 10, and **skips the copy when the newest complete
  snapshot is content-identical** (SHA-256 compare; G6d optimization).
  Restore procedure: `OPERATIONS.md`.
- `initialize()` validates every existing record file **before**
  backup (corrupt file ⇒ launch fails with restore instructions, no
  snapshot eviction), then backs up, migrates legacy
  `transactions.json` → `logs.json`, ensures files exist.

## 4. Services (business rules, `com.locaris.services`)

All services take a `RecordStore` + `Clock` (testable time) and
re-check authorization/scope themselves (D8–D10 decisions in
`UI_ROLE_REDESIGN_PLAN.md` §5.0): role capability matrix, policy field
groups (operational fields Officers may edit; future security fields
Admin-only in `PolicyService`), clinical own-scope in
`CirculationService`, scoped reads (`statsFor`, `queueFor`, `viewsFor`,
`logEntriesFor`) failing closed on null actor. Services audit via
`appendEvent`. Key services: `PatientService`, `ShelfService`,
`ArchiveService` (candidates/approve/restore), `CirculationService`
(checkout/return/transfer + request hook), `MissingService` (lifecycle:
awaiting-confirmation → claim → missing; reminders with cooldown),
`RequestService` (queue, reservations/holds, expiry), `DashboardService`
(stats), `NotificationService` (inbox), `EmployeeService` (accounts,
activation, hospital-ID verification), `BarcodeService` (Code 128 PNG
labels via `BarcodeService.exportLabel`).

## 5. Centralized mode: wire protocol, election, quorum

### Wire protocol (`sync/remote`)

Newline-delimited JSON over TCP (optionally TLS). Request
`{v:1, op, file|dir+name, body, baseStamp?}`; response
`{v:1, ok, body|stamp|error}`. Ops: `hello` (mandatory first message;
`tokenHash = SHA-256(LOCARIS_MASTER_TOKEN)` constant-time compared when
a token is set), `ping`, `election`, `readList`, `writeList`,
`appendEvent`, `appendEvents`, `recordStamp`, `pathStamp`, `readJson`,
`writeJson`, `auditTail`. `readList`/`readJson` responses and
successful writes carry the post-op `stamp` (OCC, §3). Conditional
writes (`baseStamp` present) check+write atomically under the delegate
write lock (the `Storage` behind a `JGitRecordStore`, so attached
clients never block behind owner's git network cycle) and are
**non-retryable** client-side (a resent stale stamp after a lost
response would spuriously conflict when the first attempt landed).
Unconditional writes stay retryable (idempotent content).

Security posture (B2/B3): token required on non-loopback binds;
TLS via `LOCARIS_TLS_KEYSTORE` (master) / `LOCARIS_TLS_TRUSTSTORE`
(client); plaintext loopback-only unless
`LOCARIS_ALLOW_PLAINTEXT=true`. Server: bounded 16-thread pool +
64-queue, 64 MiB line cap (`LineReader`, chunked), per-connection
daemon threads, one master per data directory (`locaris.lock`).

### Election and failover (`FailoverService`, G1/G5b)

- **Roles/epochs:** hello and the `election` op report `{role, epoch}`.
  Epochs are monotonic and persisted in `config/election.json`
  (persist-before-bind, so served epoch is always durable first).
- **Replication:** standbys copy all record files + `config/policies.json`
  from the leader by last-seen remote stamp (two-phase: stamps verified
  stable across the pass), and replay audit lines by persisted
  `(fileId, offset)` (§7). Local OCC stamps are pre-refreshed before
  authoritative overwrites so divergence cannot wedge replication.
- **Promotion:** after `LOCARIS_FAILOVER_TIMEOUT_MS` (default 5000)
  without leader contact, with a **quorum gate** (≥3 voters): adopt a
  live leader if one is reachable, defer if fewer than a majority of
  voters respond. A deterministic two-round SHA-256 stagger
  (`nodeId|endpointKey`, slices up to `timeout/2` each) plus re-probes
  minimizes simultaneous claims; equal-epoch claimants converge by
  deterministic endpoint tie-break step-down.
- **Quorum lease:** with ≥3 voters, a leader that cannot reach a
  majority for a full timeout **steps down**. Standbys therefore run an
  election-only listener (answers hello/election, refuses records);
  promotion flips that same server's role to leader (no rebind).
- **2-node bound (documented):** timeout-only promotion; epoch fencing
  in clients (refuse leaders older than one already seen) bounds
  split-brain to "clients that never saw the new epoch may still write
  to a partitioned ex-leader until they observe it." Full consensus
  (Raft) remains intentionally unimplemented (ADR in
  `FOLLOWUP_FIX_PLAN.md` B4).

### Clients (`RemoteRecordStore`)

Walks ordered candidates (`LOCARIS_MASTER_HOSTS`, else
`LOCARIS_MASTER_HOST:LOCARIS_MASTER_PORT`) on every (re)connect,
refuses non-leader and stale-epoch hellos, reconnects once per failed
retryable op (B1), bounded connect/read timeouts (30s default),
non-retryable appends (no duplicates). Tracks OCC stamps from read
responses (§3).

## 6. Shared local owner (concurrent instances, G2)

For `single`/`decentralized`, the first starter (instance-lock holder)
becomes **owner**: after seeding/services/scheduled-sync are ready it
serves its composed store over a loopback `CentralServer` (ephemeral
port, no instance lock — already held, no TLS) and publishes
`owner.json` + persistent `config/owner-token.txt`. Later starters
**attach**: their `RecordStore` is a `RemoteRecordStore` whose endpoint
supplier re-reads `owner.json` on every reconnect, so they survive
owner restarts (new port) transparently. Attached sessions are
store-only (`localStorage == null`); the owner alone runs demo
seeding, JGit scheduling, and backups. Close order: scheduler →
owner server stops accepting → sync lifecycle final commit → backup →
lock release. Centralized clients keep the exclusive local lock (no
local store to share).

## 7. Audit replication (G5c)

`auditTail(offset, fileId)` returns complete audit lines after a byte
offset as `{t, e}` entries (text + end offset), capped at 4 MiB per
response, plus `fileId` = SHA-256 of the file's first line and
`nextOffset`. Unterminated EOF tails are never consumed (next poll
delivers the completed line); a >4 MiB single line is consumed as one
chunk when more data follows (parse-skipped downstream, never wedges).
Standbys persist one `(fileId, offset)` pair (`config/audit-offsets.json`),
saving every 64 applied lines and at batch end, advancing per applied
line (append failure stops the batch at that line). Leaders sync the
pair from their local audit file while serving (start/watch/finally,
under the Storage monitor, newline-boundary sizes), so a returning
ex-master resumes instead of replaying. Legacy string-line shape is
served when the request has no `fileId` field (mixed-version window).
Divergent leaders during a partition may both append; replay across
that boundary can duplicate lines (inherent to append-only logs).

## 8. Decentralized mode (JGit)

The data directory is a git working tree (whole-list JSON committed
verbatim — layout decision in `JGitMode`). `JGitSyncService.syncNow()`
commits, fetches, merges, pushes (scheduled every
`LOCARIS_SYNC_INTERVAL_MINUTES`, default 5). Conflicts (C1/C2):
merge conflicts are quarantined — ours stays in the tree (app stays
startable), theirs is sidecarred under `backups/conflicts/`; admins
resolve per file in the Sync screen (keep ours / take theirs / abort);
`JGitMode.create` recovers a mid-merge repo at startup before storage
validation. Remotes: `file://` bare repos need no auth; HTTPS uses
`LOCARIS_GIT_USERNAME`/`LOCARIS_GIT_PASSWORD`; SSH uses the bundled
Apache SSHD transport with standard `~/.ssh/config` identity files
(no custom key env — spike finding, see FOLLOWUP C3).
`owner.json`/`config/owner-token.txt` are gitignored (never committed).

## 9. Frontend (`com.locaris.tui`) — thin shell over screens/forms

- `LocarisTui` (~450 lines): lifecycle, focus/layout primitives,
  notices, delegates. `KeyRouter` (update dispatch, pending-confirm +
  dirty-discard guards, Alt shortcuts, overlay routing, `submitForm`
  dispatch), `ShellRenderer` (frame composition, two-pass grow,
  compact/ultra fallbacks), `TableBuilder` (rows/columns, stamp cache,
  find filter, status coloring), `AuthScreen` (sign-in/register/recover).
- `screens/*`: one class per screen (`view/handleKey/rows` over
  `ScreenContext`). `forms/*`: `FormEngine` (field state/focus/dirty/
  render) + one form class per `FormKind` (Patient, Shelf, Employee,
  Policy, Request, Release) + `CirculationScreen` forms.
- `ScreenContext` is frontend-only presentation state + backend
  delegation; it holds no business logic and is not a backend type.
- Rendering: stamp-keyed table cache (keys include screen/overlay/
  user/query/candidates/width/date/minute + all record stamps +
  policies stamp); post-layout status coloring (escape codes never
  affect column widths).

## 10. Locking and threading invariants (load-bearing — do not casually change)

- `Storage` methods synchronize on the Storage instance; services
  additionally synchronize compound operations on the store.
- `CentralServer` dispatch does **not** take a store-wide monitor
  (attached clients must not block behind owner's git sync); only
  conditional check+write and read+stamp capture take the delegate
  write lock, briefly.
- `JGitSyncService.syncNow` holds the `JGitRecordStore` wrapper monitor
  for the whole cycle; server dispatches take the delegate monitor
  only — no lock-order inversion (dispatch never waits on wrapper).
- Instance lock (`locaris.lock`, `FileChannel.tryLock`) held for
  process lifetime by owner/master/seeder; attached instances hold none.
- Failover worker: single daemon thread; `close()` interrupts and
  joins (30s); promotion/bind recheck `running` after every blocking
  probe/replication round.
- Every blocking network read has a timeout (client 30s default,
  probes bounded by `min(10s, max(1.5s, 4×interval))`).

## 11. Configuration surface

All runtime knobs are env vars parsed once in `Config`
(`LOCARIS_MODE`, `LOCARIS_DATA_DIR/MODE`, node/master addressing,
failover hosts/timeouts, TLS/token, git remote/credentials, sync
interval, debug). Complete table: `OPERATIONS.md` §Env reference and
`README.md` §VII. Secrets (tokens, git passwords, TLS passwords) are
env-only, never written to the data directory except the shared-owner
loopback token (`config/owner-token.txt`, gitignored, trusted-dir
assumption documented).

## 12. Testing architecture

- Maven/JUnit 5, offline-capable (`mvn -o`). 190 tests / 21 suites at
  `v1.0`: acceptance suites per service, `LocarisTuiSmokeTest` (30
  model-level TUI tests), storage/persistence, JGit decentralized,
  centralized store + failover (incl. quorum/tie-break), shared
  instances, real SSH/HTTPS transports, config parsing.
- Manual scripts (not in Maven): `scripts/pty_smoke.py` (winpty
  real-console session), `scripts/failover_smoke.py` (multi-process
  jar failover), `ScreenshotGenerator` (test-source main, captures in
  `docs/screenshots/`).
- Audit protocol per range: dynamic probes → static review →
  cross-validation → fix loop until clean (history in git log +
  FOLLOWUP status paragraphs).
