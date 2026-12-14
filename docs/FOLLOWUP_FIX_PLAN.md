# LOCARIS Follow-up Fix Plan — residuals from Phases 3, 6, 7

**Saved:** 2026-12-13
**Status:** Plan only — no code changed by this document. Each numbered
item below is written to be implemented as its own commit+push group
(same rhythm as Phases 1–7), with `mvn -o clean verify` green before
every push. Test counts in README/TEST_GUIDE/TEST_REPORT/CONTINUE_HERE
stay in sync per group.

**Baseline:** `6a05b0d` (Phase 7 pushed). 147 tests, 18 suites.
Demo dataset: 78 employees / 12 shelves / 100 folders.

---

## Problem 1 — Phase 3 was only the first extraction step (TUI = frontend only; backend in `nodes`; no `TUIBackend.java`)

### Context

`LocarisTui` is still **2,817 lines with ~168 methods**: auth views,
shell layout, routing, every screen body (`findBody`, `patientsBody`,
`employeesBody`, `missingBody`, `inboxBody`, `requestsBody`,
`candidatesBody`, `shelvesBody`, `archiveBody`, `syncBody`, `logsBody`),
every screen key handler, all forms (`submitForm` dispatch + per-form
submit methods), the stamp-validated table cache in `refreshTable()`,
and all selection helpers live in one class. What Phase 3 (294f858)
extracted is real but shallow: `TuiRender` (static helpers),
`DashboardCards`, `MenuBarRenderer`, `FooterBar`, top-level
`ScreenId`/`ScreenDef`. Those are leaf renderers — no screen *logic*
(view + keys + forms for one screen) has moved.

Why it matters:

- Every UI change touches the same file, so parallel work collides and
  reviews are hard (a one-screen hint change is a 2,800-line file diff).
- Screens cannot be unit-tested in isolation; the only net is the
  30-test whole-model smoke suite (good characterization coverage, but
  it drives everything through login → key → view).
- The shared mutable state (table + cursor, form fields/focus,
  `overlay`, `screen` index, three caches) is accessed directly by
  every handler, so extracting one screen naively means either copying
  that state plumbing or breaking the table-cache stamps
  (`tableCacheKey` includes screen/overlay/user/query stamps) — the
  cache keys must be re-pointed per screen, carefully.
- A big-bang rewrite of one file this size would be unreviewable and
  risky; the plan in `UI_ROLE_REDESIGN_PLAN.md` §3.3 always intended
  one-screen-at-a-time extraction behind the Phase 2 routing.

**Architecture rule (owner-directed, 2026-12-13):** the TUI is
**frontend only** — input, rendering, key routing, and presentation
state. The backend lives in **`com.locaris.nodes`**: each node entry
point (`Single`, `Centralized`, `Decentralized`) owns composing and
running its backend (store, services, sync provider, lifecycle) and
hands the frontend that node's backend through the shared
`modules.NodeBackend` contract (consolidated 2026-12-13: `nodes/`
holds only the three node backends; shared runtime/session live in
`modules/`).
Today `nodes/*` are thin delegators to `core.LocarisApplication`
(composition + lifecycle live there, and `LocarisTui`'s constructor
takes all 14 services directly) — A2 below moves that ownership.
**Explicitly rejected: a `TUIBackend.java` facade in `com.locaris.tui`.**
No such class will be created; the frontend context in A2 is shell
presentation state only, never a backend substitute.

### Fix plan (A)

| Step | Work | Size |
|---|---|---|
| A1 Characterization goldens | Add stripped-view golden assertions for each screen at 120×34 (and key 80×24 cases) in the smoke suite, reusing the screenshot harness pattern from Phase 4. These freeze current behavior before anything moves. | M |
| A2 Backend into `nodes` + frontend `ScreenContext` | (1) Backend composition/lifecycle in `modules.LocarisApplication` (nested `BackendSession` record); `Single`/`Centralized`/`Decentralized` themselves implement `modules.NodeBackend` and are the only files in `nodes/` (**not** `TUIBackend.java`, no per-node wrapper classes). (2) Introduce a frontend-only, package-private `ScreenContext` in `com.locaris.tui` for shell presentation state only (signed-in user snapshot, `showError/showSuccess`, table cursor/selection helpers, form open/clear primitives, jump/close-overlay) — it delegates to `LocarisTui` for state and to the node backend for operations, and holds no business logic. No behavior change; ports are compile-time only. | L |
| A3 Leaf screens | Extract `LogsScreen`, `InboxScreen`, `SyncScreen` (view + keys; Sync also absorbs the future conflict UI from Problem 2). Each becomes `com.locaris.tui.screens.*` with `view(ctx)`/`handleKey(ctx,key)`/`rows(ctx)`. | M |
| A4 Table screens | Extract Patients, Shelves, Employees, Archive(+Candidates). Replace the `refreshTable()` giant if-chain incrementally: each screen supplies columns+rows; the stamp cache moves behind a small shell-owned `TableCache` keyed by `ScreenId` (keys must keep user/query/stamp components). | L |
| A5 Workflow screens + forms | Extract Find, Requests, Missing; extract the shared form engine (`createFields`/`focusField`/dirty-discard) into `forms/FormEngine`, one form class per `FormKind` (Patient, Shelf, Employee, Policy, Request, Release). | L |
| A6 Circulation + auth last | Extract Check out/Return/Transfer (shared `startFolderForm`/`exitFolderForm`, clinical own-scope prefill) and finally the auth views. Shell ends as: auth gate, header/menu/footer composition, routing to the active `ScreenDef`, notices. | L |

Done when: `LocarisTui` is a thin shell (≈ ≤700 lines), one file per
screen under `screens/`, goldens + full smoke green with no behavior
change. Push grouping: A1+A2, A3, A4, A5, A6 (5 pushes).

**Status 2026-12-13 (front/back first, features later):** A2 part (1)
done — backend composition packed into a `BackendSession` record
nested in `modules.LocarisApplication`, and the node classes
themselves (`Single`, `Decentralized`, `Centralized` — the only three
files in `nodes/`) implement `modules.NodeBackend` (the one shared UI
depends only on that interface; per-mode divergence lives in each
node/`ModeStores`, never in the frontend). No per-node wrapper
classes, no `SessionBackend`, no `TUIBackend.java`.
`LocarisTui`'s primary constructor takes a `NodeBackend` (legacy
14-arg constructor delegates via a session, for the test harness);
`run()`/lifecycle/backup go through the backend.
A2 part (2) `ScreenContext` is deferred to A3 (it exists to serve
extracted screens; building it before any screen moves would be dead
code). A1/A3–A6 not started — no feature/screen moves in this step,
behavior unchanged; 150 tests green.

**Status 2026-12-14: Problem 1 modular split complete.** A3 (Logs/
Inbox/Sync), A4 (Patients/Shelves/Employees/Archive/Candidates), A5a
(Find/Requests/Missing), A5b (`forms/FormEngine`), A6a (Circulation
forms), A6b (`AuthScreen`), A6c/A6d (Patient/Shelf/Employee/Policy/
Request/Release form classes in `tui/forms/`), A7 (`tui/TableBuilder`:
rows + stamp cache), A8 (`tui/ShellRenderer`), A9 (selection/delete/
archive helpers into their screens), A10 (`tui/KeyRouter`), A11
(write-only service fields + dead imports removed, blank-run cleanup).
`LocarisTui` is now a **454-line thin shell** (auth gate hand-back,
focus/layout primitives, notices, delegates to TableBuilder/
ShellRenderer/KeyRouter); one class per screen under `tui/screens/`,
one per form kind under `tui/forms/`. Behavior unchanged throughout;
167 tests green.

---

## Problem 2 — Decentralized (JGit) conflicts have no in-app resolution

### Context

`JGitSyncService.syncNow()` (JGitSyncService.java:69-109) commits local
changes, fetches, merges `FETCH_HEAD`, then pushes. On
`MergeStatus.CONFLICTING` it sets `conflict=true`, puts the file list
in `SyncStatus.detail`, and returns. Three concrete consequences:

1. **The node can become unstartable.** A conflicted merge leaves git
   conflict markers (`<<<<<<<` …) inside `records/*.json`. Those files
   are no longer valid JSON, and `Storage.initialize()` validates every
   record file at startup and aborts with "Record file contains
   invalid JSON … restore from backups". So after a conflict the user
   cannot even reach the Sync screen to fix it — the catch-22: the app
   refuses to start precisely when its conflict UI is needed.
2. **The Sync screen is display-only.** `syncBody()` shows mode/node/
   remote/last-result/conflict/detail. The only action is admin `s` =
   re-run `syncNow()`, which first calls `commitIfDirty()` — and
   `JGitRecordStore.commitIfDirty()` (JGitRecordStore.java:117-135),
   when conflicts exist, skips staging but still calls
   `git.commit()`, which at best throws (wrapped as a sync "error"
   status) and at worst records a commit containing conflict stages.
   There is no ours/theirs/abort, no per-file list interaction, no
   "mark resolved".
3. **Remotes are anonymous.** `ensureOrigin()`/fetch/push set no
   credentials provider and no SSH session factory anywhere in
   `sync/jgit`. `file://` bare remotes (the POC transport) work;
   private https or SSH remotes — the realistic hospital share/Git
   server options — will fail with auth errors the Sync screen can
   only display as text.

Also relevant: `employees.json` (password hashes) syncs with the rest
of the tree. That is currently *deliberate* — employee IDs are
referenced by requests, claims, and logs, so per-node account files
would desync identities cross-node. The mitigation today is "private
remotes only" (README warning), not exclusion.

### Fix plan (C) — do C1+C2 before any other follow-up work

| Step | Work | Size |
|---|---|---|
| C1 Guard rails + startable-after-conflict | `syncNow()` and `commitIfDirty()` refuse to commit/merge/push while `Repository.getStatus().getConflicting()` is non-empty (status reports the conflict instead). On merge conflict, immediately check out **ours** into the working tree (valid JSON, app starts) and preserve each theirs-version as a sidecar (`<file>.theirs.json`, gitignored); `detail` lists sidecarred files. `JGitMode.create` also detects a pre-existing mid-merge repo (MERGE_HEAD + conflicts) at startup and applies the same ours-checkout before `Storage.initialize()` runs. | M |
| C2 Resolution UI in Sync screen | `SyncStatus` gains `conflictedFiles`. Sync screen lists them; administrator keys per selected file: `o` keep ours (already in tree → stage), `t` take theirs (copy sidecar over file → stage), `a` abort merge (reset to pre-merge HEAD, delete MERGE_HEAD state, clear conflict). Officer read-only as today. `JGitSyncService.resolve(file, strategy)` API; when the conflict set empties, status clears and the next sync pushes the resolution commit. Extend `JGitDecentralizedTest`: after a forced conflict, node B store is still readable, resolve-ours syncs clean both ways, resolve-theirs converges on B's content, abort restores A's. | L |
| C3 Remote authentication (spike → implement) | Spike first: which transports will sites actually use? If `file://` shared folders suffice, document and stop. If private remotes are needed: https via `CredentialsProvider` from env (`LOCARIS_GIT_USERNAME`/`LOCARIS_GIT_TOKEN`, never written into the repo — generated `.gitignore` also gains `.env*`); SSH via `DefaultSshSessionFactory` with identity file from `LOCARIS_GIT_SSH_KEY`. Env parsing + tests with a local bare repo over `file://` still passing; auth against a real https/SSH remote is a manual site check, documented as such. | M (spike S) |
| C4 `employees.json` decision record | One-paragraph ADR in this plan/README: keep synced (identity consistency argument above) with the private-remote warning, OR exclude with per-node bootstrap consequences spelled out. No code unless exclusion is chosen, in which case generated `.gitignore` + SyncStatus warning + test. Recommendation: keep synced. | S |

Push grouping: C1, C2, C3 (spike doc first; code only if chosen), C4
(doc only).

**Status 2026-12-13: C1+C2 done.** `JGitSyncService.quarantineConflicts`
checks ours into the tree and sidecars theirs under
`backups/conflicts/<path>.theirs` (already gitignored via `backups/`);
`syncNow`/`commitIfDirty` refuse while conflicts are unresolved;
`JGitMode.create` recovers a mid-merge repo at startup before storage
validation. `SyncStatus` gained `conflictedFiles`; the Sync screen
lists them (cursor via table) with admin `o`/`t`/`a` resolution through
`SyncStatusProvider.resolveConflict/abortMerge`. Tests:
`conflictQuarantineKeepsStoreReadableAndTheirsResolutionConverges`,
`abortMergeRestoresPreMergeState`, sync-slot smoke coverage. Also fixed
in passing: clone-move race on transient JGit lock files.

**Status 2026-12-14: C3 implemented (spike outcome), C4 decided.**
C3 spike finding: JGit 7 core has no concrete SSH factory (the Apache
SSHD transport lives in `org.eclipse.jgit.ssh.apache`, ServiceLoader-
registered, identity via standard `~/.ssh/config`). Implemented:
`org.eclipse.jgit.ssh.apache` dependency (SSH remotes work with
OpenSSH config, no custom key env), HTTPS username/password from
`LOCARIS_GIT_USERNAME`/`LOCARIS_GIT_PASSWORD` applied to fetch/push/
clone, generated `.gitignore` excludes `.env*` (appended to existing
repos too). Live https/SSH remotes remain a manual site check.
**C4 decision: keep `employees.json` synced** — employee IDs are
referenced by requests, claims, and logs across nodes, so per-node
account files would desync identities; mitigation stays private
remotes only (README warning).

**Status 2026-12-14: C3 implemented; C4 decided.** C3: env-configured
remote authentication for fetch/push/clone — HTTPS username/password
via `CredentialsProvider` (`LOCARIS_GIT_USERNAME`/`PASSWORD`) and SSH
identity via `DefaultSshSessionFactory` (`LOCARIS_GIT_SSH_KEY`);
generated `.gitignore` excludes `.env*` (also appended to existing
repos). `file://` remotes need neither and are unchanged; live
https/SSH remotes remain a manual site check. **C4 decision: keep
`employees.json` synced** — employee IDs are referenced by requests,
claims, and logs across nodes, so per-node account files would desync
identities; the mitigation is private remotes only (README warning
stands).

---

## Problem 3 — Centralized mode has no auth, encryption, resilience, or failover

### Context

`CentralServer` is a thread-per-connection socket server applying raw
record operations to one authoritative `Storage`;
`RemoteRecordStore` is a single persistent socket with no timeouts
(`new Socket(host, port)`, `readLine()` blocks forever), no reconnect
(a closed/broken socket makes every later operation throw
`IOException` until the app is restarted), and no protocol version.
The services' role checks run **on the client**; the server applies
whatever a client sends. Concretely:

- **Any host that can reach the TCP port can read and write everything**
  — including `employees.json` password hashes and policy writes —
  because there is no authentication handshake and no authorization on
  the server side. This is safe only on a fully trusted LAN, which is
  nowhere enforced or warned at bind time (master binds
  `LOCARIS_NODE_IP`, default loopback, but nothing stops a LAN IP).
- **Plaintext on the wire**: all records, including credential hashes,
  cross the network unencrypted.
- **Availability is a single point of failure with no recovery path**:
  master down ⇒ clients are dead (loudly, but dead); master hung
  mid-response ⇒ clients block forever (no `setSoTimeout` anywhere);
  server thread pool is unbounded (cached pool).
- **No election/failover/replication**: README §VI describes master
  election and failover as the mode's design intent; none exists. The
  master's `Storage` also gets no shutdown/periodic backup from the
  master process itself (it runs no `LocarisApplication`; per-file
  atomic writes still protect against torn files).
- Minor: for a centralized client the Sync screen's `s` action is a
  ping labeled "sync now", and demo seeding is skipped for clients
  (seed the master's data dir instead — documented in Phase 5).

### Fix plan (B)

| Step | Work | Size |
|---|---|---|
| B1 Resilience quick wins | Socket connect timeout (5 s) + read timeout (30 s, env-tunable later if needed); `RemoteRecordStore` reconnects once per failed operation with capped backoff and records the outcome in `SyncStatus.detail`; protocol `v:1` field on requests/responses (server rejects unknown majors with a clear error); server executor becomes bounded with a reject-to-error-response overflow; master registers a shutdown hook that closes the server and takes a `Storage.backup()`. Tests: restart-master-same-port client recovery; silent-stub server (accepts, never replies) surfaces a bounded-timeout error. | M |
| B2 Authentication | First-message handshake: client sends `{op:"hello", nodeId, tokenHash}` where `tokenHash = SHA-256(LOCARIS_MASTER_TOKEN)`; server constant-time compares (`MessageDigest.isEqual`) and closes unauthenticated connections before any op. Token required whenever the bind/connect address is non-loopback (fail startup with a clear message); loopback dev use logs a loud warning. Audit log line per connection (nodeId) on the master. Tests: no/wrong token rejected, right token works, loopback-without-token still works. | M |
| B3 Transport encryption (decision spike, then implement chosen option) | Options: (i) TLS with keystores from env (`LOCARIS_TLS_KEYSTORE`/`_PASSWORD` on master, truststore on client) — real protection, real PKI burden for hospital IT; (ii) plaintext allowed only on loopback (fail startup otherwise unless explicit `LOCARIS_ALLOW_PLAINTEXT=true` acknowledgement) + documented "trusted LAN/VPN only" posture. Spike decides based on who operates these nodes; implement the decision, defaulting to (i)'s code path with (ii)'s loopback rule. Test: TLS handshake with a generated test keystore (test-resource fixture), plaintext client rejected by TLS master. | L |
| B4 Failover — design doc first, then manual standby | Write the election/failover ADR before code: options analysis (manual standby promoted by operator restarting with the standby's replicated data dir — data replicated by file copy/JGit sync from Problem 2's machinery, clients reconnect per B1 after an env/DNS flip; shared-storage lock leadership — unreliable on NFS/SMB; Raft — disproportionate). Recommended first deliverable: manual-standby runbook + B1 reconnect already covers the client side; automatic election only if stakeholders require it after the runbook exists. | S (doc) → M (runbook tooling if chosen) |
| B5 Client UX polish | Sync screen for centralized: label the action "ping master" (not "sync now"), show connection state/last error from `SyncStatus.detail`. README: seed the master's data dir (Single demo) before starting a master for client demos. | S |

Push grouping: B1, B2, B3-spike (doc), B3-impl, B4-doc, B5. B4
implementation only after its doc is reviewed.

**Status 2026-12-13: B1+B2+B3 done.** B1 resilience (reconnect,
protocol v1, bounded pool, master shutdown backup), B2 token
handshake (required off-loopback), B3 decision implemented as planned:
TLS via env keystore/truststore with plaintext loopback-only unless
`LOCARIS_ALLOW_PLAINTEXT=true` is explicitly acknowledged on either
side. B4 (failover ADR/runbook) and B5 remain open.

**B4 ADR (2026-12-13) — manual standby, no automatic election yet.**
Options considered: (1) *Manual standby (chosen):* a standby machine
keeps a replicated copy of the master's data directory (file copy or
the decentralized JGit machinery syncing the master dir); on primary
failure the operator starts the master on the standby with the same
token/TLS/material and repoints clients via `LOCARIS_MASTER_HOST`
(or DNS). B1 reconnect makes clients recover once the new master is
reachable at the configured address. No split-brain risk beyond
operator error, no new protocol. (2) *Shared-storage lock leadership:*
rejected — file locks over NFS/SMB are unreliable, and both nodes
would race whole-file writes. (3) *Raft/consensus:* rejected as
disproportionate for this system's scale and operational profile.
Automatic election is revisited only if operators require it after
living with the runbook. **Runbook:** (a) continuously mirror the
master data dir to the standby (exclude `locaris.lock`, `logs/`);
(b) on failure, confirm the old master is stopped (its instance lock
released — a second master on the same dir is refused anyway);
(c) start the master on the standby with the same `LOCARIS_MASTER_TOKEN`
and TLS material; (d) point clients at the standby via
`LOCARIS_MASTER_HOST` (or flip the DNS name it resolves to) — clients
reconnect automatically on their next operation; (e) before resuming
writes, verify on the Sync screen (`Alt+Y`) that the new master
answers and record counts look sane.

**B4 follow-through implemented (2026-12-14) — automatic election/failover, superseding the manual-standby-only stance above.** `sync/remote/FailoverService`: peers probe via the `election` op (hello also carries `{role, epoch}`); the highest-epoch leader serves, everyone else replicates all record files + `config/policies.json` by last-seen remote stamp. A standby promotes with epoch+1 (persisted in `config/election.json`) after `LOCARIS_FAILOVER_TIMEOUT_MS` (default 5000) without leader contact; a serving leader discovering a higher-epoch peer steps down to replica, so a returning ex-master rejoins as standby. Clients take ordered candidates from `LOCARIS_MASTER_HOSTS` (`RemoteRecordStore` walks them on every (re)connect) and fence epochs: a leader older than one already seen is refused. Known bound: during a partition a client that has only seen the old leader can still write to it until it observes the higher epoch (no consensus). Audit-log replication was added later in G5c (see below); at B4 time a promoted standby started a fresh segment. Entry: `LOCARIS_CENTRALIZED_ROLE=standby`, or a master with `LOCARIS_MASTER_HOSTS` set; single-master setups without the env list keep the bare-server path. Tests: `CentralizedFailoverTest` (candidate fallback, epoch fencing, promotion + replica rejoin, env parsing).

**G4 real-terminal session (2026-12-14):** `scripts/pty_smoke.py` drives the packaged jar under winpty (Git-for-Windows PTY agent; the JVM sees a genuine console, `System.console()` non-null) through sign-in -> dashboard -> Check out digit jump -> Esc -> Find search -> Ctrl+C exit — 7/7 steps pass (winpty's own agent shutdown assertion can make its wrapper exit 3 after the app has exited cleanly; documented in the script). Two findings along the way: (1) raw ConPTY pipes make `System.console()` null in the JVM even though JLine works there, so the launch guard now also accepts pseudoconsole hosts via `WT_SESSION`/`TERM_PROGRAM` (`LocarisApplication.hasInteractiveTerminal`, shared by `Main`); (2) a tui4j `Program`-over-piped-streams variant was prototyped and dropped (dumb-terminal size detection is unreliable in this environment) in favour of the winpty run, which is the genuine article. The Maven suite still drives the model directly; the script is the manual real-terminal verification, run on demand.

**Post-G1–G4 audit hardening (2026-12-14):** static audit confirmed and fixed: election epochs now persisted on every claim/adoption/step-down and never regress (monotonic persist; promotion exceeds both leader and own persisted epochs); equal-epoch claimants converge via deterministic endpoint tie-break step-down; the failover loop retries cycles instead of dying on bind/probe failures; `close()` joins the worker; startup-failure paths close the shared-owner server (no zombie owner); `owner.json`/`config/owner-token.txt` gitignored in decentralized repos (they were being committed otherwise); `CentralServer` dispatch no longer holds the store monitor across requests (attached clients no longer block behind the owner's git sync; `Storage` ops remain internally synchronized); replication marks only stamps verified stable across the pass and clears stamp memory on leader change; refused failover candidates no longer poison connection state; `LOCARIS_MASTER_HOSTS`/timeout env validation hardened (bracket/blank-host/port trimming, upper bounds); attached starters take over as owner if the owner dies before publishing its endpoint; blank owner-token leftovers regenerate; terminal guard requires non-blank env markers and the error dialog follows the same predicate. Re-audit residuals also fixed: deterministic tie-break compares against ALL peer leaders with normalized numeric endpoints; epochs persist before bind and the served epoch is the monotonic persisted value (failed-bind retries burn one epoch per cycle, harmlessly); `close()` joins up to 30s with the interrupt flag cleared on the blocking-entry path; server `appendEvents` dispatch uses the single batch call again; composite lifecycles tolerate null parts. Data note: decentralized repos that already committed `owner.json`/`config/owner-token.txt` before the gitignore fix keep them tracked until removed with `git rm --cached owner.json config/owner-token.txt` (and rotate the token, since it was published). Dynamic audit (full suite + token-failover/in-flight-write/owner-restart stress + pty 7/7) found no divergences.

**G6a quick wins (2026-12-14):** auditTail edge tests added (unterminated EOF tail not consumed and completes later; >4MB single line does not wedge replication; legacy plain-string shape for pre-G5c followers); backup-restore runbook documented in README (stop all instances, copy newest `backups/<stamp>.complete` snapshot back, startup validation gates serving).

**G5a optimistic concurrency (2026-12-14):** whole-list and config-JSON writes are stamp-checked when the writer instance read the file first (`Storage` tracks last-read stamps; `CentralServer` replies carry stamps and conditional writes check+write atomically under the store monitor; `RemoteRecordStore` tracks stamps from read responses and sends `baseStamp`). A concurrent intervening write now produces a loud "Concurrent modification ... Re-read and retry" error surfaced by the UI instead of a silent lost update (verified remote two-client and shared-owner cross-instance tests). Unconditional writes (no prior read on that instance) keep legacy behavior; multi-file service operations remain non-transactional across files.

**G5b quorum leases (2026-12-14):** with >=3 voters, standbys now run an election-only listener (answers hello/election probes with role=standby, refuses all record ops), leaders step down after a full timeout without majority reachability, and minority-side standbys cannot promote (promotion gate re-probes: adopts a live leader or defers until a majority is reachable). This bounds partition split-brain to one timeout window for 3+ node clusters; 2-node setups keep timeout-only promotion (documented bound). Audits also caught and fixed: probes are raw hello exchanges (a `RemoteRecordStore` connect refuses standby-role peers, hiding quorum reachability) and must use a compact mapper (Storage's indented mapper broke line framing). Residual bound: true consensus (Raft) remains intentionally unimplemented; lease quorum + epoch fencing is the proportionality call. Tests: standby refuses records pre-promotion; 3-node quorum step-down/gate/recovery.

**G5c audit replication (2026-12-14):** the leader serves an `auditTail` op (complete `events/audit.jsonl` lines after a byte offset, capped per response); standbys replay them into their local audit via `Storage.appendEvent`, tracking offsets per leader endpoint (reset on file replacement; old masters without the op skip audit replication, logged once). Divergent leaders during a partition may both append — replay across the boundary can duplicate lines, inherent to append-only logs. Test: audit lines replicate pre-promotion and continue in order after promotion.

**G5 re-audit residuals (2026-12-14):** conditional writes lock on the JGit delegate (not the wrapper held across git network syncs) including unconditional writes; read stamps captured under the write lock; conditional writes non-retryable (lost-response ambiguity resolves as loud failure plus re-read); auditTail never consumes an unterminated EOF tail, reads are windowed (no whole-file reads), offsets persist as a (fileId, offset) pair advanced per applied line, and leaders sync the pair from their local audit file while serving so a returning ex-master resumes instead of replaying (follower-switch and returning-leader tests cover both); legacy string-line masters still replicate (batch advance); promotion stagger is SHA-256-derived (consecutive ports no longer collide) with re-probe for every voter count; remote readJson pre-refresh failure forgets the tracked stamp instead of wedging repair; replication pre-reads refresh local OCC stamps even for unreadable local copies (Storage.readList tracks pre-parse).

**G5 audit hardening (2026-12-14):** static+dynamic audits of G5a–c found and fixed: JGit conditional writes now lock on the delegate Storage (not the wrapper held across git network syncs) with unconditional writes under the same lock; server read stamps are captured under the write lock with their content (no TOCTOU); conditional writes are non-retryable (a resent stale baseStamp after a lost response would spuriously conflict when the first attempt landed); audit replication keys offsets by leader file identity and persists the (fileId, offset) pair, so following a new leader or restarting no longer duplicates the shared prefix (verified 3-node follower-switch test), reads are windowed (no whole-file reads; >4MB single lines are skipped rather than wedging), and append failures stop the batch without advancing; remote `readJson` refreshes its tracked stamp before reading (corrupt-policy repair no longer wedges) and `PolicyService` caches only pre-read/pre-write stamps (no cache poisoning); replication pre-refreshes local stamps so a diverged local copy cannot wedge replication; simultaneous promotions get a deterministic endpoint-derived stagger plus re-probe, shrinking the double-leader window to the tie-break interval.

**G3 real-remote transports (2026-12-14):** `JGitRemoteTransportTest` exercises the production `ModeStores` composition against a real embedded SSH server (Apache SSHD, public-key auth through a temp `~/.ssh/config` via `SshdSessionFactoryBuilder` home/ssh-dir override, server executing `git upload-pack`/`receive-pack` subprocesses) and a real HTTPS server (JDK HttpsServer + self-signed cert/truststore, Basic auth checked server-side, bodies forwarded to `git http-backend` incl. gunzipping JGit's gzipped request bodies). Clone + push succeed over both; wrong key / wrong password clones are refused. Additionally verified manually (not a committed test): a live clone of a public GitHub repo over HTTPS through the same composition (push back correctly requires account credentials). Remaining site-specific residue: SSH identity selection still follows standard OpenSSH config only (C3 spike decision), and a site's own https/SSH endpoint quirks (proxy, CA chain) are theirs to smoke-test once.

**G2 concurrent instances (2026-12-14):** the single-instance refusal is gone for Single/Decentralized modes. The lock holder (owner) serves its composed store over a loopback `CentralServer` (`owner.json` endpoint, persistent `config/owner-token.txt`); later starters attach through a `RemoteRecordStore` whose endpoint supplier re-reads `owner.json` on reconnect, so an attached instance survives an owner restart. Centralized clients keep the exclusive local lock (no local store to share). Caveat, unchanged from the centralized multi-client note: serialization is per store operation, so two instances editing the same record list at exactly the same moment can lose a whole-file write.

**B5 done (2026-12-13):** centralized Sync-screen action reads
"ping master" (success: "Master reachable"); README documents seeding
the master's data dir for client demos.

---

## Problem 4 — Minor residuals (bundle last)

Context: small drifts that are cheap to fix once, not worth separate
phases.

- **Stale screenshots:** `docs/screenshots/02-find-folder-120x34.txt`
  and `03-archive-candidates-120x34.txt` still show the historical
  "5 Overdue" menu (pre-Phase-2 captures; Phase 4 generated fresh
  per-role captures but did not regenerate 01–03). Fix: commit the
  Phase 4 scratch generator as a proper test/manual utility
  (`ScreenshotGenerator` main under `src/test`, excluded from the
  shaded jar) with the exact command documented, regenerate 01–03.
- **Centralized stamp:** `RemoteRecordStore.recordStamp()` returns
  null on any IO error, which disables the TUI table cache
  (correctness-safe, slower renders during outages). B1's reconnect
  makes this transient; no separate fix.
- **Centralized demo seeding** is skipped for clients (by design,
  Phase 5). B5's README guidance (seed the master dir) is the fix;
  a seeder-over-`RecordStore` rewrite is explicitly not planned.

**Status 2026-12-14: Problem 4 done.** `ScreenshotGenerator` committed
under `src/test/java/com/locaris/screenshots/` (documented command in
its javadoc; test sources stay out of the shaded jar); 01–03
regenerated (role captures reproduced byte-identically, confirming
determinism). Stamp-null and client-seeding items closed as described
above (B1 reconnect + seed-the-master guidance).

## Recommended sequence

1. **C1 + C2** — conflict startability/resolution is the only
   residual that can make a node unusable today. 
2. **B1 + B2** — centralized safety (timeouts/reconnect/auth) before
   any real LAN use.
3. **A1–A6** — the modular split, interleavable anytime; each step is
   behavior-preserving and independently pushable.
4. **B3/B4 spikes** — decisions with stakeholder input; **C3** only
   if non-`file://` remotes are actually required.
5. **Problem 4 bundle** — whenever.

Every group: targeted tests first, then `mvn -o clean verify`
(currently ≈5 min, 147 tests), commit, push. No step changes
Single Mode behavior.
