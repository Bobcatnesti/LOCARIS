# LOCARIS Code and Architecture Guide

This document is a source-oriented map for developers who need to understand, run, debug, or extend LOCARIS. It describes the implementation currently in this repository. All three modes are implemented end to end behind the same services/UI: **Single Mode** (local JSON), **Decentralized Mode** (JGit-synced working tree), and **Centralized Mode** (master/client socket store — trusted LAN only: no wire authentication/TLS/election yet, see `FOLLOWUP_FIX_PLAN.md`).

For operator instructions and keyboard workflows, see [USER_GUIDE.md](USER_GUIDE.md). The project overview and original scope are in [README.md](../README.md). The visual target for the terminal interface is [latestUIReference.html](../latestUIReference.html).

## Handoff: read this first

If you are taking over development, this is the shortest safe path to understanding the current state:

1. Run `git status --short` and inspect the existing diff before editing. The working tree may contain uncommitted implementation work; do not run a reset, clean, or broad checkout to “start fresh.”
2. Read this guide's [project map](#3-repository-map), [storage notes](#7-storage-and-file-formats), [TUI method map](#16-tui-source-level-method-map), and [known consistency boundaries](#18-persistence-boundaries-and-failure-semantics).
3. Use a disposable data directory and run `mvn clean verify` before changing code. For the interactive launch, use a real PTY terminal with Java 21+ and Maven.
4. Confirm behavior in the UI for changes involving key routing or layout. Automated model tests do not fully emulate terminal emulators or container workspace lifecycle.
5. Centralized mode is trusted-LAN only until the FOLLOWUP B1–B3 hardening lands (no auth/TLS); decentralized merge conflicts still need manual resolution (FOLLOWUP C1/C2).

### Current implementation boundary

Implemented: local sign-in/registration/recovery, JSON-backed patients/folders/shelves, search/listing, shelf capacity, checkout/return/ward transfer, archive/restore, overdue calculation and local reminder history, logs, dashboard metrics, backups on normal shutdown, role-based UI workspaces with service-enforced authorization, shared-owner concurrency per data directory (first starter serves the store on loopback, later starters attach), and the TUI interaction loop — in Single, Decentralized (JGit sync), and Centralized client modes.

Not implemented: actual email/SMS reminders, medical record storage, encryption at rest or in transit, transactional multi-file writes, centralized wire authentication, leader election/failover, and in-app JGit conflict resolution. Treat these distinctions as delivery boundaries when estimating work or describing the product.

### Fast environment check

```bash
java --version
mvn --version
test -t 0 && test -t 1 && echo 'PTY available'
git status --short
mvn clean verify
```

Before launching, point `LOCARIS_DATA_DIR` at a writable, disposable directory for development. Keep production-like data outside the source tree and on storage that persists beyond a code-server container restart.

## 1. Project at a glance

LOCARIS is a Java 21+ terminal application for indexing physical patient folders and tracking their physical location, checkout, return, ward transfer, archive, and missing status. It stores local JSON files; it is not an electronic medical record and does not store clinical histories.

The normal runtime path is:

```text
Main
  └─ Config
  └─ Logs
  └─ Single.start
       └─ LocarisApplication.initialize
            ├─ Storage.initialize
            ├─ AuthenticationService + EmployeeInitializer
            ├─ PatientService / ShelfService / ArchiveService
            ├─ CirculationService / DashboardService
            └─ LocarisTui → TUI4J Program → terminal event loop
```

The TUI translates keyboard events into service calls. Services validate rules and use a storage boundary. `Storage` is the current local JSON implementation. This keeps screen rendering separate from business rules and filesystem details.

## 2. Build and run

### Requirements

- JDK 21 or newer. `pom.xml` sets `maven.compiler.release` to 21.
- Maven 3.x.
- An interactive terminal that provides a PTY, supports ANSI escape sequences, and uses UTF-8. In code-server/Coder, use its integrated terminal, not an output pane.
- For the first build, access to Maven repositories so Maven can download project dependencies. Once dependencies are cached, the application’s Single Mode operation itself does not contact a server.

### Linux, Ubuntu minimal, and code-server

Check the environment:

```bash
java --version
mvn --version
printf 'TERM=%s\n' "$TERM"
locale charmap
test -t 0 && test -t 1 && echo 'Interactive terminal available'
```

Run checks and launch:

```bash
mvn clean verify
mvn exec:java -Dexec.mainClass=com.locaris.Main
```

If the minimal image does not include a JDK or Maven, install/provision those in the container image or workspace configuration. A terminal without a PTY cannot correctly support raw keyboard input, resizing, and the alternate screen used by the TUI. Keep the chosen data directory on writable persistent storage if records must survive workspace/container replacement.

To use a persistent location:

```bash
export LOCARIS_DATA_DIR="$HOME/locaris-data"
mvn exec:java -Dexec.mainClass=com.locaris.Main
```

`TERM` should identify an ANSI-capable terminal (code-server commonly sets `xterm-256color`). A UTF-8 locale is recommended so names and box-drawing characters render correctly. Avoid redirecting stdin/stdout when launching the interactive app.

### Windows PowerShell

```powershell
java -version
mvn -version
mvn clean verify
mvn exec:java "-Dexec.mainClass=com.locaris.Main"
```

### Demo dataset

The optional seeder adds clearly fictional `DEMO-` data and demo shelves. It is repeatable: existing demo IDs are left in place. It uses the same configured data directory as the application.

```bash
mvn compile exec:java -Dexec.mainClass=com.locaris.core.DemoDataSeeder
```

Do not use demo information to represent real patients.

## 3. Repository map

```text
src/main/java/com/locaris/
├── Main.java                     process entry, mode dispatch, top-level failure reporting
├── Config.java                   environment configuration and path/port parsing
├── core/
│   └── DemoDataSeeder.java       optional fictional data setup
├── nodes/                        the three node backends themselves (one file per mode, nothing else)
│   ├── Single.java               Single node backend (implements NodeBackend; local files)
│   ├── Centralized.java          Centralized node backend (client: NodeBackend over remote store; master: serves only)
│   └── Decentralized.java        Decentralized node backend (implements NodeBackend; JGit sync)
├── models/                       immutable domain records and status enum
├── storage/RecordStore.java      persistence interface / service-facing boundary
├── modules/
│   ├── LocarisApplication.java   shared backend runtime: composition/lifecycle, nested BackendSession record
│   ├── NodeBackend.java          backend contract the one shared frontend depends on
│   ├── Storage.java              local JSON, JSONL, atomic writes, backups
│   ├── Logs.java                 append-only application log helper
│   ├── auth/                     login, registration, recovery, password hashing
│   └── network/                  PortChecker (master bind check only)
├── sync/
│   ├── SyncStatus(Provider).java sync snapshot seam for the Sync screen
│   ├── jgit/                     JGitRecordStore + JGitSyncService (decentralized)
│   └── remote/                   CentralServer (master) + RemoteRecordStore (client)
├── services/                     business operations and validation at domain boundary
├── tui/                           TUI4J model, keyboard event routing, rendering, styles
├── identity/UuidGenerator.java   UUID generation
└── utils/Validation.java          shared input normalization and validation
src/test/java/com/locaris/         persistence/service and TUI behavior tests
docs/                              operator and developer guides
```

`target/` is generated by Maven. `data/` is runtime content, not source. Do not commit real patient data, local credentials, or logs.

## 4. Startup and application lifecycle

### `Main`

`com.locaris.Main` is the executable entry point. It builds `Config`, initializes file logging, records the node label/mode, and dispatches to the selected mode. It catches startup exceptions, prints a concise message to stderr, records the failure, closes logging, and exits nonzero on failure.

All three modes dispatch to their node entry point (`single`/`decentralized`/`centralized`); unknown mode names fail explicitly. Only a centralized *master* binds a listener, so only that path pre-checks the port.

### `Config`

Configuration comes from environment variables; the Java code does not automatically load `.env` files.

| Variable | Default | Current meaning |
|---|---|---|
| `LOCARIS_MODE` | `single` | Mode dispatch: `single` / `centralized` / `decentralized` |
| `LOCARIS_DATA_DIR` | beside artifact | Root for local data. Unset = `data/` beside the project/jar; explicit relative = cwd-relative |
| `LOCARIS_NODE_ID` | `unknown-node` | Display/log label (also JGit commit identity) |
| `LOCARIS_NODE_IP` | `127.0.0.1` | Centralized master bind address; default master host for clients |
| `LOCARIS_NODE_PORT` | `6403` | Centralized master bind port; Single opens no listener |
| `LOCARIS_CENTRALIZED_ROLE` | `master` | `master` (serves, no TUI) or `client` (connects outbound) |
| `LOCARIS_MASTER_HOST` / `LOCARIS_MASTER_PORT` | node IP / `6403` | Master a centralized client connects to |
| `LOCARIS_GIT_REMOTE` | _(blank)_ | Decentralized JGit remote (e.g. `file://` bare repo); blank = local-only |
| `LOCARIS_SYNC_PEERS` | _(blank)_ | Extra decentralized peers (informational in the JGit POC) |
| `LOCARIS_SYNC_INTERVAL_MINUTES` | `5` | Background sync interval (1–1440) in network modes; invalid falls back to 5 in Single |
| `LOCARIS_ADMIN_PASSWORD` / `LOCARIS_ADMIN_RECOVERY_CODE` | defaults | Bootstrap admin overrides (production first launch only; demo mode always uses the published demo credentials) |
| `LOCARIS_DEBUG` | `false` | Enables additional startup diagnostics such as port status |

### `LocarisApplication` and `Single`

`Single.start(config)` owns the app in try-with-resources. `modules.LocarisApplication.initialize(config)` composes the mode's backend via `ModeStores` (storage, services, sync provider/lifecycle), creates the default account if there are no employees, packs everything into its nested `BackendSession` record, wraps it in that node's backend — `nodes.Single`, `nodes.Decentralized`, or `nodes.Centralized` (client), which themselves implement `modules.NodeBackend` (they are the only files in `nodes/`) — and returns the backend runtime. `run()` hands the `NodeBackend` to the frontend-only `LocarisTui` (its primary constructor takes a `NodeBackend`; the former 14-service constructor remains as a delegating test harness) and starts TUI4J with its alternate screen. The same UI therefore runs unchanged over local-file, JGit-synced, and remote-master architectures; per-mode divergence belongs inside the node classes/`ModeStores`, never in the frontend. `close()` asks local storage for a shutdown backup. This composition root (shared runtime in `modules`, per-mode backends in `nodes` — there are intentionally no per-node wrapper classes and no `TUIBackend` type) is the right place to wire a new service into the frontend.

## 5. Domain model

Models are Java records, which make the persisted shapes explicit and discourage UI code from mutating domain state in place.

| Model | Purpose and key relationships |
|---|---|
| `Patient` | Stable ID, human patient number, name, optional date of birth/phone/notes, creation time |
| `FolderRecord` | Stable ID, patient ID, folder number, shelf or archive location, optional exact `slotLabel`, status, borrower/department/runner/due date, activity and creation dates, missing date, claim fields (claimant, recorder, timestamp, expiry), and reservation hold fields |
| `Shelf` | Stable ID, shelf code, cramped/full capacity thresholds, creation time |
| `LogEntry` | Movement/audit history entry: action, folder, actor, borrower, department, runner, from/to, timestamp, note |
| `Employee` | Username/display name/role, password and recovery hashes, creation time, active flag |
| `DashboardStats` | Calculated counts for patients, folders, available shelves, borrowed, overdue, awaiting confirmation, missing, reserved holds, archive candidates, archived |
| `FolderStatus` | `ON_SHELF`, `BORROWED`, or `MISSING`; archive is represented separately by `FolderRecord.archived` |

Records link by stable IDs (`FolderRecord.patientId`), not display names. Human-readable patient, folder, and shelf numbers are separately checked for duplicates by service methods. UUIDs are generated through `UuidGenerator.generateV7()`.

## 6. Services and business rules

Services accept `RecordStore` (currently the `Storage` implementation) rather than opening files themselves. Exceptions for invalid user operations are generally `IllegalArgumentException`; filesystem failures use `IOException`. The TUI catches these at the interaction boundary and displays a notice while logging the failure.

### `PatientService`

- Lists patients sorted case-insensitively by name and looks up by ID or patient number.
- Creates and updates patient records, normalizes identifiers, checks required fields and duplicate patient numbers.
- Refuses deletion while any folder references that patient. The folder must be removed first.

### `ShelfService`

- Lists shelves, looks up codes, creates/updates capacity thresholds, and protects referenced shelves from deletion.
- `views()` calculates occupancy from folders that are not archived, hold no borrowed/missing status, and are `ON_SHELF` (a live reservation keeps the folder on the shelf, so it still occupies capacity); borrowed/missing/archived folders do not occupy shelf capacity.
- Capacity is `AVAILABLE` below the cramped threshold, `CROWDED` from the cramped threshold up to but excluding full, `FULL` exactly at full, and `OVER_CAPACITY` above full. With the defaults (50/60) that is 0–49 Available, 50–59 Cramped, 60 Full, 61+ Over capacity. Classification never blocks circulation.
- Threshold rule: cramped is at least 1 and full is greater than cramped. The persisted JSON keys (`crampedAt`) are kept for legacy compatibility; the UI displays the **Cramped** wording while the internal enum constant remains `CROWDED`.

### `ArchiveService`

- Owns folder creation (with optional `slotLabel`), lookup, update, deletion, archive, and restore. The service receives an injected `Clock` and an optional `PolicyService`; without a policy service it falls back to the documented six-month rule.
- A new folder must reference an existing patient and shelf; folder numbers are unique.
- Borrowed or missing folders cannot be archived, and neither can a folder with a live reservation hold. Archive moves a folder to `ARC-01`; restore returns it to its recorded shelf and fails if that shelf no longer exists.
- `candidates()` returns on-shelf, unreserved folders whose `lastActivity` is at least `PolicyService.Policies.archiveInactiveMonths` (default 6) in the past, oldest first. `approveCandidates(actor, ids)` is Records Officer/Admin only, archives every still-eligible folder (folders borrowed after the list was drawn are skipped), and appends an `ARCHIVE_APPROVED` audit event per folder. Archiving is never automatic.
- It does not itself create transaction entries. Callers that perform an archive/restore movement also call the corresponding `CirculationService` history method.

### `CirculationService`

- Checkout only accepts `ON_SHELF` folders. Borrower and ward are required; runner is optional; absent due date defaults to three days from today at the service layer.
- Return only accepts `BORROWED` folders, clears holder/ward/runner/due date, and returns status to `ON_SHELF`.
- Ward transfer only accepts borrowed folders and updates destination ward and optionally runner.
- Mark missing from Circulation allows borrowed folders (holder/runner/due date preserved so the dashboard still shows who had it) and rejects archived or already-missing folders; `MissingService.markMissing` is the dashboard workflow variant, which additionally notifies staff.
- Reminder is in-app: `MissingService.remind` writes a `Notification` for the chosen employee and records a local transaction. There is no email, SMS, or remote notification integration.
- Each movement adds a `LogEntry` and appends a compact event to `events/audit.jsonl`.

### `MissingService`

Derives the 3-day `AWAITING_CONFIRMATION` and 7-day `MISSING` stages from policy values and the injected `Clock`. Claims store the claimant employee ID, recorder, timestamp, and a policy-based expiry (default 7 days). `markFound` returns a missing folder to the shelf; `markMissing` supports the manual dashboard action. `applyLifecycle` is safe to call on startup, daily, or before rendering and sends at most one notification per folder and type per day.

### `NotificationService`

Stores per-employee in-app notifications in `records/notifications.json`. The inbox is filtered to the signed-in account; unread/read state is persisted. `sentToday` enforces the one-reminder-per-folder-per-day cooldown. There is no external delivery channel.

### `RequestService`

Stores folder requests in `records/requests.json`. Active requests are ordered by priority (Emergency, Urgent, Routine) and then creation time. `create` rejects duplicate active requests for the same folder and requester. `refresh` promotes the first request for an available folder to `READY`, or to `RESERVED` when the requester chose *reserve when returned*, and expires holds after the policy duration so the next request is promoted. `fulfill` performs the checkout itself and records the borrower and runner. `circulation.setRequestHook(requests)` lets a direct checkout close a matching open request and lets a return trigger the next reservation. `release` is limited to the Records Officer or an administrator and requires a reason; every queue action is audited.

### `DashboardService`

Calculates counts from current stored records using the injected clock and policies. Overdue means a borrowed folder has a due date strictly before today; due today is not overdue. Awaiting confirmation mirrors the missing lifecycle (at least the policy's awaiting days overdue, without having reached the missing stage). Reserved counts live reservation holds, archive candidates reuses `ArchiveService.candidates()` when available, and the available shelf count is based on the `AVAILABLE` capacity classification.

### `BarcodeService`

Pure-Java Code 128 code set B encoder (start/data/checksum/stop symbol values expanded to bar/space modules). `renderLabel` draws a PNG with the folder number, shelf, and optional slot; `exportLabel` writes it under `<data>/labels/`. `normalizeScan` strips scanner whitespace/line endings and upper-cases the value, and `resolveScan` maps a scanned value back to a folder, so scanner input behaves exactly like typed text in search and checkout forms. The TUI exports a label with `b` on the Find folder and Archive screens. Find search also matches the query's scan-normalized form, so `f- 00001`-style input finds `F-00001` while multi-word typed searches keep matching on the raw text.

## 7. Storage and file formats

`RecordStore` is the persistence seam. `Storage` implements it with Jackson JSON and Java time support. All current services share the `Storage` instance created at startup.

```text
<LOCARIS_DATA_DIR>/
├── records/
│   ├── employees.json
│   ├── patients.json
│   ├── folders.json
│   ├── shelves.json
│   ├── logs.json
│   ├── notifications.json
│   └── requests.json
├── events/audit.jsonl
├── config/system.json
├── config/policies.json
├── backups/
└── logs/locaris.log
```

Record files are JSON arrays of model objects. The reader also accepts the older keyed-object JSON format for compatibility; the next write stores that list as an array. Audit history is JSON Lines: one compact JSON object per line. The log is human-readable text.

`Storage.initialize()` creates directories and empty files. A missing file reads as an empty array, while a zero-byte or malformed/wrong-shape file fails instead of silently appearing empty. Writes use a temporary sibling file followed by atomic replacement when supported, with a regular replacement fallback. `synchronized` methods serialize access within this single application process; this is not cross-process locking or multi-node consistency.

On normal shutdown, `backup()` copies record files, audit history, and system/policy configuration into `backups/` with a shared timestamp prefix. Backups are copies, not an automated restore mechanism. Back up the entire data directory to durable storage regularly and test restore procedures before relying on them. JSON files and backups are **not encrypted at rest**; filesystem access controls are important.

Do not hand-edit JSON while LOCARIS is running. If data looks damaged, stop the app, make a copy of the whole data directory, inspect the relevant file, and restore a known-good backup or repair the copied file before replacing anything.

## 8. Authentication

`AuthenticationService` reads employees through the store, matches active usernames case-insensitively, and checks a password hash. Registration rejects duplicate usernames and stores only hashes. Recovery verifies the recovery code and replaces the password hash.

`PasswordService` uses PBKDF2-HMAC-SHA256 with a random 16-byte salt and 120,000 iterations for new hashes. The encoded hash stores the algorithm tag, iteration count, salt, and derived key. Verification bounds accepted iteration counts and compares derived bytes using `MessageDigest.isEqual`.

`EmployeeInitializer` creates a starter account only when the employee list is empty: username `admin`, password `admin123`, recovery code `LOCARIS1`. Treat these as bootstrap credentials. Sign in and register a private account, then change/recover the starter password and protect local data. The application does not currently provide role-based authorization or encryption of patient data files; an account login is not an OS-level data access boundary.

## 9. TUI implementation and navigation

### Libraries and model loop

`LocarisTui` implements TUI4J's Bubble Tea-compatible `Model`. The normal cycle is `init()` → key/window `Message` → `update(message)` → `view()`. `update` changes the UI state and may return a `Command`; `view` renders the current state as text. TUI4J provides the program loop and reusable text input, cursor, table, styling, and layout primitives. `TuiStyles` centralizes the palette and panel border styles.

The TUI receives service instances in its constructor. This makes the presentation layer independent of filesystem paths and lets smoke tests drive the model with synthetic key messages. It is still a large screen/controller class: when extending it, prefer extracting a focused component only when it reduces state coupling and can be exercised independently.

### State concepts

- `user == null` means the authentication screens are active.
- `AuthView` selects login, registration, or recovery.
- `screen` is the selected horizontal menu index; `MENU` defines order and labels.
- `contentZone` chooses whether arrow navigation is in the menu or page content.
- `queryFocused` and `tableFocused` distinguish Find Folder search from result-row navigation.
- `formKind`, `fields`, `fieldLabels`, and `fieldFocus` describe the active form and its inputs.
- `pendingAction` holds a delete confirmation state.
- `width` and `height` are updated from terminal resize messages; rendering uses these dimensions.
- `notice` and `noticeStyle` render success/error feedback.

### Menu and primary keys

The menu indices are Find folder (1), Check out (2), Return (3), Ward transfer (4), Request queue (5), Shelf capacity (6), Archive (7), Logs (8), Patients (9), Employees (0). (Menu item 5 replaced the former Overdue screen, whose function is covered by the missing dashboard and Find; the queue is also reachable any time via `q`.) Menu shortcuts remain digits only; overlays use Alt keys instead of adding an eleventh menu item. From the menu, left/right changes selection, number keys jump directly, and down enters content. Up returns to the menu; up/down also navigate between form inputs and table rows depending on the current state. Forms accept Enter to advance/submit and Tab remains available. `Alt+N` opens a new patient/folder form, `Alt+S` opens a shelf form, `Alt+P` opens the operational policy form, `Alt+M` opens the missing dashboard, `Alt+I` opens the notification inbox, `q` opens the request queue, `Alt+A` opens the archive-candidates overlay (Space selects, `a` approves selected, `p` approves all), and `Alt+Q` logs out to the sign-in screen after authentication (`Esc` at sign-in, or Ctrl+C anywhere, exits). `b` exports a Code 128 label for the selected folder on the Find folder and Archive screens. The TUI contains no operating-mode branching; "Single Mode" appears only as display text.

The exact behavior is implemented in `LocarisTui.updateApplication`, `updateForm`, `handleScreenKey`, and the state/render helper methods. When changing navigation, update the state transitions and corresponding help text together, then update `LocarisTuiSmokeTest` so regression coverage describes the intended interaction.

### Adding a screen action

1. Add/adjust the view-specific behavior in `handleScreenKey` or a focused handler.
2. Call a service for domain changes; do not edit files in the TUI.
3. Show a useful success/error notice and log unexpected failures.
4. Ensure the view refreshes its rows and selected cursor after changes.
5. Update bottom keyboard hints and the user guide.
6. Add/update a TUI model test for the key path and a service test for the business rule.

### Layout and width behavior

The model records terminal width and height from `WindowSizeMessage`; the view composes header, metric cards, horizontal menu, page panel, and bottom help. Table column widths are calculated based on terminal space and content needs in the TUI helper code; narrow terminals may require truncation. Always verify rendered lines at small, typical, and wide sizes after layout changes. ANSI styling means visual cell width can differ from Java string length for non-ASCII text; avoid assuming every Unicode glyph occupies one terminal column.

## 10. Validation, errors, and logs

`Validation` is the shared helper for required/optional text, ISO date parsing (`YYYY-MM-DD`), and positive integers. Domain services add uniqueness and reference checks. TUI form submission catches failures, places the message in the visible notice area, and writes diagnostic context through `Logs`.

`Logs.initialize` opens `<data-dir>/logs/locaris.log` in append mode. The log helper deliberately does not write to the terminal while the full-screen TUI is running. `Logs.error` records the message and exception message; it currently does not print a full stack trace. If a problem needs deeper diagnosis, reproduce it, inspect the log, and consider adding structured contextual logging without leaking passwords, recovery codes, or sensitive patient notes.

## 11. Tests and what they cover

Run:

```bash
mvn test
# or compile, test, package, and run verification lifecycle checks:
mvn clean verify
```

`SingleModePersistenceTest` uses a temporary directory and currently exercises:

- Local record creation and persistence after reopening storage.
- Shelf occupancy calculation.
- Checkout, overdue calculation, invalid repeated checkout, return, and audit event creation.
- Password hashing, authentication, duplicate account rejection, and recovery.
- Clear failures for empty or invalid JSON storage.
- Shutdown backup file set.

`LocarisTuiSmokeTest` drives the TUI model with synthetic window and key events. It checks the login frame dimensions, sign-in/menu rendering, navigation, forms, failed patient/folder creation rollback, delete confirmation, the policy form, the missing dashboard and inbox shortcuts, the request queue and label export, the archive-candidates approval flow, and rendering at the 80×24 and 120×34 reference layouts (no line wider than the terminal). These are model tests; they do not replace trying the app in a real terminal emulator or validating Coder/Ubuntu packaging.

Phase acceptance suites live under `src/test/java/com/locaris/acceptance/` and use `TestWorld` with `MutableClock`: identity/roles, policy configuration, missing lifecycle, queue/reservations, barcodes, archive policy (six-month boundary, exclusions, batch approval), shelf capacity (49/50/59/60/61 boundaries, occupancy exclusions, dashboard counts), service authorization, legacy compatibility, and the demo seeder. See `docs/TEST_REPORT.md` for the full result table.

When adding behavior, put rules in a service test; use a temporary directory (`@TempDir`) so tests cannot modify the developer's real data. Add a TUI test for keyboard interaction/rendering separately. Avoid tests that rely on the current working directory or real patient data.

## 12. Safe extension points

### New domain feature

Define or extend a model only for persisted/domain state. Put rules and persistence calls in a focused service that accepts `RecordStore`. Wire it once in `LocarisApplication.initialize`, pass it to `LocarisTui`, add a screen/form interaction, then cover it with service and TUI tests. Keep input parsing at the UI edge and invariant checks in the service so other future clients cannot bypass the rules.

### New storage implementation

Implement `RecordStore` for the needed persistence operations and inject it into services. `Storage` is currently more capable than the minimal interface because it also handles initialization, event reads, paths, and backups; avoid depending on concrete-only methods in new business logic. If the interface grows, keep local storage behavior stable and cover each implementation with shared contract tests.

### Centralized/Decentralized modes

Both modes now compose through `storage/ModeStores` behind the same services (see `docs/UI_ROLE_REDESIGN_PLAN.md` Phases 5–7):

- **Decentralized** (`LOCARIS_MODE=decentralized`): `sync/jgit` — `JGitRecordStore` delegates to local `Storage` in a git working tree (whole-list JSON); `JGitSyncService` commits, fetches/merges, pushes to `LOCARIS_GIT_REMOTE` (bare `file://` remote works; blank = local-only). JGit 7.8.x is in `pom.xml` and referenced only from `sync/jgit` (8.x needs Java 25). Conflicts surface in the Sync screen status.
- **Centralized** (`LOCARIS_MODE=centralized`): master role (`LOCARIS_CENTRALIZED_ROLE=master`, the default) runs `sync/remote/CentralServer` over its local Storage and serves no TUI; client role connects with `RemoteRecordStore` to `LOCARIS_MASTER_HOST`/`LOCARIS_MASTER_PORT` (or the ordered `LOCARIS_MASTER_HOSTS` failover list). The wire protocol is newline-delimited JSON (`hello`/`election`/`ping`, `readList`/`writeList`/`appendEvent(s)`/`recordStamp`/`pathStamp`/`readJson`/`writeJson`/`auditTail`), with a shared-token handshake (required off-loopback), optional TLS, optimistic-concurrency stamps on conditional writes, and automatic standby failover (`sync/remote/FailoverService`: replication, epoch fencing, quorum leases for >=3 voters — see `docs/ARCHITECTURE.md` §5). Treat plaintext mode as loopback/trusted-LAN only. `PortChecker` remains only for the master's bind pre-check; the old `modules/network` stub classes were removed.

## 13. Troubleshooting checklist

| Symptom | Check |
|---|---|
| Maven cannot resolve dependencies | First build requires Maven repository access; check proxy/network and Maven settings. |
| `UnsupportedClassVersionError` | Runtime Java is older than the class target; use JDK/JRE 21 or later. |
| TUI input is broken or exits immediately | Launch in a real PTY terminal, not a pipeline/output pane; check `test -t 0` and `test -t 1`. |
| Box characters or names render incorrectly | Use a UTF-8 locale and a Unicode-capable terminal font. |
| Cannot create files | Check `LOCARIS_DATA_DIR`, directory ownership, and write permission. |
| Records disappear after container rebuild | Store `LOCARIS_DATA_DIR` on a persistent mounted workspace volume and back it up. |
| JSON parse or empty-file error | Stop the application, copy the entire data directory, then inspect/restore the affected file from backup. |
| Folder creation reports unknown shelf | Create the shelf first and use its exact code (case-insensitive lookup). |
| Shelf or patient deletion is refused | Move/delete dependent folders first; a shelf cannot be deleted while referenced. |
| Overdue count seems unexpected | Only borrowed folders with due date before today count as overdue. |
| Centralized client cannot connect / master unreachable | Clients reconnect automatically across `LOCARIS_MASTER_HOSTS` candidates and fence stale epochs; check the master/standby processes, hosts list, token match, and TLS truststore. The Sync screen (`Alt+Y`) shows the last error. |
| Decentralized node holds a merge conflict | Resolve the conflicted JSON files in the data directory (or with git), then sync again; see FOLLOWUP C1/C2. |

## 14. Dependency notes

`pom.xml` targets Java 21. Runtime dependencies are Jackson Databind and Jackson JSR-310 for JSON/Java time, TUI4J 0.3.5 for Bubble Tea-compatible model/update/view, Bubbles-style widgets, and Lipgloss-style rendering, plus Eclipse JGit 7.8.x (Java 17+; the 8.x line needs Java 25) used only by decentralized sync (`sync/jgit`). JUnit Jupiter is test scope. Maven Compiler, Surefire, and Exec plugins support compile/test/run workflows. There is no SQL/database dependency.

Keep dependency changes purposeful. Check that new libraries work on Java 21 and Linux containers, and prefer an existing TUI4J facility before adding a new UI dependency.

## 15. Privacy and operational boundary

This application indexes physical folders; it does not encrypt local files (at rest) or provide a hardened multi-user security boundary. It stores names, contact data, notes, account hashes, and log history as local files — in Decentralized mode those files live in a git working tree and sync to the configured remote (private remotes only: the tree contains password hashes), and in Centralized mode records travel over the wire with a shared-token handshake and optional TLS (plaintext is loopback-only unless explicitly acknowledged; see `docs/OPERATIONS.md` §5). Use fictitious data for development. Before any real deployment, the organization must decide access controls, data retention, backup encryption, recovery testing, audit policy, and applicable privacy requirements. Never commit runtime data or credentials.

## 16. TUI source-level method map

Use this map when you need to find a behavior quickly. Since the Problem-1 modular split, screen logic lives in `tui/screens/`, forms in `tui/forms/`, tables in `tui/TableBuilder.java`, frame rendering in `tui/ShellRenderer.java`, and key routing in `tui/KeyRouter.java`; `LocarisTui` is the thin shell.

| Concern | Current home | What to inspect when changing it |
|---|---|---|
| TUI startup/resize | `LocarisTui.init/update` (delegates to `KeyRouter`) | Window-size handling, blink forwarding, spurious-rune guard |
| Key routing | `tui/KeyRouter.java` (`updateApplication`, `updateForm`, `updateOverlay`, `handleScreenKey`, Alt shortcuts, overlay openers, `submitForm` dispatch) | Menu/content-zone transitions, pending-confirm and dirty-discard guards |
| Auth views | `tui/screens/AuthScreen.java` + shell `finishLogin` hand-back | Masked fields, enter/tab order, login completion |
| Screens | `tui/screens/*.java` (`view`/`handleKey`/`rows` over `ScreenContext`) | Per-screen hints, keys, selection helpers, delete/archive actions |
| Forms | `tui/forms/FormEngine.java` + per-kind form classes (`PatientForm`, `ShelfForm`, `EmployeeForm`, `PolicyForm`, `RequestForm`, `ReleaseForm`, `CirculationScreen` forms) | Field order/defaults, submit mapping by index, validation messages |
| Tables | `tui/TableBuilder.java` (`refreshTable`, stamp cache, row builders, `findFolders`, status coloring) | Cache keys (must keep user/query/stamp components), column fitting |
| Frame layout | `tui/ShellRenderer.java` (`view`, compact/ultra passes, grow pass) | Exact-fill geometry at 80x24/120x34, header/menu/footer composition |
| Notices/pending confirms | shell `showSuccess/showError/clearNotice`, `ScreenContext.askConfirmation` | PendingAction flows (delete confirm, dirty discard) |

The `ALL_SCREENS`/`visibleScreens()` role-filtered list in `LocarisTui` is the source of truth for menu order and number shortcuts (zero-based `screen` index vs one-based key numbers). `setScreen()` has special form setup for Check out, Return, and Ward transfer — review it when adding screens.

The view is recomputed from current model state, and several rendering helpers read service data. Keep `view()` and body helpers side-effect free: do not write data, generate identifiers, or perform a domain transition while rendering. Mutations belong in update/action/submission paths.

## 17. UI forms and their service mapping

Field order is significant because `submitPatient` and other submit methods consume a `String[]` by numeric index. When changing fields, update the initializer, submit mapping, help/error text, and tests together.

| Form | Current field order | Submit route |
|---|---|---|
| Login | username, password | `AuthenticationService.authenticate` |
| Register | username, display name, role/department, password, recovery code | `AuthenticationService.register` |
| Recover | username, recovery code, new password | `AuthenticationService.recover` |
| Patient + folder | patient number, DOB, full name, phone, notes, folder number, shelf code, slot (optional) | `PatientService` then `ArchiveService` (folder first on edit) |
| Employee (create) | username, full name, role, hospital ID, department, schedule, password, recovery code | `EmployeeService.create` |
| Employee (edit) | full name, role, hospital ID, department, schedule, active (yes/no) | `EmployeeService.update` |
| Policy | awaiting-confirmation days, missing-after days, claim-validity days, archive-inactive months, reservation-hold hours, reminder-cooldown hours, default cramped-at, default full-at, loan period | `PolicyService.update` |
| Folder request | folder number, requester username, priority, ward/department, runner (optional), reserve when returned | `RequestService.create` |
| Release hold | release reason | `RequestService.release` |
| Shelf | shelf code, cramped threshold, full threshold | `ShelfService.create` or `update` |
| Check out | folder number, borrower, ward/department, runner, due date | `CirculationService.checkout` |
| Return | folder number, returned by | `CirculationService.returnFolder` |
| Ward transfer | folder number, from ward, to ward, runner | `CirculationService.transfer` |

Patient creation is a two-record operation: first the patient is persisted, then its folder. If folder creation fails, the TUI attempts to delete the new patient as compensation and attaches rollback failure to the original exception. Patient editing updates the patient and then its linked folder (if one exists); this sequence is not a general transaction mechanism.

## 18. Persistence boundaries and failure semantics

Each individual JSON file replacement is designed to avoid a partially-written target: serialize to a temporary sibling and move it into place. That guarantee applies per file, not across several files. There is no write-ahead log or transactional coordinator.

For circulation, the service first updates the folder JSON, then appends a log entry to `logs.json`, then appends an event line to `audit.jsonl`. A process or disk failure between these operations can leave the folder state changed while one or both history records are absent. Similarly, failure appending the audit line occurs after the log file has been replaced. The current implementation surfaces such I/O errors but does not roll back all prior writes. This is a known consistency boundary to consider before using the app where log history requires stronger audit guarantees.

The `synchronized` keyword protects storage methods only inside one JVM instance. Two LOCARIS processes sharing one data directory are supported via the shared-owner loopback service (G2): the first starter owns and serves the store, later starters attach as clients, and every write is serialized on the owner's store (with optimistic-concurrency stamps on top). Do not bypass the owner by hand-editing record files while instances run. File replacement fallback behavior also depends on filesystem support; network-mounted or container overlay filesystems may have different durability properties. Atomic rename is not a substitute for backups or fsync-based durability guarantees.

If stronger consistency is needed, do not patch a one-off rollback into the TUI. Introduce a well-defined operation boundary in the service/storage layer, decide recovery semantics, and test injected failures at each write step. Keep those changes isolated so the simple local store remains understandable.

## 19. Change workflow for a developer under time pressure

1. **Confirm the screen/feature and rule.** Use this guide and search the named class/method before editing. Determine whether the behavior is presentation, domain logic, or persistence.
2. **Put the invariant at the service layer.** The TUI is not the only possible future caller; validate uniqueness, status transitions, and references inside the service.
3. **Keep persistence centralized.** Services use `RecordStore`; avoid direct `Files.*` or `Path` access outside the storage implementation and application setup.
4. **Use a temp data directory.** Unit tests should use `@TempDir`. Manual runs should set `LOCARIS_DATA_DIR` to disposable data instead of the real/default records.
5. **Cover the rule first or alongside the code.** Add service tests for business outcomes, invalid transitions, and persistence reload. Add TUI model tests for key routing and rendered output.
6. **Run verification.** `mvn clean verify`; then try the interactive flow in the target terminal if the change affects terminal handling/layout.
7. **Update the right docs.** Operator-visible key/field changes go in `USER_GUIDE.md`; architecture, extension points, and behavior caveats go here; project entry points go in `README.md`.
8. **Inspect the diff and data boundary.** Check for accidental runtime data, credentials, generated files, line-width regressions, and unrelated edits. Do not reset or overwrite pre-existing workspace changes.

For bug reports, record: menu/page, exact keys or inputs, expected behavior, observed behavior, terminal size, OS/JDK, `TERM`, and relevant error text from the visible TUI or `logs/locaris.log`. Reproduce with a clean temporary data directory when possible; this separates code defects from state left in an existing JSON dataset.

## 20. Compatibility notes and source assumptions

- Java records and APIs are compiled for Java 21. Do not raise the language/runtime requirement casually; check the deployment image and CI runner first.
- Dates are `LocalDate` for business dates and `Instant` for creation/history timestamps. JSON serialization registers Jackson's Java Time module and writes dates as ISO text rather than numeric arrays.
- Identifiers use a local UUIDv7-like generator in `UuidGenerator`. Do not treat IDs as secret tokens or authorization credentials.
- Search and duplicate matching are generally case-insensitive for human-entered patient/folder/shelf identifiers; preserve that behavior when adding indexing or alternate storage.
- `Storage.readList` tolerates array records and the legacy object keyed by ID, but it does not silently ignore invalid entries. Migration tools should preserve IDs and validate relationships before replacing source data.
- The app has no SQL, database server, JGit, or required LOCARIS network service in Single Mode. Do not introduce one merely to simplify local persistence.
- TUI layout and input depend on the terminal emulator. Model smoke tests validate key state transitions and frame dimensions, but cannot prove every terminal's color palette, Unicode width, or resize behavior.
