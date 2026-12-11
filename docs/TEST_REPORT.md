# LOCARIS Test Report

**Date:** 2026-12-10
**Build:** Java 21, Maven 3.10.2, Single Mode
**Command:** `mvn -o clean verify` (offline; all plugins and dependencies were already in the local Maven cache)

## Result

`BUILD SUCCESS` — **122 tests run, 0 failures, 0 errors, 0 skipped**. The shaded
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
| `PolicyServiceAcceptanceTest` | 7 | Policy defaults, persistence, repair of corrupt/missing file, audited edits, load-failure logging with defaults |
| `MissingLifecycleAcceptanceTest` | 11 | 3-day awaiting stage, 7-day missing, claims/re-confirmation, found workflow, daily reminder cooldown, deactivated-recipient snapshot denial, `refresh()` lifecycle views, archive/restore transactions, claim view re-read failure tolerance |
| `QueueReservationAcceptanceTest` | 13 | Priority/FIFO order, duplicates, reserve-on-return, hold expiry to next request, override with reason, fulfillment checkout, direct-checkout auto-close, unavailable folders, persistence, unknown-role enqueue denial, notification-failure tolerance |
| `BarcodeAcceptanceTest` | 7 | Code 128 B symbols/checksum/stop, pattern widths, exact folder number, scanner normalization/resolution, PNG label export, archived folder label |
| `ArchivePolicyAcceptanceTest` | 5 | Six-month boundary (inclusive), borrowed/missing/reserved/archived exclusion, Records Officer batch approval + audit, policy-driven window, skipping newly ineligible folders, restore |
| `ShelfCapacityAcceptanceTest` | 7 | 49/50/59/60/61 classification boundaries, cramped/full never blocks checkout, occupancy exclusions, optional slot label, dashboard awaiting/reserved/candidate counts, editable thresholds |
| `ServiceAuthorizationAcceptanceTest` | 3 | Role permission matrix enforced in services |
| `LegacyRecordCompatibilityTest` | 2 | Pre-existing JSON shapes load with safe defaults, missing/null timestamps load as EPOCH |
| `SingleModePersistenceTest` | 10 | JSON persistence across reopen, checkout/return/overdue, ward transfer (route/runner recorded, borrower+loan preserved; on-shelf/blank-destination/mismatched-from-ward rejected), hashing/auth, corrupt-file failures, shutdown backup set, JSON-null element filtering |
| `DemoDataSeederAcceptanceTest` | 2 | Deterministic demo dataset (600 employees, 12 shelves, 16,000 folders, 1,000 seeded requests), idempotent rerun, user-returned/restored folders stay on shelf after reseed |
| `LocarisTuiSmokeTest` | 28 | Login frame, sign-in/navigation, patient rollback on bad folder, delete confirmation, employee creation, policy form shortcut (`Alt+P`), missing dashboard/inbox shortcuts, request queue + label export (`b`, `Alt+Q`), archive candidates approval (`Alt+A`, Space-select, approve selected/all), future-date-of-birth patient-edit rejection, scanned-number search, rendering at 80×24 and 120×34 with no line wider than the terminal |
| `SingleInstanceLockTest` | 2 | Single-instance lock per data directory (second acquire fails clearly; reacquire after release works) |
| `ShutdownRaceGuardTest` | 5 | tui4j command-executor shutdown race guard: only the late-resize `RejectedExecutionException` from `CommandExecutor` on exit is suppressed |
| `ConfigDataModeTest` | 4 | `LOCARIS_DATA_MODE` parsing: production default, demo accepted case-insensitively, unknown values rejected |
| **Total** | **122** | |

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

- Single running instance; concurrent multi-user access is a documented limitation.
- Reminders and lifecycle scans run on startup and daily while the app is open; if the app is closed they run at next startup. Notifications are in-app only (no email/SMS).
- Scheduled scans need a few seconds of terminal width: layouts are verified at 80×24 and 120×34 for width/rendering; the exact-height fill is asserted at 100×30 and 120×34.
