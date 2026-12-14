# LOCARIS Operations — install, run, update, recover

Status: final (`v1.0`, 2026-12-14). Companion to `ARCHITECTURE.md`
(how it works) and `DEVELOPER_GUIDE.md` (how to change it). Everything
needed to run, update, back up, and recover a LOCARIS deployment
without the original authors is in this file.

## 1. Prerequisites

- **JDK 21** (Temurin/Adoptium recommended). Java 25+ is *not* required
  and JGit is pinned to 7.8.x because 8.x needs Java 25 — do not
  upgrade JGit on a whim; see `DEVELOPER_GUIDE.md` §14.
- **Maven 3.9+** for building from source, or just the packaged jar
  (`target/locaris-1.0-SNAPSHOT.jar` from CI/of the release).
- OS: Windows, Linux, or macOS with a real terminal (Windows Terminal,
  PowerShell, macOS Terminal, any Linux terminal/VS Code terminal).
  LOCARIS **refuses to start without an interactive terminal**
  (clear stderr + log message; desktop dialog when launched without
  one outside headless environments — suppress with
  `LOCARIS_NO_DIALOG=1`).
- Optional: `git` CLI (only for the SSH/HTTPS transport tests and
  manual git inspection of decentralized repos; the app itself uses
  embedded JGit). `winpty` is only needed for `scripts/pty_smoke.py`.

## 2. Build

```bash
# first build on a fresh machine needs network once (Maven Central):
mvn clean verify
# afterwards offline works (shade plugin pinned to 3.6.0):
mvn -o clean verify
```

`clean verify` = compile + 190 tests + shaded fat jar
(`target/locaris-1.0-SNAPSHOT.jar`, `Main-Class: com.locaris.Main`).
CI (`.github/workflows/manual.yml`) runs the same on every push to
`main` (ubuntu-latest, Temurin 21) and uploads the jar artifact.

Quicker checks during development:

```bash
mvn -o test -Dtest=LocarisTuiSmokeTest,CenralizedFailoverTest  # pattern only; use exact names
mvn -o test -Dtest=CentralizedFailoverTest
```

## 3. Run — Single Mode (default)

```bash
java -jar target/locaris-1.0-SNAPSHOT.jar
```

Defaults: production mode (empty database, bootstrap `admin` only),
data dir `./data` beside the jar (or `LOCARIS_DATA_DIR`). First run
creates `records/ config/ events/ backups/ logs/ labels/` and the
bootstrap administrator (see §6 for credentials).

Demo dataset (78 employees / 12 shelves / 100 folders, fictional):

```powershell
# PowerShell
$env:LOCARIS_DATA_MODE = "demo"
$env:LOCARIS_DATA_DIR = "./data-demo"
java -jar target/locaris-1.0-SNAPSHOT.jar
```

```bash
# bash
export LOCARIS_DATA_MODE=demo
export LOCARIS_DATA_DIR=./data-demo
java -jar target/locaris-1.0-SNAPSHOT.jar
```

Multiple instances on the **same** data directory are supported
(shared owner, ARCHITECTURE §6): just launch again — the second
instance attaches; closing the owner does not disturb attached
instances (the next starter becomes owner and attached ones reconnect).

## 4. Run — Decentralized Mode (JGit sync)

```powershell
$env:LOCARIS_MODE = "decentralized"
$env:LOCARIS_DATA_DIR = "./data-node-a"
$env:LOCARIS_NODE_ID = "node-a"
$env:LOCARIS_GIT_REMOTE = "file:////server/share/locaris-bare.git"  # or https/ssh URL
java -jar target/locaris-1.0-SNAPSHOT.jar
```

- First start clones the remote if the data dir has no `.git` yet
  (a missing `file://` bare remote is auto-created).
- Sync runs every `LOCARIS_SYNC_INTERVAL_MINUTES` (default 5) and on
  `Alt+Y` Sync screen (`s` for admins). Conflicts are quarantined
  (ours in tree, theirs in `backups/conflicts/<path>.theirs`); resolve
  per file in the Sync screen (`o` keep ours / `t` take theirs /
  `a` abort merge). A conflicted node always stays startable.
- HTTPS remotes: set `LOCARIS_GIT_USERNAME` / `LOCARIS_GIT_PASSWORD`.
- SSH remotes: standard OpenSSH config (`~/.ssh/config` `IdentityFile`,
  agent works too); URL form `ssh://git@host[:port]/path.git`.
- **Warning:** the synced tree contains `employees.json` password
  hashes — use **private** remotes only, never a public one.

## 5. Run — Centralized Mode (master / standby / client)

Master (serves records, no UI):

```powershell
$env:LOCARIS_MODE = "centralized"          # role defaults to master
$env:LOCARIS_DATA_DIR = "./data-master"
$env:LOCARIS_NODE_IP = "127.0.0.1"         # bind address
$env:LOCARIS_NODE_PORT = "6403"
$env:LOCARIS_MASTER_TOKEN = "choose-a-long-random-token"
$env:LOCARIS_MASTER_HOSTS = "127.0.0.1:6403,127.0.0.1:6404"  # enables failover wiring
java -jar target/locaris-1.0-SNAPSHOT.jar
```

Standby (replicates, promotes automatically on leader loss):

```powershell
$env:LOCARIS_CENTRALIZED_ROLE = "standby"
$env:LOCARIS_DATA_DIR = "./data-standby"
$env:LOCARIS_NODE_IP = "127.0.0.1"
$env:LOCARIS_NODE_PORT = "6404"
# same LOCARIS_MASTER_HOSTS (ALL endpoints incl. self), same token/TLS
java -jar target/locaris-1.0-SNAPSHOT.jar
```

Client (runs the TUI against the current leader):

```powershell
$env:LOCARIS_CENTRALIZED_ROLE = "client"
$env:LOCARIS_MASTER_HOSTS = "127.0.0.1:6403,127.0.0.1:6404"
$env:LOCARIS_MASTER_TOKEN = "choose-a-long-random-token"
java -jar target/locaris-1.0-SNAPSHOT.jar
```

Notes:

- Without `LOCARIS_MASTER_HOSTS`, a master is a bare single server
  (original Phase-7 behavior) and clients use
  `LOCARIS_MASTER_HOST`/`LOCARIS_MASTER_PORT`.
- Seed demo data into the **master's** data dir first (run Single with
  `LOCARIS_DATA_MODE=demo` on that dir once), then start master/standby.
  Clients never seed.
- Failover tuning: `LOCARIS_FAILOVER_TIMEOUT_MS` (default 5000) is both
  the standby promotion delay and (≥3 voters) the leader quorum-loss
  window; `LOCARIS_REPLICATION_INTERVAL_MS` (default 1000) is the
  replication/probe poll.
- Killing the master process is the safe way to test promotion
  (`scripts/failover_smoke.py` automates exactly this).

### TLS (recommended for any non-loopback deployment)

Generate a keystore and truststore with `keytool` (ships with the JDK):

```bash
# server keystore (CN must match the address clients dial)
keytool -genkeypair -alias locaris -keyalg RSA -keysize 2048 -validity 3650 \
  -keystore master.jks -storepass <MASTER_PASS> -keypass <MASTER_PASS> \
  -dname "CN=records-server" -ext SAN=dns:records-server,ip:10.0.0.5
# client truststore from the exported cert
keytool -exportcert -alias locaris -keystore master.jks -storepass <MASTER_PASS> -file server.crt
keytool -importcert -noprompt -alias locaris -file server.crt \
  -keystore client-trust.jks -storepass <CLIENT_PASS>
```

Master env: `LOCARIS_TLS_KEYSTORE=/path/master.jks`,
`LOCARIS_TLS_KEYSTORE_PASSWORD=...`.
Client/standby env: `LOCARIS_TLS_TRUSTSTORE=/path/client-trust.jks`,
`LOCARIS_TLS_TRUSTSTORE_PASSWORD=...` (standbys need the truststore
too — they probe peers as clients). Plaintext rules are enforced:
token required off-loopback; TLS (or explicit
`LOCARIS_ALLOW_PLAINTEXT=true`) required off-loopback on both sides.

## 6. Accounts and credentials

- Production first run: bootstrap administrator `admin` /
  `admin123`, recovery code `LOCARIS1` (change immediately; recovery
  flow is on the sign-in screen, `Ctrl+F`). Env overrides at bootstrap:
  `LOCARIS_ADMIN_PASSWORD`, `LOCARIS_ADMIN_RECOVERY_CODE`.
- Demo mode (all recovery codes `recover123`):
  `admin/admin123`, `records/records123`, `clerk/clerk123`,
  `doctor/doctor123`, `nurse/nurse123`, `reception/reception123`.
- New self-registered accounts need administrator activation before
  sign-in (sign-in screen `Ctrl+R`); Doctor/Nurse accounts are created
  by an administrator only (hospital-ID verification).
- Roles: Administrator, Records Officer, Clerk, Doctor, Nurse,
  Receptionist — the service layer enforces the permission matrix;
  the UI hides what a role cannot use (matrix in
  `docs/UI_ROLE_REDESIGN_PLAN.md` §5.0).

## 7. Backup and restore

Backups are automatic: every startup (when content changed) and every
clean shutdown snapshot `records/*.json`, `config/*.json`, and
`events/audit.jsonl` into `backups/<timestamp>-<rand>/` + a
`<timestamp>.complete` marker; newest 10 snapshots are kept
(unchanged-content snapshots are skipped — see ARCHITECTURE §3).

**Restore runbook:**

1. Stop **every** LOCARIS instance using that data directory
   (owner + attached + centralized master/standby if applicable;
   confirm no `java` process holds the dir — `locaris.lock` must be free).
2. Pick the newest snapshot folder with a `.complete` marker in
   `backups/` (marker filename prefix = snapshot prefix).
3. Copy its files back over the live ones, same relative names:
   `records/*.json` → `records/`, `config/*.json` → `config/`,
   `events/audit.jsonl` → `events/`.
4. Start LOCARIS normally — startup validates every record file
   before serving; a corrupt restore fails fast with the file named.

Decentralized alternative: restore from git history (`git log` /
`git checkout <rev> -- records/` in the data dir) instead of backups.
Centralized: restore the **master's** (or promoted standby's) data dir
the same way; clients hold no local records.

## 8. Updating LOCARIS

```bash
git pull                      # or download the new jar from CI artifacts
mvn -o clean verify           # 190 tests must pass
java -jar target/locaris-1.0-SNAPSHOT.jar
```

- Data compatibility: record files are plain JSON lists/documents;
  readers tolerate unknown fields and the legacy keyed-object format;
  writes normalize to current shape. The one historical migration
  (`transactions.json` → `logs.json`) runs automatically at startup
  after the startup backup. No other migration step exists — back up
  (`backups/` snapshots are automatic) before upgrading across versions.
- Pin/checkpoint: release tags (`git tag`, see `git tag -l`) mark
  known-good states; `v1.0` is the final known-good baseline for this
  series. To revive an old state: `git checkout v1.0` (or any tag),
  `mvn -o clean verify`, run.
- Dependencies are Maven-Central pinned in `pom.xml` (shade 3.6.0
  cached for offline builds; JGit 7.8.x — do not bump JGit major
  without a Java 25 baseline decision).

## 9. Env var reference (complete — parsed in `Config.java`)

| Variable | Default | Meaning |
|---|---|---|
| `LOCARIS_MODE` | `single` | `single` \| `decentralized` \| `centralized` |
| `LOCARIS_DATA_DIR` | `./data` beside jar | data directory |
| `LOCARIS_DATA_MODE` | `production` | `production` (empty+bootstrap) \| `demo` (seeded fictional dataset) |
| `LOCARIS_NODE_ID` | `unknown-node` | this node's id (sync commits, hellos) |
| `LOCARIS_NODE_IP` | `127.0.0.1` | master/standby bind IP; client default master host |
| `LOCARIS_NODE_PORT` | `6403` | master/standby listen port |
| `LOCARIS_CENTRALIZED_ROLE` | `master` | `master` \| `standby` \| `client` |
| `LOCARIS_MASTER_HOST` / `LOCARIS_MASTER_PORT` | node IP / `6403` | single master endpoint for clients |
| `LOCARIS_MASTER_HOSTS` | *(single endpoint above)* | ordered failover candidates `host:port,...` (all nodes listed incl. self) |
| `LOCARIS_MASTER_TOKEN` | *(none)* | shared wire token (required off-loopback) |
| `LOCARIS_TLS_KEYSTORE` / `_PASSWORD` | *(none)* | master TLS keystore |
| `LOCARIS_TLS_TRUSTSTORE` / `_PASSWORD` | *(JVM defaults)* | client TLS truststore |
| `LOCARIS_ALLOW_PLAINTEXT` | `false` | explicit plaintext acknowledgement off-loopback |
| `LOCARIS_FAILOVER_TIMEOUT_MS` | `5000` | standby promotion delay / quorum-loss window (1–3600000) |
| `LOCARIS_REPLICATION_INTERVAL_MS` | `1000` | replication/probe poll (1–60000) |
| `LOCARIS_GIT_REMOTE` | *(local-only)* | JGit remote URL (`file://`, `https://`, `ssh://`) |
| `LOCARIS_GIT_USERNAME` / `LOCARIS_GIT_PASSWORD` | *(anonymous)* | HTTPS git credentials (never persisted in repo) |
| `LOCARIS_SYNC_INTERVAL_MINUTES` | `5` | background JGit sync cadence (1–1440) |
| `LOCARIS_SYNC_PEERS` | *(none)* | extra decentralized peers (informational list) |
| `LOCARIS_ADMIN_PASSWORD` / `LOCARIS_ADMIN_RECOVERY_CODE` | `admin123` / `LOCARIS1` | bootstrap admin overrides (first run only) |
| `LOCARIS_DEBUG` | `false` | verbose startup logging (e.g. port checks) |
| `LOCARIS_NO_DIALOG` | unset | suppress desktop error dialog on no-terminal launches |

## 10. Troubleshooting

| Symptom | Likely cause / fix |
|---|---|
| "No interactive terminal detected" | Launch from a real terminal (Windows Terminal/PowerShell/macOS Terminal/Linux tty). Pipes/CI redirection cannot drive the TUI. |
| "LOCARIS is already running…" (master) | Another master holds `locaris.lock` for that data dir. For app modes this no longer occurs (shared owner attaches instead). |
| Client cannot connect / timeouts | Master down or wrong `LOCARIS_MASTER_HOSTS`/port; check master process + firewall; Sync screen (`Alt+Y`) shows last error. |
| "not serving as leader" | You dialed a standby listener; add the leader's endpoint first in `LOCARIS_MASTER_HOSTS` or wait for promotion. |
| "Concurrent modification … Re-read and retry" | Another instance wrote the same list first (OCC). Re-open the screen/action — the data is intact, your edit was refused loudly. |
| TLS handshake failures | Keystore/truststore mismatch or CN/SAN not covering the dialed host; regenerate with SAN for the exact IP/DNS clients use. |
| Git push auth failures | Set `LOCARIS_GIT_USERNAME/PASSWORD`, or check `~/.ssh/config` identity for SSH remotes. Public remotes refuse anonymous pushes by design. |
| Corrupt record file at startup | Restore from newest `backups/<stamp>.complete` snapshot (see §7) — startup names the file. |
| Slow first frame / startup | First launch on a populated dir backs up (~200ms); repeat launches skip unchanged-content backups. |
| Stale policies for ≤100ms | Render-path TTL (`loadOrDefaults`); any write or next frame refreshes. `load()` paths are always fresh. |

Logs: `logs/locaris.log` inside the data directory (rotated by
re-initialization per launch, not size-managed — prune manually if
needed). Startup failures before data-dir resolution also print to
stderr.

## 11. Verification scripts (manual, not in Maven CI)

- `python scripts/pty_smoke.py` — real-console (winpty) session:
  sign-in → dashboard → navigation → search → Ctrl+C. Needs JDK +
  Git-for-Windows winpty. Exit 0 = pass.
- `python scripts/failover_smoke.py` — multi-process jar failover:
  master/standby/client protocol flow incl. kill + promotion +
  ex-master rejoin without audit duplicates. Needs packaged jar.
- Screenshot captures: regenerate with the documented command in
  `src/test/java/com/locaris/screenshots/ScreenshotGenerator.java`
  javadoc; expected outputs live in `docs/screenshots/`.

## 12. Known limitations (accepted, documented — not bugs)

Summarized here; authoritative list in `docs/TEST_REPORT.md` §Known
limitations and `FOLLOWUP_FIX_PLAN.md` status paragraphs:

- Simultaneous compound edits to the same record list from two
  instances: OCC turns silent loss into a loud retry — but multi-file
  operations are still not transactional across files.
- Partition split-brain bound: epoch fencing + quorum leases bound
  divergence (~one timeout window, ≥3 voters); 2-node setups rely on
  timeout promotion + fencing. No consensus protocol.
- Divergent audit appends during a partition may duplicate on replay
  (append-only logs); crash replay bounded to one save window (≤64 lines).
- Notifications are in-app only (no email/SMS); lifecycle scans run at
  startup and daily while open.
- Startup can leak the terminal's cursor-position reply `R` as the
  first keystroke; the TUI swallows a lone leading `R` (smoke-tested).

## 13. Reviving this project from scratch (new maintainer checklist)

1. `git clone` + `git checkout v1.0` (final known-good).
2. Read `docs/ARCHITECTURE.md` (system), this file (operations),
   `docs/DEVELOPER_GUIDE.md` (code map + extension points).
3. `mvn clean verify` (first time online; then `-o` offline works).
   Expect **190 tests, 21 suites, BUILD SUCCESS**.
4. Run demo: `LOCARIS_DATA_MODE=demo java -jar target/locaris-1.0-SNAPSHOT.jar`,
   sign in `admin/admin123`.
5. Optional acceptance: `python scripts/pty_smoke.py` and
   `python scripts/failover_smoke.py` (both documented above).
6. History/decisions: `git log --oneline`, `docs/FOLLOWUP_FIX_PLAN.md`
   status paragraphs (Problem 1–4 + G1–G6), `docs/UI_ROLE_REDESIGN_PLAN.md`.
