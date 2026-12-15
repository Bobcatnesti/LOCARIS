# LOCARIS — Handoff / Continue Here

Last updated: at commit `3d0e896` + the scale-up commit that adds this file
(latest `main` on https://github.com/Bobcatnesti/LOCARIS — run `git pull` first).

## Status 2026-12-14 (G1–G6) — READ THIS FIRST ON RESUME

**Headline:** Phases 1–7 + Problem 1 modular split (A1–A11) + Problems 2–4 +
G1–G5 (owner-directed follow-ups) are all implemented, tested, audited, and
pushed. Working tree should be clean; verify with `git status`/`git log -5`
on resume — the newest commits are the G5 audit rounds (`0ecbca7`,
`0ad9763`, `f0d686a`, `ff8953f`, `5d3d808`) on top of G5a `2377440`,
G5b `c32d9e6`, G5c `07c37b7`, G1 `abf2bbd`, G2 `a980015`, G3 `d11f073`,
G4 `4920d55`. Full verify at last push: **187 tests, 21 suites, BUILD
SUCCESS** (190 after G6a below — check `git log`).
**Written md state rule (owner, 2026-12-14): ALWAYS persist progress in md
files (this file + `docs/FOLLOWUP_FIX_PLAN.md`) at every group boundary —
chat context may be compacted at any time; md files are the durable memory.**

**Post-v1.0 CI fix (2026-12-15):** GitHub Actions runs #54/#57/#58/#60 all
failed `CentralizedFailoverTest.auditLinesReplicateAndContinueAfterPromotion`
(returning ex-master replayed AUDIT_ONE/TWO) and #44/#60 also failed
`JGitRemoteTransportTest` with "Short read of block". Root causes fixed:
(1) `FailoverService` — `close()` interrupts the leader thread, so its
shutdown audit-state sync died with `ClosedByInterruptException` after
in-memory state had already advanced; the stale `{empty,0}` offsets file
then made the returning node replay the leader's whole audit file.
Audit saves/syncs now clear+restore the interrupt flag, failed saves stay
dirty and retry, and derive-from-local also runs for the stale `"empty"`
sentinel. (2) SSH test harness — the exit waiter now drains the
stdout/stderr pumps to EOF before `onExit`, so sshd cannot close the
channel over the final pack chunk. Verified locally: failover class 8/8,
JGit transport class 5/5 (pre-fix locally ~1-in-3 class runs failed).

### What G1–G5 delivered (detail in FOLLOWUP_FIX_PLAN.md status paragraphs)

- **G1** Centralized auto-failover: `FailoverService` (probe/replicate/promote/
  step-down, persisted monotonic epochs), `LOCARIS_MASTER_HOSTS` candidates,
  epoch fencing in clients.
- **G2** Concurrent instances: first starter is shared owner (loopback
  `CentralServer` + `owner.json` + persistent `config/owner-token.txt`);
  later starters attach and reconnect across owner restarts.
- **G3** Real remotes tested: embedded SSH (pubkey via `~/.ssh/config`) +
  HTTPS (`git http-backend`, Basic auth) clone/push tests; live public
  HTTPS clone verified manually.
- **G4** Real terminal: `scripts/pty_smoke.py` (winpty, 7/7 steps) +
  pseudoconsole-aware launch guard (`WT_SESSION`/`TERM_PROGRAM`).
- **G5a** Optimistic concurrency: stamp-checked whole-list/config writes;
  concurrent intervening writes fail loudly ("Concurrent modification …
  Re-read and retry"), never silently lost.
- **G5b** Quorum leases (≥3 voters): standby election listeners, majority
  step-down/promotion gates, deterministic tie-break, two-round SHA-256
  promotion stagger + re-probes. Residual: ~185ms double-leader window in
  ~4% of clean-kill trials, converges via tie-break (documented bound).
- **G5c** Audit replication: `auditTail` op ((fileId, offset) persisted,
  per-line application, leader-sync while serving); returning ex-masters
  resume without replaying. Tests: 187 green at G5 close.

### In progress when this was written (resume here)

- **G6a quick-wins bundle** — DONE (verify **190 tests green**): auditTail
  edge tests (unterminated EOF tail, >4MB line, legacy shape), FOLLOWUP
  audit-replication drift fix, README backup-restore runbook. Committed
  with this handoff update.
- **G6b multi-process failover script** — DONE: `scripts/failover_smoke.py`
  spawns real jar master/standby processes, kills master, asserts standby
  promotion + returning ex-master rejoin without audit duplicates
  (14/14 steps, manual run 2026-12-14; not in Maven CI).
- **G6c promotion tuning** — DONE: stagger slices widened to `timeout/2`
  each (two rounds + re-probes; worst-case added latency one timeout).
- **G6d optimization pass** — DONE (benchmark-first, temp BenchProbe):
  backup skipped when newest complete snapshot is content-identical
  (repeat initialize ~227ms → ~90ms steady; first launch still backs up),
  policy stamp TTL on render path only (`loadOrDefaults` ×1000:
  597ms → ~1ms; `load()` correctness path unchanged), stamp-keyed
  dashboard stats memo (statsFor ×200: 1700ms → ~400–750ms across runs),
  precompiled ANSI pattern in `TuiRender`, chunked
  `CentralServer.LineReader`. `tui.view` 120×34: ~70ms → ~31–41ms/frame
  across runs (variance noted; same-order wins). Semantics preserved
  (fsync durability untouched; OCC stamps exact). G6 audit round then
  fixed: dashboard memo is clock-complete + null-stamp-safe, mutation
  paths use fresh `load()`, grow-skip reverted for exact display
  semantics, static `readLineCapped` restored to leftover-preserving
  char-wise form (production uses persistent `LineReader`).
- **FINAL (2026-12-14):** documentation set completed
  (`docs/ARCHITECTURE.md`, `docs/OPERATIONS.md`, README + developer-guide
  refresh) and the **`v1.0` tag points at this commit**. Per owner
  instruction this is the final push of the project as-is; revive via
  `OPERATIONS.md` §13. Parked items (email/SMS, site-specific live
  checks, literal golden suite) remain optional future work only.
- **Owner order decision (2026-12-14):** optimization goes **LAST**, after
  items 1–4 below, because it rewrites the same hot code they touch and
  benchmarks only mean something on final code shape. Tag is final.

### Remaining plan (in order)

1. **G6a** (above) — commit when verify green.
2. **G6b multi-process failover script** — `scripts/`-style manual smoke
   (like `pty_smoke.py`, not in Maven): spawn packaged jar master+standby
   processes, kill master, assert promotion + data via protocol probes.
3. **G6c promotion tuning** — widen stagger if desired (tradeoff: slower
   failover vs smaller double-leader window); currently two SHA slices of
   `timeout/4` each. Re-measure with repeat trials before/after if touched.
4. **G6d optimization pass** — benchmark FIRST (scratch main in temp:
   startup-to-first-frame, view renders, read/write loops local+remote,
   appendEvent), keep only measured wins, target a concrete ≥100ms saving
   on a named bench; no behavior/semantics changes (fsync durability,
   stamp checks, and lock ordering are load-bearing — see audit history).
   Full verify + audit after.
5. **Tag** `v1.0` (or owner-chosen name) on final HEAD, push tag.
6. **Final audit loop** over the G6 range (static + dynamic sub-agents,
   read-only; main agent fixes; loop until clean) — same protocol as G1–G5.

### Parked by owner (do not start without asking)

- Email/SMS notifications and other new services (item 5 originally).
- Site-specific live checks (own https/SSH endpoint smoke; `git rm --cached
  owner.json config/owner-token.txt` + token rotation on any pre-fix repo).
- Literal per-screen golden suite (substituted by screenshots + smoke + pty).

### Operating rules (unchanged, load-bearing)

- Every group: implement → targeted tests → `mvn -o clean verify` → commit →
  `git push origin main` (no force-push/history rewrite). Keep test counts
  synced in README/CONTINUE_HERE/TEST_GUIDE/TEST_REPORT/UI_ROLE_REDESIGN_PLAN.
- Audit protocol per group/range: dynamic search → static search →
  cross-validation → fixes looped until clean; sub-agents read-only.
- Demo dataset stays 78 employees / 12 shelves / 100 folders. Java 21 only
  (JGit pinned 7.8.x; 8.x needs Java 25). Maven offline `-o` works cached.
- Pushes use cached GCM auth: `$env:GIT_TERMINAL_PROMPT=0; git push origin main`.

## What this project is

LOCARIS is a Java 21 terminal-UI application for paper medical-folder
tracking in a hospital records room. Phases 0–9 of
`LOCARIS_IMPLEMENTATION_PLAN.md` are complete. **All three modes are
implemented**: Single (local JSON), Decentralized (JGit-synced JSON
working tree), and Centralized (socket master/client with token auth,
TLS, and automatic failover — see `docs/FOLLOWUP_FIX_PLAN.md`).
Storage is JSON files under one data directory
(`records/`, `config/`, `events/audit.jsonl`, `backups/`, `labels/`, `logs/`).

## The current goal / loop (user-defined)

Repeat until clean, then push to GitHub:

1. **Optimize** if a real hotspot remains → measure before/after.
2. **Dynamic search** (runtime probes against temp data dirs) → if a bug
   reproduces, fix it and dynamic-search again; if clean, continue.
3. **Static search** (every file, line-by-line) → if a bug is found, fix it
   and static-search again; if clean, **push**.

Status at handoff: the loop completed a full cycle
(optimization → dynamic rounds → static rounds → fixes → re-verification),
and the follow-up static-audit fix round has since landed and been
re-verified. `mvn -o clean verify`: **190 tests, BUILD SUCCESS** (Phase 2 role UI + demo scale-down landed 2026-12-13; see `docs/UI_ROLE_REDESIGN_PLAN.md`).
On the new PC, re-run the loop from step 1 if more work is
requested; the natural next items are listed under "Optional next steps".

## Build & run

```bash
# first build on a fresh machine needs network once (Maven Central):
mvn clean verify
# afterwards offline works (shade plugin is pinned to 3.6.0):
mvn -o clean verify

# run the app (demo dataset):
export LOCARIS_DATA_MODE=demo
export LOCARIS_DATA_DIR=./data-demo   # separate folder keeps demo out of production
mvn exec:java -Dexec.mainClass=com.locaris.Main
```

- Production mode (`LOCARIS_DATA_MODE=production`, default) starts empty
  with only bootstrap `admin` / `admin123` (recovery `LOCARIS1`; override
  with `LOCARIS_ADMIN_PASSWORD` / `LOCARIS_ADMIN_RECOVERY_CODE` before first
  launch, and rotate both after first sign-in via Ctrl+F recovery).
- The app reads **process environment only** — a `.env` file is not loaded
  by the app itself (VS Code `launch.json` `envFile` can inject it).
  `.env.example` is the committed template.
- Unset `LOCARIS_DATA_DIR` defaults to `data/` beside the project/jar
  (not the working directory). Explicit relative values are cwd-relative.
- ANSI/style assertions in tests only execute under a color profile; run
  with `CLICOLOR_FORCE=1 TERM=xterm-256color` to exercise them (plain runs
  pass vacuously for style asserts, by design).
- Prefer `clean` builds: the VS Code JDT language server compiles into
  `target/classes` and can race Maven / embed stale classes.

## Demo dataset (current scale)

`DemoDataSeeder` (demo mode auto-seeds; standalone:
`mvn compile exec:java -Dexec.mainClass=com.locaris.core.DemoDataSeeder`):

- **78 employees** (1 admin, 5 primary logins — doctor/reception/records/
  clerk/nurse — and 72 filler staff with shared published credentials
  `demo1234` / recovery `recover123`; primaries use their own passwords).
- **12 shelves** (`DEMO-A`…`DEMO-L`) with varied small capacity thresholds.
- **100 folders + 100 fictional patients** — every 13th archived,
  others loaned at −9/−4/−2 days so overdue/awaiting/missing states are
  populated after the startup lifecycle pass.
- **6 seeded requests** (every 16th folder) with refresh-consistent
  statuses (RESERVED holds are written onto the folders).
- Seeding is idempotent and batch-based (one write per file). Restart
  seeds claim/record nothing new when the demo claims already exist.
  At this scale seeding is fast; account hashing parallelism stays
  bounded by `availableProcessors()` clamped to 1–8 — never hard-code
  thread counts.

## Architecture notes that matter for safe changes

- **Synchronization:** every multi-step service compound runs under
  `synchronized(storage)` on the shared store instance (reentrant).
  The TUI is single-threaded; concurrent writers are the daily
  lifecycle scheduler, the JGit sync scheduler (decentralized), and
  CentralServer client threads (centralized master). Keep new
  compounds inside that monitor. Note for centralized clients the
  monitor serializes only threads inside one client process — two
  clients can still race whole-file writes at the master (documented
  limitation; single active client recommended).
- **Fresh-actor authorization:** services re-read the actor from storage
  on every mutation (`AuthorizationService.requireActive`, etc.). TUI
  gates use the login snapshot for display only — never trust them for
  security decisions.
- **Caches (stamp-validated, keyed by file mtime+size):**
  `Storage.readList`, `PatientService.list` / `ArchiveService.list`
  sorted caches, `NotificationService` sentToday/lastReminder index,
  `PolicyService` load cache, and the TUI table row cache in
  `LocarisTui.refreshTable` (key includes all record stamps + screen/
  overlay/query/user/candidate selection). If you add a new cache,
  follow the same stamp pattern and invalidate on writes.
- **Durability:** normal writes are temp-file + fsync + atomic move.
  `beginBulkLoad()/endBulkLoad()` (demo seeding only) defers fsyncs and
  flushes tracked dirty files/dirs at the end.
- **Backups:** `backups/` keeps the newest 10 snapshots, each file set
  stamped `<datetime>-<rand>-<filename>` plus a `.complete` marker
  written last. A startup backup is taken whenever record files exist;
  another on shutdown.
- **Lifecycle persistence:** `MissingService.applyLifecycle` writes
  folders → log entries (+audit events) → notifications (batched), and
  backfills lost MISSING log entries/notifications on later passes.
  Keep that ordering.
- **Logs rename (2026-12-13):** the former "Movement log" is now **Logs**
  everywhere: `LogEntry` model, `records/logs.json`
  (`Storage.LOGS`). `Storage.initialize()` migrates a legacy
  `transactions.json` into `logs.json` (move, or merge-by-id when both
  exist, preserving the legacy file as `transactions.json.migrated`)
  after the startup backup. Role-based UI redesign, front/back modular
  split, and all three modes are implemented (2026-12-13); remaining
  residuals are tracked in `docs/FOLLOWUP_FIX_PLAN.md`.
- **Request queue:** priority (Emergency→Routine) then FIFO;
  reserve-on-return holds (default 24h policy); `fulfill` enforces
  head-of-queue; direct checkout of an archived folder is blocked
  (restore first) — this is intentional and documented in the UI.
- **Menu:** digits `0`–`9` only (10 items, Employees is `0`); overlays via
  Alt+M/N/I/A/S/P; `q` opens the request queue, `Alt+Q` logs out to
  sign-in (Esc at sign-in or Ctrl+C exits). Dirty forms prompt before
  Alt-shortcut discards.

## Key files

| File | Role |
|---|---|
| `src/main/java/com/locaris/tui/LocarisTui.java` | TUI model/update/view (2,300+ lines) |
| `src/main/java/com/locaris/nodes/` (`Single`/`Centralized`/`Decentralized` only) + `modules/LocarisApplication.java` (`BackendSession` nested record) + `modules/NodeBackend.java` | front/back split: the three node classes themselves are the backends implementing `NodeBackend`; shared composition/runtime lives in `modules`; frontend-only `LocarisTui` consumes the interface |
| `src/main/java/com/locaris/core/DemoDataSeeder.java` | demo dataset generation |
| `src/main/java/com/locaris/modules/Storage.java` | JSON persistence, caches, backups |
| `src/main/java/com/locaris/services/*.java` | business services (see each file's javadoc) |
| `docs/TEST_GUIDE.md` / `docs/TEST_REPORT.md` | per-test explanations; keep counts in sync with surefire |
| `LOCARIS_IMPLEMENTATION_PLAN.md` | phase checklist + status |

## Known residuals (accepted, documented — not bugs to re-report)

- Desktop warning dialog on no-terminal failures auto-dismisses after 20s
  (`LOCARIS_NO_DIALOG=1` or `CI=true` opts out; skipped when headless).
- Multi-file writes are atomic per file, not transactional across files,
  on IO/power failure (lifecycle backfill covers the missing-folder case).
- Stamp caches can theoretically miss a same-size + same-mtime external
  edit; internal writes always invalidate.
- `CirculationService` accepts past due dates at service level (fixtures
  and the seeder rely on it); the TUI blocks past due dates.
- Demo filler accounts share one PBKDF2 hash pair (published demo
  credentials) — production accounts via the app always get unique salts.
- Centralized wire is plaintext and unauthenticated with no
  election/failover yet (trusted LAN only); decentralized merge
  conflicts need manual resolution in the working tree. See
  `docs/FOLLOWUP_FIX_PLAN.md` Problems 2–3.

## Optional next steps (if continuing the loop)

1. `git pull`, then `mvn clean verify` (expect 190 passing).
2. Run demo mode and click through Find/Patients/Missing/Queue; the
   demo dataset is now 100 folders, so lag is not expected. If Find
   renders ever feel slow at larger real-world scale, the next
   optimization is table-row virtualization in `refreshTable` (only
   build the visible window) — careful: selection helpers use service
   lists, not table rows.
3. Re-run a dynamic probe round on any new change (temp data dirs only —
   never seed into the repo `./data` while testing).
4. Keep docs counts (190 tests; 78/12/100 demo dataset) in sync with
   surefire/seeder output whenever either changes.
