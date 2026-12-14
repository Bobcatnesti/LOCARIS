# LOCARIS Test Report

**Date:** 2026-12-13
**Build:** Java 21, Maven 3.10.2, Single Mode
**Command:** `mvn -o clean verify` (offline; all plugins and dependencies were already in the local Maven cache)

## Result

`BUILD SUCCESS` — **190 tests run, 0 failures, 0 errors, 0 skipped**. The shaded
package `target/locaris-1.0-SNAPSHOT.jar` is produced with
`com.locaris.Main` as the manifest main class.

> Note: `maven-shade-plugin` was pinned to 3.6.0 (previously 3.6.1) because
> 3.6.0 was available in the local cache while the build environment had no
> DNS access to Maven Central. 3.6.0-cluster behaviour used here (manifest
> and services transformers) is unchanged, and an online `mvn clean verify`
> resolves the same artifact from Central.

## Suite results

| Suite | Tests | Covers |
|---|---:|---|
| `IdentityRoleAcceptanceTest` | 16 | Employee creation rules, hospital ID uniqueness, doctor schedule, verification, login, pending self-registration activation, dummy-verify recovery, audit-failure-tolerant registration |
| `PolicyServiceAcceptanceTest` | 8 | Policy defaults, persistence, repair of corrupt/missing file, audited edits, load-failure logging with defaults |
| `MissingLifecycleAcceptanceTest` | 12 | 3-day awaiting stage, 7-day missing, claims/re-confirmation, found workflow, daily reminder cooldown, deactivated-recipient snapshot denial, `refresh()` lifecycle views, archive/restore log entries, claim view re-read failure tolerance |
| `QueueReservationAcceptanceTest` | 16 | Priority/FIFO order, duplicates, reserve-on-return, hold expiry to next request, override with reason, fulfillment checkout, direct-checkout auto-close, unavailable folders, persistence, unknown-role enqueue denial, notification-failure tolerance, expired-hold fulfillment rejection, unavailable holder clears reservation and promotes next, legacy terminal holder self-heals without stalling the queue |
| `BarcodeAcceptanceTest` | 7 | Code 128 B symbols/checksum/stop, pattern widths, exact folder number, scanner normalization/resolution, PNG label export, archived folder label |
| `ArchivePolicyAcceptanceTest` | 6 | Six-month boundary (inclusive), borrowed/missing/reserved/archived exclusion, Records Officer batch approval + audit, policy-driven window, skipping newly ineligible folders, restore, rename-with-active-requests rejection |
| `ShelfCapacityAcceptanceTest` | 8 | 49/50/59/60/61 classification boundaries, cramped/full never blocks checkout, occupancy exclusions, optional slot label, dashboard awaiting/reserved/candidate counts, editable thresholds |
| `ServiceAuthorizationAcceptanceTest` | 3 | Role permission matrix enforced in services |
| `RoleScopedAccessAcceptanceTest` | 4 | Capability table vs Roles, policy field groups (D8), service-enforced clinical own-scope (D9), scoped reads: dashboard/queue/missing/logs (D10) |
| `LegacyRecordCompatibilityTest` | 2 | Pre-existing JSON shapes load with safe defaults, missing/null timestamps load as EPOCH |
| `SingleModePersistenceTest` | 15 | JSON persistence across reopen, checkout/return/overdue, ward transfer (route/runner recorded, borrower+loan preserved; on-shelf/blank-destination/mismatched-from-ward rejected), hashing/auth (incl. legacy 120k-iteration hashes), corrupt-file failures (failed initialize creates no new backup snapshot; torn last audit line tolerated incl. byte-torn UTF-8 tails, corrupt middle line rejected), shutdown backup set, JSON-null element filtering |
| `DemoDataSeederAcceptanceTest` | 2 | Deterministic demo dataset (78 employees, 12 shelves, 100 folders, 6 seeded requests), idempotent rerun, user-returned/restored folders stay on shelf after reseed |
| `LocarisTuiSmokeTest` | 30 | Login frame, sign-in/navigation, patient rollback on bad folder, delete confirmation, employee creation, policy form shortcut (`Alt+P`), missing dashboard/inbox shortcuts, request queue + label export (`b`, `q`), archive candidates approval (`Alt+A`, Space-select, approve selected/all), future-date-of-birth patient-edit rejection, scanned-number search, per-role workspaces (Doctor/Clerk/Admin menus, cards, shortcuts), sync status slot, rendering at 80×24 and 120×34 with no line wider than the terminal |
| `SingleInstanceLockTest` | 2 | Single-instance lock per data directory (second acquire fails clearly; reacquire after release works) |
| `ShutdownRaceGuardTest` | 5 | tui4j command-executor shutdown race guard: only the late-resize `RejectedExecutionException` from `CommandExecutor` on exit is suppressed |
| `CentralizedStoreTest` | 14 | Centralized Phase 7 loopback: client writes/reads/config JSON/audit/stamps over a real socket against the master's authoritative Storage |
| `CentralizedFailoverTest` | 11 | Automatic failover: candidate fallback, stale-epoch fencing, standby replication + promotion on leader loss, returning ex-master rejoins as replica, failover env parsing |
| `SharedInstanceTest` | 6 | Concurrent instances on one data directory (shared owner): attached starter shares the owner's store, survives owner restart via endpoint re-read, same-JVM lock probing |
| `JGitDecentralizedTest` | 6 | Decentralized JGit mode (Phase 6): two nodes sync whole-list JSON through a bare file remote, same-file edits surface as conflicts, local-only commit |
| `JGitRemoteTransportTest` | 2 | Real-remote transports (C3 follow-through): clone+push over embedded SSH (public-key auth via ~/.ssh/config, git upload/receive-pack subprocess) and HTTPS (TLS + Basic auth via git http-backend, gzip request bodies handled); wrong-key and wrong-password clones refused. Live public HTTPS clone additionally verified manually 2026-12-14 against github.com (anonymous push correctly demanded credentials) |
| `ConfigDataModeTest` | 15 | `LOCARIS_DATA_MODE` parsing: production default, demo accepted case-insensitively, unknown values rejected, plus env parsing for blank mode (`single`), trimmed/blank data dir, debug truthy spellings, blank/trimmed port (default 6403), sync interval/git-remote/peers/centralized-role parsing, ModeStores single composition |
| **Total** | **190** | |

## Manual acceptance script mapping

Each step of the manual acceptance script in
`LOCARIS_IMPLEMENTATION_PLAN.md` §5 is covered by an automated test above:

| Script step | Evidence |
|---|---|
| 1. Fresh dir → login, wrong password, admin login | `LocarisTuiSmokeTest`, `IdentityRoleAcceptanceTest` |
| 2–4. Admin creates doctor/receptionist/clerk/nurse; duplicate hospital ID and blank doctor schedule rejected | `IdentityRoleAcceptanceTest`, `LocarisTuiSmokeTest` (Employees screen) |
| 5. Shelves, thresholds, available/cramped/full/over classification | `ShelfCapacityAcceptanceTest` |
| 6. Patient/folder, barcode label, scan into search | `BarcodeAcceptanceTest`; label PNG written to `<data>/labels/` |
| 7–10. Direct checkout, receptionist-on-behalf checkout, return occupancy, ward transfer with runner | `QueueReservationAcceptanceTest`, `SingleModePersistenceTest` (`checkoutReturnAndOverdueStateAreRecorded`, `transferRecordsWardRunnerAndPreservesBorrowerLoan`, `transferRejectsOnShelfFolderBlankDestinationAndMismatchedFromWard`), `ServiceAuthorizationAcceptanceTest` |
| 11–12. Queue request, fulfill, reserve-when-returned hold + notification + next-in-queue release | `QueueReservationAcceptanceTest` |
| 13–16. Past due date → awaiting confirmation; claim with employee ID; claim expiry re-confirmation; 7-day missing | `MissingLifecycleAcceptanceTest` |
| 17. Missing dashboard as receptionist; remind borrower then runner; inbox + log | `MissingLifecycleAcceptanceTest`, `LocarisTuiSmokeTest` |
| 18. Mark found returns folder to shelf | `MissingLifecycleAcceptanceTest` |
| 19. Archive on-shelf folder and restore | `ArchivePolicyAcceptanceTest`, `SingleModePersistenceTest` |
| 20. Inactive folder becomes archive candidate after 6 months; approve; audit entry | `ArchivePolicyAcceptanceTest`, `LocarisTuiSmokeTest` |
| 21. Restart persistence | `QueueReservationAcceptanceTest` (new service instances), `SingleModePersistenceTest` (reopened storage) |
| 22. Quit backup + audit files | `SingleModePersistenceTest` shutdown-backup test |

## Screen captures (defense)

Rendered through the real TUI model at 120×34 with ANSI colours stripped;
see `docs/screenshots/`:

- `01-login-120x34.txt` — sign-in shell
- `02-find-folder-120x34.txt` — dashboard cards (including awaiting/reserved/archive-ready), menu, folder row with slot label, selected-folder detail
- `03-archive-candidates-120x34.txt` — candidates table with last-activity, holder and inactivity reason, approval hints

For live screenshots during the defense, run `mvn exec:java
-Dexec.mainClass=com.locaris.Main` in a 120×34 terminal and seed demo data
with `com.locaris.core.DemoDataSeeder` first.

## Known limitations

- The real-terminal startup can leak the trailing `R` of the cursor-position reply (`ESC[row;colR`, sent because tui4j's `JLineTerminalInfoProvider` issues `ESC[6n`) into the first text field as a typed rune. The TUI swallows a lone `R` arriving as the very first key event of a session (see `LocarisTui.isSpuriousStartupRune` and its smoke test), so the login username field starts empty; a genuine `R` typed afterwards still works.

- Concurrent instances on one data directory are supported in Single/Decentralized modes via the shared-owner loopback service (first starter owns the store; later starters attach and reconnect across owner restarts). Compound edits are optimistic-concurrency checked: a whole-list (or config JSON) write based on a stale read fails loudly with "Concurrent modification ... Re-read and retry" instead of silently losing the intervening write. Multi-file operations are still not transactional across files.
- Reminders and lifecycle scans run on startup and daily while the app is open; if the app is closed they run at next startup. Notifications are in-app only (no email/SMS).
- Scheduled scans need a few seconds of terminal width: layouts are verified at 80×24 and 120×34 for width/rendering; the exact-height fill is asserted at 100×30 and 120×34.
- The Maven suite drives the TUI model directly (no terminal); a genuine interactive session is verified on demand with `scripts/pty_smoke.py` (winpty-driven packaged jar: sign-in, navigation, search, Ctrl+C exit), most recently 2026-12-14, 7/7 steps.
