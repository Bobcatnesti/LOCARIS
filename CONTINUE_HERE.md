# LOCARIS — Handoff / Continue Here

Last updated: at commit `3d0e896` + the scale-up commit that adds this file
(latest `main` on https://github.com/Bobcatnesti/LOCARIS — run `git pull` first).

## What this project is

LOCARIS is a Java 21 terminal-UI application for paper medical-folder
tracking in a hospital records room. Phases 0–9 of
`LOCARIS_IMPLEMENTATION_PLAN.md` are complete. **All three modes are
implemented**: Single (local JSON), Decentralized (JGit-synced JSON
working tree), and Centralized (socket master/client; no auth/TLS/
election yet — trusted LAN only, see `docs/FOLLOWUP_FIX_PLAN.md`).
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
re-verified. `mvn -o clean verify`: **160 tests, BUILD SUCCESS** (Phase 2 role UI + demo scale-down landed 2026-12-13; see `docs/UI_ROLE_REDESIGN_PLAN.md`).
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

1. `git pull`, then `mvn clean verify` (expect 160 passing).
2. Run demo mode and click through Find/Patients/Missing/Queue; the
   demo dataset is now 100 folders, so lag is not expected. If Find
   renders ever feel slow at larger real-world scale, the next
   optimization is table-row virtualization in `refreshTable` (only
   build the visible window) — careful: selection helpers use service
   lists, not table rows.
3. Re-run a dynamic probe round on any new change (temp data dirs only —
   never seed into the repo `./data` while testing).
4. Keep docs counts (160 tests; 78/12/100 demo dataset) in sync with
   surefire/seeder output whenever either changes.
