# LOCARIS
### Location and Organization of Clinical Archives and Records Indexing System

A Java-based system for indexing, locating, borrowing, tracking, and archiving physical patient folders.

---
> This delivery implements **Single Mode**, **Decentralized Mode** (JGit sync), and **Centralized Mode** (master/client socket store with automatic standby failover) behind the same services (see [§VII](#vii-implemented-single-mode)).
---

## I. Introduction

In hospitals and multi-department clinics, paper patient folders remain important for legal and medical records even alongside digital tools, making proper storage and borrowing management vital for smooth patient care.

When doctors, nurses, and records clerks need to retrieve a patient's folder, knowing its exact shelf location and current holder determines how quickly medical staff can review previous health records during checkups or emergencies.

However, traditional paper logbooks in records rooms often cause daily problems, such as unrecorded folder transfers between wards, missing charts, doctors keeping folders too long, and overcrowded storage shelves.

Addressing these everyday tracking problems is essential to transforming manual logbooks into a reliable and traceable system. LOCARIS aims to improve physical folder indexing, prevent misplaced folders, establish borrower accountability, and speed up file retrieval.

## II. Statement of the Problem

### General Problem

Despite using paper logbooks and basic filing labels, hospital records rooms still experience lost patient folders, slow file retrieval, and overcrowded shelves because borrowed charts are not properly tracked.

### Specific Problems

This project aims to address the following core issues:

1. **Untracked Borrowing and Ward Transfers**

   How can the system record every folder checkout, doctor borrowing, and ward-to-ward handoff so records clerks can identify the exact location and current holder of any patient folder?

2. **Slow File Searches and Missing Folders**

   How can the system use barcode labels, clear shelf codes, and request queues to help staff locate folders faster and prevent delays during checkups or emergencies?

3. **Overdue Folders and Crowded Storage Shelves**

   How can the system provide automatic reminders for overdue returns and identify old, inactive patient folders that need to be transferred to long-term archive storage?

## III. Scope and Limitations

### Scope

LOCARIS focuses on indexing physical patient folders, tracking their locations and borrowing history, and managing long-term archive storage records for authorized hospital personnel, including records officers, clerks, doctors, and nurses.

The system covers:

- Unique patient folder numbering and identification.
- Shelf and storage location indexing.
- Folder location mapping and retrieval.
- Folder checkout and return tracking.
- Ward-to-ward folder transfer logs.
- Borrower and runner accountability.
- Automatic overdue reminders.
- Folder request queues.
- Archive schedules for inactive patient folders based on hospital policies.
- Shelf capacity monitoring and status classification.

### Shelf Capacity Classification

The system classifies shelf occupancy according to the following folder counts:

| Folder Count | Classification |
|---:|---|
| 0–49 | Available |
| 50–59 | Cramped |
| 60 | Full |
| 61 or more | Over capacity |

### Limitations

LOCARIS is designed strictly to index and track the physical location, borrowing history, and archive status of paper medical folders.

It does not:

- Store or scan complete medical histories into an Electronic Health Record (EHR) system.
- Handle patient appointment scheduling.
- Process hospital billing or payments.
- Provide medical diagnoses or treatment recommendations.

Furthermore, while the system enforces borrower accountability through digital checkout records and reminders, it cannot physically prevent folder damage, staff from returning folders to incorrect shelves, or unrecorded handoffs when personnel fail to follow the required procedures.

Accurate folder tracking ultimately depends on records clerks and authorized hospital personnel recording folder movements, borrowings, and returns promptly.

## IV. Project Objectives

The primary objective of LOCARIS is to develop a reliable physical medical folder indexing and tracking system that improves folder retrieval, borrowing accountability, storage organization, and archive management.

The system aims to:

- Reduce misplaced and unaccounted-for patient folders.
- Improve the speed and accuracy of folder retrieval.
- Maintain traceable borrowing and transfer records.
- Monitor overdue folders and return schedules.
- Improve shelf utilization and archive organization.

## V. Project Identity

| Property | Description |
|---|---|
| Acronym | LOCARIS |
| Full Name | Location and Organization of Clinical Archives and Records Indexing System |
| Project Type | Physical Medical File Indexing and Tracking System |
| Application Language | Java |
| Interface | Terminal User Interface (TUI) |
| Operating Modes | Single; Decentralized (JGit); Centralized master/client with automatic standby failover |
| Primary Purpose | Physical patient folder indexing and tracking |

## VI. Operating Modes

LOCARIS is designed to support three operating modes:

1. **Single Mode** — Runs independently on one machine with local storage and no network dependency.
2. **Centralized Mode** — Multiple machines communicate through an authoritative master node, with support for master election and failover.
3. **Decentralized Mode** — Multiple independent nodes communicate and synchronize their records without depending on one permanent central master.

The operating modes share the same application logic and core functionality while using different networking and synchronization implementations.

## VII. Implemented Single Mode

The current implementation is a local, file-backed application. It does not require a database, SQL, a network connection, or JGit.

### Run

Build once, then launch the shaded jar (or run via Maven exec instead):

**Windows (PowerShell)**

```powershell
mvn package
java -jar target\locaris-1.0-SNAPSHOT.jar
mvn exec:java "-Dexec.mainClass=com.locaris.Main"   # alternative without packaging
```

**macOS / Linux (bash/zsh)**

```bash
mvn package
java -jar target/locaris-1.0-SNAPSHOT.jar
mvn exec:java -Dexec.mainClass=com.locaris.Main     # alternative without packaging
```

#### Run on another computer / in GitHub Codespaces

**Another PC (no build):** install Temurin JDK/JRE 21+, download
[locaris-1.0-SNAPSHOT.jar](https://github.com/Bobcatnesti/LOCARIS/releases/download/latest/locaris-1.0-SNAPSHOT.jar)
from the latest Release, then launch from a terminal with the demo dataset:

```powershell
$env:LOCARIS_DATA_MODE = "demo"
java --enable-native-access=ALL-UNNAMED -jar .\locaris-1.0-SNAPSHOT.jar
```

```bash
LOCARIS_DATA_MODE=demo java --enable-native-access=ALL-UNNAMED -jar locaris-1.0-SNAPSHOT.jar
```

**GitHub Codespaces:** `Code` → `Codespaces` → `Create new codespace on main` — the
committed `.devcontainer/devcontainer.json` (Java 21 image) builds the jar on create.
Then in the terminal:

```bash
LOCARIS_DATA_MODE=demo LOCARIS_DATA_DIR=$PWD/data-demo java --enable-native-access=ALL-UNNAMED -jar target/locaris-1.0-SNAPSHOT.jar
```

The TUI runs in the terminal (no port to forward); the `data-demo` dataset persists
while the codespace exists. GitHub Actions runners are build-only (no interactive
terminal), so the runnable jar comes from Releases.

Runtime configuration is read from environment variables (template: `.env.example`):

| Variable | Default | Purpose |
|---|---|---|
| `LOCARIS_MODE` | `single` | Operating mode: `single`, `decentralized`, or `centralized` |
| `LOCARIS_DATA_MODE` | `production` | Data mode: `production` = empty database (bootstrap admin only; add records manually), `demo` = auto-generate the fictional demo dataset on startup |
| `LOCARIS_DATA_DIR` | `data` beside the project/jar | Local data directory. When unset, defaults to the `data` folder beside the project (or beside a copied jar) — *not* the launch folder — so double-clicking `target\locaris-1.0-SNAPSHOT.jar` still uses the project data. Explicit relative values resolve from the launch working directory |
| `LOCARIS_NO_DIALOG` | _(unset)_ | Set to `1`/`true` to suppress the desktop warning dialog shown when startup fails with no terminal (the message still goes to stderr and `logs/locaris.log`; `CI=true` also suppresses it; the dialog auto-dismisses after 20 seconds) |
| `LOCARIS_NODE_ID` | `unknown-node` | Node label shown in the TUI; also the JGit commit identity in decentralized mode |
| `LOCARIS_NODE_IP` | `127.0.0.1` | Centralized master bind address; default master host for clients |
| `LOCARIS_NODE_PORT` | `6403` | Centralized master bind port (Single opens no listener) |
| `LOCARIS_CENTRALIZED_ROLE` | `master` | Centralized role: `master` (serves records, no TUI), `standby` (replicates the leader and promotes automatically on missed contact), or `client` (runs the TUI against a master) |
| `LOCARIS_MASTER_HOST` / `LOCARIS_MASTER_PORT` | node IP / `6403` | Master a centralized client connects to |
| `LOCARIS_MASTER_HOSTS` | *(single host:port above)* | Ordered failover candidates (`host:port,host:port,...`); clients and standbys use this list, first reachable leader wins |
| `LOCARIS_MASTER_TOKEN` | *(none)* | Shared centralized wire token (required off-loopback; loopback-only dev masters warn loudly without one) |
| `LOCARIS_TLS_KEYSTORE` / `LOCARIS_TLS_TRUSTSTORE` (+`*_PASSWORD`) | *(none)* | TLS keystore (master) / truststore (client) for encrypted centralized traffic |
| `LOCARIS_GIT_USERNAME` / `LOCARIS_GIT_PASSWORD` | *(anonymous)* | HTTPS credentials for the decentralized git remote (env-only, never persisted) |
| `LOCARIS_FAILOVER_TIMEOUT_MS` / `LOCARIS_REPLICATION_INTERVAL_MS` | `5000` / `1000` | Standby promotion delay after missed leader contact / replication poll interval |
| `LOCARIS_GIT_REMOTE` | _(blank)_ | Decentralized JGit remote, e.g. a `file://` bare repository; blank = local-only commits |
| `LOCARIS_SYNC_PEERS` | _(blank)_ | Additional decentralized peers (informational in the JGit POC) |
| `LOCARIS_SYNC_INTERVAL_MINUTES` | `5` | Background sync interval, 1–1440 minutes, in network modes |
| `LOCARIS_ADMIN_PASSWORD` / `LOCARIS_ADMIN_RECOVERY_CODE` | defaults | Bootstrap administrator overrides for a fresh **production** data directory (demo mode always uses the published demo credentials) |
| `LOCARIS_DEBUG` | `false` | Enables startup diagnostics |

LOCARIS must be launched from an interactive terminal (it refuses to start without one, before any seeding; the explanation goes to stderr and `logs/locaris.log`, and as a desktop dialog when launched without a terminal outside headless environments), and concurrent instances on one data directory are supported in Single/Decentralized modes: the first starter (holding `locaris.lock` for its lifetime) becomes the shared owner and serves its store to later starters over a loopback socket (`owner.json` endpoint + persistent `config/owner-token.txt` in the data directory), so every record write is serialized on that one store; if the owner exits, the next starter takes over and attached instances reconnect to it automatically. (In centralized mode several clients may connect to one master. Compound edits are optimistic-concurrency checked (G5a): a whole-list write based on a stale read is rejected with a "Concurrent modification" error instead of silently overwriting — re-read and retry; the same protection applies between shared-owner instances locally.)

On a new data directory the bootstrap account is `admin` / `admin123`, with recovery code `LOCARIS1`. Create staff accounts through the `0 Employees` menu (administrator only) after signing in.

Two data modes control what happens on startup. The default **production** mode starts with an empty database (bootstrap `admin` only; add real records manually). **Demo** mode (`LOCARIS_DATA_MODE=demo`) automatically generates the full fictional dataset below, so the app is explorable immediately. Seeding is idempotent: rerunning it only fills missing records and never overwrites existing data.

#### Production mode — empty database, add records manually (default)

**Windows (PowerShell)**

```powershell
$env:LOCARIS_DATA_MODE = "production"   # default; may be omitted
$env:LOCARIS_DATA_DIR = ".\data-prod"   # fresh/empty folder = clean production database, no demo records
mvn package
java -jar target\locaris-1.0-SNAPSHOT.jar
```

**macOS / Linux (bash/zsh)**

```bash
export LOCARIS_DATA_MODE=production     # default; may be omitted
export LOCARIS_DATA_DIR=./data-prod     # fresh/empty folder = clean production database, no demo records
mvn package
java -jar target/locaris-1.0-SNAPSHOT.jar
```

1. **Log in with the bootstrap account `admin` / `admin123`** (recovery code `LOCARIS1`). On a fresh production database this is the *only* account that exists — there are no demo logins unless you seed them yourself (see Demo mode below).
2. Create shelves first (**6 Shelf capacity**, `n`) — folders must reference an existing shelf.
3. Add patients and their folders (**9 Patients**, or `Alt+N` from anywhere); an optional exact slot can be entered in the Slot field.
4. Create staff accounts (**0 Employees**, `n`) — administrators create and verify them; doctors require a hospital ID and schedule. Do not run the day-to-day records room on the shared bootstrap admin.
5. Press `Alt+Q` to log out back to sign-in, then log in with a newly created staff account.

#### Demo mode — fictional dataset, generated for you

**Windows (PowerShell)** (after building once, see Run above)

```powershell
$env:LOCARIS_DATA_MODE = "demo"
$env:LOCARIS_DATA_DIR = ".\data-demo"   # a separate folder keeps demo data out of production data
java -jar target\locaris-1.0-SNAPSHOT.jar
```

**macOS / Linux (bash/zsh)**

```bash
export LOCARIS_DATA_MODE=demo
export LOCARIS_DATA_DIR=./data-demo     # a separate folder keeps demo data out of production data
java -jar target/locaris-1.0-SNAPSHOT.jar
```

On startup the deterministic demo dataset described below is generated automatically (later startups only fill in anything missing). From VS Code, set `LOCARIS_DATA_MODE=demo` in `.env` instead — the committed `launch.json` already loads `.env` via `envFile`. Switching modes never deletes data: production → demo adds demo records into the same directory, and demo → production simply stops seeding (existing demo records remain, so use a fresh `LOCARIS_DATA_DIR` for a clean production database).

Alternatively, generate the same demo dataset on demand without leaving production mode — run this once from the project directory:

```text
mvn compile exec:java -Dexec.mainClass=com.locaris.core.DemoDataSeeder
```

This creates a deterministic demo dataset: **78 employee accounts**, **12 shelves**, and **100 folders** (each with its own fictional patient; on-shelf, overdue, missing, claims, and archived), plus a seeded request queue. It preserves existing records and can be rerun safely; rerunning only fills missing records. (Centralized demos: seed the *master's* data directory in Single demo mode first, then start the master — client-side seeding is skipped by design.)

Demo logins (all account recovery code `recover123`, except the bootstrap admin):

| Username | Password | Role |
|---|---|---|
| `admin` | `admin123` | Administrator |
| `doctor` | `doctor123` | Doctor |
| `reception` | `reception123` | Receptionist |
| `records` | `records123` | Records Officer |
| `clerk` | `clerk123` | Clerk |
| `nurse` | `nurse123` | Nurse |

The remaining demo accounts use `demo1234`.

### TUI controls

For a step-by-step setup, data-entry, and recovery walkthrough, see [the Single Mode User Guide](docs/USER_GUIDE.md).

The TUI follows the dark terminal reference in `latestUIReference.html`: teal focus borders, muted labels, metric cards, a navigation panel, bordered content screens, selected table rows, forms, and bottom keyboard hints.

Each role sees only its own workspace: the menu, digit jumps, Alt shortcuts, footer hints, and dashboard cards are filtered to what that role may use (Administrators see all ten menu items `1`–`0`; Doctor/Nurse see Find, Check out, Return, Ward transfer, Request queue, and their own Logs/dashboard counts; Clerk/Receptionist/Records Officer see their operational subsets — see `docs/UI_ROLE_REDESIGN_PLAN.md` §5). Menu numbers below describe the administrator layout; other roles are renumbered over their visible items only.

| Context | Controls |
|---|---|
| Navigation | `↑` returns to MENU, `↓` opens the selected view, `←`/`→` changes menu item, `1`–`9` and `0` jump directly, `q` opens the request queue, `Alt+Q` logs out to sign-in (`Esc` at sign-in exits) |
| Tables | `↑`/`↓` move through rows; `↑` from the first row returns to MENU |
| Search | Type a query, `Enter` to move to the table |
| Forms | `↑`/`↓` or `Tab` (and `Shift+Tab`) move between fields, `Enter` next/submit, `Esc` cancel; on the sign-in screen `↑`/`↓` also move between fields |
| Patients | MENU item 9; `n` add, `Enter` edit, `d` delete; `Alt+N` opens the new-patient form |
| Employees | MENU item 0 (administrator only); `n` create, `Enter` edit/verify, `a` activate/deactivate |
| Policies | `Alt+P` opens the operational policy form for administrators and Records Officers |
| Missing | `Alt+M` opens the missing dashboard; `←`/`→` or `1`/`2` tab, `b` remind borrower, `r` remind runner, `c` claim, `m` mark missing, `f` mark found |
| Inbox | `Alt+I` opens in-app notifications; `r`/`Enter` mark read, `a` mark all read |
| Requests | MENU item 5 (or `q`) opens the request queue; `n` new request, `f` fulfill, `c` cancel, `x` release a reservation hold with a reason |
| Archive candidates | `Alt+A` (Records Officer/Admin); `space` select, `a` approve selected, `p` approve all |
| Shelves | `n` add, `Enter` edit thresholds, `d` delete |
| Find folder | type/scan in Search, `c` check out, `r` return, `t` transfer, `a` archive/restore, `m` mark missing, `b` export barcode label, `q` queue (type the folder number in the request form) |
| Archive | `a` archive, `r` restore, `b` export barcode label, `Alt+A` candidates |
| Logs | MENU item 8; `↑`/`↓` scroll, `l` log out |
| Authentication | `Ctrl+R` register (account stays inactive until an administrator activates it in **0 Employees**), `Ctrl+F` recover, `Ctrl+L` login, `Esc` back/quit |

### Data layout

Single Mode stores JSON records beneath the configured data directory:

```text
data/
├── records/
│   ├── employees.json
│   ├── patients.json
│   ├── folders.json
│   ├── shelves.json
│   ├── logs.json
│   ├── notifications.json
│   └── requests.json
├── events/audit.jsonl
├── backups/
├── labels/                  ← Code 128 PNG labels exported with `b`
├── config/
│   ├── system.json
│   └── policies.json        ← missing/archive/reservation/shelf policy values
└── logs/
```

Writes use temporary files and atomic replacement where supported. A shutdown backup copies the record files into `backups/`; the audit stream is append-only JSONL. **Restore runbook:** stop every LOCARIS instance for the data directory, pick the newest `backups/<stamp>.complete` snapshot folder, and copy its `records/*.json`, `config/*.json`, and `events/audit.jsonl` back over the live files (same names), then start LOCARIS normally — startup validates every record file before serving. (In decentralized mode the git history is the restore point instead; in centralized mode restore the master's data directory the same way.) The storage class also accepts the original keyed-object record format so an existing scaffold data directory can be migrated by the next write.

### Architecture and future modes

`modules.LocarisApplication` (shared backend runtime in the modules package) composes each mode's services into its nested `BackendSession` record and owns startup/shutdown; the node classes themselves — `nodes.Single`, `nodes.Decentralized`, `nodes.Centralized` (client), the only files in `nodes/` — implement the `modules.NodeBackend` interface the one shared frontend runs against, each over its own architecture (local files / JGit sync / remote master store). There are deliberately no per-node wrapper/backend classes and no `TUIBackend` type. `RecordStore` is the persistence boundary, implemented locally by `Storage`. `PatientService`, `ShelfService`, `ArchiveService`, `CirculationService`, `DashboardService`, `EmployeeService`, `PolicyService`, `MissingService`, `NotificationService`, `RequestService`, and `BarcodeService` contain business operations, while `LocarisTui` only coordinates TUI4J inputs, tables, rendering, and keyboard events. The TUI has no mode-specific branching; all three modes replace only storage and communication behind the same services (see [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)).

Decentralized mode (`LOCARIS_MODE=decentralized`) is implemented with JGit (Java implementation of Git, pinned at 7.8.x for Java 21): the data directory is a git working tree holding today's JSON record files, `JGitRecordStore` delegates to local storage and commits on sync, and `JGitSyncService` fetches/merges/pushes the configured `LOCARIS_GIT_REMOTE` (a `file://` bare repository on a shared folder works; blank = local-only commits). The Sync screen (`Alt+Y`, administrators and Records Officers) shows remote/last-result/conflict state and runs a manual sync for administrators; merge conflicts are quarantined (your version stays in the working tree, the remote version is preserved under `backups/conflicts/`) and administrators resolve per file from the Sync screen (keep ours / take theirs / abort merge), so a conflicted node stays startable. **Warning:** a synced decentralized repo contains `employees.json` password hashes — use private peer remotes only, never a public one. Centralized Mode (Phase 7) provides a master/client socket store behind the same services, with a shared-token handshake (required off-loopback) and optional TLS (`LOCARIS_TLS_KEYSTORE`/`LOCARIS_TLS_TRUSTSTORE`; plaintext is loopback-only unless `LOCARIS_ALLOW_PLAINTEXT=true`). Automatic failover: list every master/standby endpoint in `LOCARIS_MASTER_HOSTS` (comma-separated `host:port`); a `standby` node replicates the leader's records (all record files plus `config/policies.json`) by stamp comparison, and after `LOCARIS_FAILOVER_TIMEOUT_MS` (default 5000) without leader contact it promotes itself with a bumped election epoch (`config/election.json`). Clients walk the candidates in order and refuse a leader with an older epoch than one already seen, and a serving leader that discovers a higher-epoch peer steps down to replica — so a returned ex-master rejoins as a standby instead of serving stale writes. With three or more voters, quorum leases apply: standbys run election-only listeners (they answer probes but refuse records), a leader that cannot reach a majority for a full timeout steps down, and a minority-side standby cannot promote — so a partitioned ex-leader stops accepting writes within one timeout window and the majority side takes over. Two-node setups keep the simpler timeout promotion (the documented bound above). Caveat: during a network partition a client that has only ever seen the old leader can still write to it until it observes the higher epoch (epoch fencing bounds, but does not eliminate, split-brain; no consensus protocol is run). Audit lines replicate by persisted (fileId, offset) pair (complete lines only) so a promoted standby continues the same audit trail. See `docs/FOLLOWUP_FIX_PLAN.md` (B4 follow-through).

### Verification

The test suite (190 tests) covers JSON persistence after reopening storage, identity/roles and doctor verification, role capabilities and scoped reads, clinical own-scope circulation, policy configuration, the missing-folder lifecycle and reminders, the request queue and reservations, Code 128 barcode labels, the six-month archive schedule, shelf capacity boundaries and dashboard counts, authorization, legacy migration, and TUI model interaction. `mvn clean verify` passes on Java 21 (see [docs/TEST_REPORT.md](docs/TEST_REPORT.md)).

## Documentation

- [Single Mode User Guide](docs/USER_GUIDE.md) — setup, keyboard controls, and records-room workflows.
- [Developer Guide](docs/DEVELOPER_GUIDE.md) — code map, services, storage, TUI internals, testing, Ubuntu/code-server setup, and troubleshooting.
- [Architecture](docs/ARCHITECTURE.md) — how the system actually works: modes, wire protocol, election/quorum, shared owner, optimistic concurrency, audit replication, locking invariants.
- [Operations](docs/OPERATIONS.md) — install/build/run per mode, complete env reference, credentials, TLS setup, backup/restore runbook, updating, troubleshooting, and revival checklist.
- [Test Report](docs/TEST_REPORT.md) — verification results, acceptance coverage map, and screen captures for the defense.
- [Test Guide](docs/TEST_GUIDE.md) — how to run the suite and what every test proves, suite by suite.
