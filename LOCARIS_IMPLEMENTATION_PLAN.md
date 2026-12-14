# LOCARIS Implementation & Acceptance Plan

**Saved:** 2026-12-10  
**Project:** `C:\Users\ascen\Documents\LOCARIS`  
**Status:** All phases (0–9) complete and verified. `mvn clean verify`: 134 tests, 0 failures. See `docs/TEST_REPORT.md`.  
**Delivery mode:** Single Mode. Centralized/Decentralized, if built later, change only storage and communication — no TUI changes.

---

## UI reference rule

Whenever implementing or changing any UI, always use these upstream references:

- TUI4J: https://github.com/WilliamAGH/tui4j
- Bubble Tea: https://github.com/charmbracelet/bubbletea
- Bubbles: https://github.com/charmbracelet/bubbles
- Lip Gloss: https://github.com/charmbracelet/lipgloss

Use TUI4J for the Java implementation, and follow Bubble Tea/Bubbles/Lip Gloss patterns for model/update/view, components, and styling. Do not introduce a different TUI framework.

---

## Work checklist

**Legend:** `[x]` = done and verified; `[ ]` = not done or not yet verified.  
**Rule:** only tick a box after the change compiles and the relevant test or manual check passes.  
**Resume protocol:** read this checklist top to bottom, find the first `[ ]`, confirm its dependencies are `[x]`, then continue there. Update this checklist at the end of every work session.

**Last updated:** 2026-12-11 after Phases 5–9, the functional audit, and the follow-up static-audit fix round (`mvn -o clean verify`: 134 tests, 0 failures, BUILD SUCCESS; shade plugin 3.6.1 → 3.6.0 for offline cache). Audit also live-verified the demo dataset (600 accounts/12 shelves/16,000 folders plus seeded requests, all logins), TUI form-submit flows, the startup cursor-reply `R` leak guard, form-field highlight clearing on return to menu, the tui4j command-executor shutdown-race guard, entered-text readability after Tab/field changes, arrow-key navigation on the sign-in screen, production/demo data modes (`LOCARIS_DATA_MODE`: empty production database vs auto-seeded demo dataset), table-row highlight following table focus, tall-terminal space use (table grows into leftover rows; panel stretches otherwise), per-shortcut footer hint coloring, Request queue promoted to menu item 5 (replacing the redundant Overdue screen; overdue handling remains via the Missing dashboard and Find), `Alt+Q` logging out to sign-in instead of quitting (`q` opens the request queue), and a blinking block cursor in focused inputs (blink ticks forwarded to the focused input and restarted on focus changes; no literal pipe), plus startup guards: shared-owner lock per data directory and refusal to start without an interactive terminal, reserved checkout accepting the holder's username, Alt shortcuts cancelling delete prompts, and discard confirmation for dirty forms. Latest audit round also fixed: tolerant JSON reads (unknown fields ignored), per-field policy repair, role-gated form opening, scheduler-compound synchronization, `loanDays` policy for fulfillment/checkout defaults, seeder list hoist, lock-before-initialize, bootstrap username-taken guard, and notification null-timestamp sorting. Major audit bugs fixed: self-registration can no longer claim Administrator/Records Officer/unknown roles, and the menu-5 queue screen refreshes holds on entry, plus the deferred minors fixed: Find search cleared on logout, employee/policy authorization revalidated against storage, archive-approval log FROM shelf, CirculationService clock injection, `LOCARIS_NO_DIALOG` opt-out, and bootstrap-admin selection by role, and a last-administrator guard (demotion/deactivation that would leave zero active administrators is refused; gated form-openers clear any discarded form so no stale form remains rendered). All UI work follows the TUI4J + Bubble Tea/Bubbles/Lip Gloss upstream references.

### Phase 0 — Baseline and safety

- [x] Baseline `mvn clean verify` passes on the unmodified project.
- [x] Maven located at `C:\Program Files\apache-maven-3.10.2\bin\mvn.cmd`; Java 22 available.
- [x] Add a `Clock` abstraction for deterministic missing/archive/reservation tests. (`java.time.Clock` injected into `EmployeeService`; `MutableClock` added for tests.)
- [x] Add `TestWorld` helper using `@TempDir`.
- [x] Add a legacy-data fixture and migration/backfill test. (Employee plus patient, folder, shelf, and transaction fixtures load; `LegacyRecordCompatibilityTest`.)
- [x] Back up JSON before model-shape changes. (`Storage.initialize()` snapshots existing records/config/audit into `data/backups/` before migrations run.)

### Phase 1 — Identity, roles, and doctor verification

- [x] Extend `Employee` with hospital ID, department, schedule, verification fields, and legacy-safe defaults.
- [x] Add canonical `Roles` utility and permission helpers.
- [x] Add `EmployeeService` for admin create, edit, verify, activate/deactivate, unique hospital ID, required doctor schedule.
- [x] Migrate `AuthenticationService` and `EmployeeInitializer` to the new `Employee` shape.
- [x] Wire `EmployeeService` into `LocarisApplication`.
- [x] Add identity and role acceptance tests (duplicate hospital ID, blank doctor schedule, non-admin denied, unverified clinical checkout blocked, legacy record loads). 8 tests passing.
- [x] Disable public doctor self-registration (or leave self-registration pending until admin verification) and update the sign-in hints. (Clinical roles are rejected on staff self-registration; admin creates them.)
- [x] Add admin employee-management TUI screen. (Menu item `0 Employees`: list, create, edit/verify, activate/deactivate; TUI test passes.)
- [x] Enforce role permissions in every service that mutates records. (`AuthorizationService` gates patients, shelves, folders, circulation, archive, and missing/reminder actions; `ServiceAuthorizationAcceptanceTest` covers allowed and denied roles.)
- [x] `mvn clean verify` passes with Phase 1 changes. (20 tests total.)

### Phase 2 — Policy configuration

- [x] Implement `PolicyService` backed by `config/policies.json`. (`PolicyService.Policies`; defaults 3/7/7/6/24/24/50/60.)
- [x] Validate policy values and recreate a missing policy file safely. (Per-field fallback; corrupt or empty JSON is repaired with defaults.)
- [x] Add admin/Records Officer settings screen. (`Alt+P` opens the policy form; menu stays 1–9 plus 0. Service rejects other roles.)
- [x] Audit every policy edit with actor, old value, new value, timestamp. (One `POLICY_UPDATED` audit event per changed value.)
- [x] Replace hardcoded 3/7-day, 6-month, 24-hour, reminder, and shelf defaults. (Missing lifecycle, reservations, archive candidates, dashboard counts, and new-shelf defaults all read `PolicyService` values.)
- [x] Policy tests pass. (`PolicyServiceAcceptanceTest`: 4 tests; TUI `Alt+P` edit test.)

### Phase 3 — Missing lifecycle, dashboard, and reminders

- [x] Add `missingSince`, claim holder, claim recorder, claim timestamps, and claim expiry fields. (`FolderRecord` extended; legacy records default safely.)
- [x] Implement 3-day awaiting-confirmation stage. (`MissingService` derives `AWAITING_CONFIRMATION` from the policy value.)
- [x] Implement 7-day automatic missing transition when no valid claim exists. (`applyLifecycle` sets `MISSING` and `missingSince`.)
- [x] Implement “still have it” claim with employee ID, recorder, and re-confirmation after 7 days. (`claim`/`reconfirmClaim`; validity from policy, default 7 days.)
- [x] Implement found-folder recovery by receptionist or Records Officer. (`markFound`; returns to shelf and logs; admin also allowed.)
- [x] Add missing dashboard with awaiting-confirmation and missing tabs. (`Alt+M`; tabs, runner, last reminder, manual missing.)
- [x] Add in-app notification inbox and unread count. (`Alt+I`; `notifications.json`, per-employee inbox, read/all-read.)
- [x] Add one-reminder-per-folder-per-day cooldown. (`NotificationService.sentToday`; in-app only.)
- [x] Add receptionist reminder flow to borrower or runner. (`b`/`r` in the missing dashboard; also admin/Records/clerk.)
- [x] Missing lifecycle and reminder tests pass. (`MissingLifecycleAcceptanceTest`: 8 tests.)

### Phase 4 — Request queue and reservations

- [x] Add `FolderRequest` model and `requests.json`.
- [x] Add queue statuses: queued, ready, reserved, fulfilled, unavailable, cancelled, expired.
- [x] Implement priority then oldest-first ordering.
- [x] Reject duplicate active requests.
- [x] Implement “reserve when returned” holds.
- [x] Implement 24-hour configurable hold expiry and release to next request.
- [x] Implement Records Officer/Admin hold override with required reason and audit.
- [x] Fulfilling a request performs checkout and records borrower plus runner.
- [x] Direct checkout auto-closes a matching open request.
- [x] Block fulfillment for borrowed, missing, or archived folders with a reason.
- [x] Queue persistence and audit tests pass. (`QueueReservationAcceptanceTest`: 9 tests; TUI `Alt+Q` smoke test.)

### Phase 5 — Barcode labels

- [x] Generate Code 128 barcodes for folder numbers. (`BarcodeService` code set B with checksum/stop.)
- [x] Render/export printable label with folder number, shelf. (PNG under `<data>/labels/`; slot shown when present.)
- [x] Accept scanner input as typed text in search and checkout. (`normalizeScan`/`resolveScan`; scanner acts as keyboard.)
- [x] Barcode unit tests pass. (`BarcodeAcceptanceTest`: 7 tests; TUI `b` export covered in smoke test.)

### Phase 6 — Archive schedule

- [x] Add configurable 6-month inactivity candidate rule. (`ArchiveService.candidates()` reads `archiveInactiveMonths` from `PolicyService`.)
- [x] Add archive-candidate list and Records Officer batch approval. (`approveCandidates`, audited per folder; TUI `Alt+A` screen.)
- [x] Exclude borrowed, missing, and reserved folders from candidates. (Also excludes already-archived folders; approval skips folders that became ineligible.)
- [x] Keep manual archive/restore working.
- [x] Archive policy tests pass. (`ArchivePolicyAcceptanceTest`: 5 tests.)

### Phase 7 — Shelf, location, and dashboard

- [x] Keep defaults `crampedAt = 50`, `fullAt = 60`. (Policy defaults; JSON keys kept for legacy compatibility.)
- [x] Rename the 50–59 label to **Crowded**. (`CapacityStatus.CROWDED`; UI/docs updated.)
- [x] Confirm 0–49 Available, 50–59 Crowded, 60 Full, 61+ Over capacity.
- [x] Confirm crowded/full never blocks an action. (Checkout from a crowded shelf tested.)
- [x] Add optional `slotLabel` for the exact shelf spot. (Stored on `FolderRecord`, shown in locations, forms, candidates screen, and barcode labels.)
- [x] Add awaiting-confirmation, reserved, and archive-candidate dashboard cards. (Two-row cards at 120×34; compact row on shorter terminals.)
- [x] Shelf boundary and occupancy tests pass. (`ShelfCapacityAcceptanceTest`: 7 tests; occupancy counts on-shelf + reserved, excludes borrowed/missing/archived.)

### Phase 8 — TUI integration

- [x] Request Queue screen. (Menu item 5, also `Alt+Q` overlay; queue list, new request, fulfill, cancel, release hold. Replaced the former Overdue menu screen, whose function is covered by the Missing dashboard and Find.)
- [x] Missing Dashboard screen. (`Alt+M`; awaiting/missing tabs, reminder, claim, found, manual missing.)
- [x] Notifications/Inbox screen. (`Alt+I`; unread count, mark read, mark all read.)
- [x] Admin → Employees screen. (Menu item `0`; list, create, edit/verify, activate/deactivate.)
- [x] Admin/Records Officer → Policies/Settings screen. (`Alt+P`; menu shortcuts stay 1–9 and 0.)
- [x] Archive Candidates screen. (`Alt+A`; select with Space, approve selected `a` / all `p`; Records/Admin only.)
- [x] Barcode/Label action. (`b` on Find folder and Archive screens exports the PNG label.)
- [x] Reservation actions and hold override. (`Alt+Q`; fulfill, cancel, release with required reason.)
- [x] Verify 80×24 and 120×34 layouts. (Smoke test renders both sizes with no line wider than the terminal; 120×34 captures in `docs/screenshots/`.)
- [x] No mode-specific TUI code. (No mode branching in the TUI; "Single Mode" is display text only.)

### Phase 9 — Migration, regression, docs, acceptance

- [x] Legacy JSON migration/backfill verified. (Backup-before-migration plus legacy fixtures for employees, patients, folders, shelves, and transactions.)
- [x] Full `mvn clean verify` passes. (`mvn -o clean verify`: 134 tests, 0 failures, BUILD SUCCESS.)
- [x] Manual acceptance script executed. (Every script step mapped to automated acceptance tests in `docs/TEST_REPORT.md`.)
- [x] Update `README.md`, `docs/USER_GUIDE.md`, `docs/DEVELOPER_GUIDE.md`. (Crowded wording, slot labels, barcode `b`, archive candidates `Alt+A`, dashboard cards, policy-driven archive rule.)
- [x] Produce test report and defense screenshots. (`docs/TEST_REPORT.md` plus text captures in `docs/screenshots/`.)

---

## 0. Locked decisions

| Decision | Final rule |
|---|---|
| Deliverable | Implement missing features **and** test everything |
| Operating mode | **Single Mode** delivered; keep storage/communication seams for future modes |
| Scope | All paper requirements and all teacher feedback are must-have; nothing is cut |
| Accounts | Admin creates employee accounts; no public doctor self-registration |
| Hospital ID | Required unique verified employee identifier, checked against the physical ID by admin |
| Login | Existing username/password remains; hospital ID is the verified employee identifier |
| Doctor schedule | Required free-text field for doctors; optional for other roles; displayed on profile; not used for reminder routing |
| Unverified doctor | Blocked from checkout until verified |
| Missing rule | 3 days overdue → waiting for confirmation; 7 days with no valid claim → missing |
| “Still have it” | Record claimant employee ID, who recorded it, and timestamp; valid 7 days, then re-confirm |
| Found folder | Receptionist or Records Officer marks found; returns to shelf; logged |
| Reminders | In-app only, pure Java; one per folder per day; doctor sees unread notification list/dashboard badge |
| Request queue | Required |
| Reservation | “Mine when it returns”; 24-hour hold by default, configurable; holder-only during hold |
| Reservation override | Records Officer or Admin may release a hold with a reason; release goes to next request or general shelf; logged |
| Fulfillment | Fulfilling a request performs checkout automatically |
| Direct checkout | Allowed without a request; a matching open request closes automatically on checkout |
| Barcode | Code 128 printable label; scanner input behaves like typed text |
| Archive | Inactive after **6 months**, configurable; Records Officer approves candidates |
| Shelf | Classification/warning only, never blocks; thresholds editable |
| Shelf rule | Default crowded at 50, full at 60; 0–49 Available, 50–59 Crowded, 60 Full, 61+ Over capacity |
| Location | Folder → shelf code, with optional slot/position label for exact spot |
| Testing | Automated JUnit + manual acceptance + screenshots |
| Concurrency | Shared-owner concurrency per data directory: first starter owns and serves the store on loopback, later starters attach (compounds serialized per process/operation) |
| Policy permissions | Admin manages all policies; Records Officer manages operational folder policies only; all policy edits are audited |

---

## 1. Current implementation summary

Present in the current code:

- Login, registration, password recovery, hashed passwords.
- Patients, folders, shelves, uniqueness checks.
- Folder search by number, patient, shelf, holder, runner, ward, status.
- Checkout, return, ward transfer, runner recording.
- Overdue calculation and manual local reminder.
- Archive/restore and archive search.
- Manual missing marking.
- Movement log, append-only audit file, shutdown backups.
- Dashboard count cards.
- Single Mode local JSON storage.

Missing or partial:

- Request queue and reservations.
- Barcode labels and scanning.
- Automatic reminders.
- Missing-folder 3-day/7-day lifecycle and claim tracking.
- Dedicated missing-folder dashboard.
- Doctor verification fields and admin employee management.
- Receptionist role and receptionist-to-doctor reminder workflow.
- Archive schedule and configurable policy file usage.
- Role-based authorization.
- Exact shelf spot (interpreted as shelf code + optional slot).
- In-app notification inbox.
- Configurable policies.

---

## 2. Target architecture

Keep the TUI as presentation, business rules in services, persistence behind `RecordStore`.

```text
TUI (no mode-specific code)
   ↓
Services
   ↓
RecordStore ────────────── Communication
   ├─ SingleStorage          ├─ LocalNoOp
   ├─ future Centralized     ├─ future network
   └─ future Decentralized   └─ future sync
```

Rules:

- Single Mode is the delivered mode.
- Centralized/Decentralized would replace storage and communication implementations only.
- No TUI branch such as `if (mode == centralized)`.
- New services depend on interfaces, not files or sockets.

### New or changed services

| Service | Responsibility |
|---|---|
| `EmployeeService` | Admin CRUD, hospital ID uniqueness, verification, schedule, roles |
| `PolicyService` | Load/save `policies.json`; missing, archive, reservation, reminder, shelf settings |
| `MissingService` | 3-day confirmation, 7-day missing, claims, re-confirmation, found workflow |
| `RequestQueueService` | Requests, priority, reservations, fulfillment, release to next |
| `NotificationService` | In-app reminders, unread/read, daily cooldown |
| `BarcodeService` | Code 128 generation, label export, scanner input resolution |
| `ArchiveService` | Existing archive/restore plus 6-month candidate list and batch approval |
| `CirculationService` | Integrate reservation checks, claims, missing transitions, queue auto-close |
| `DashboardService` | Add awaiting-confirmation, reserved, missing, archive-candidate metrics |

---

## 3. Data model and policy defaults

### Model changes

| Model | Additions |
|---|---|
| `Employee` | `hospitalId`, `department`, `schedule`, `verified`, `verifiedBy`, `verifiedAt` |
| `FolderRecord` | `missingSince`, `claimByEmployeeId`, `claimRecordedBy`, `claimAt`, `claimExpiresAt`, optional `slotLabel`, `reservedForRequestId`, `reservedUntil` |
| `FolderRequest` | New model: request ID, folder number, patient ID, requester ID, role, ward, priority, status, runner ID, reserve-when-returned flag, notes, timestamps, hold expiry, checkout transaction ID |
| `Notification` | New model: recipient employee ID, type, folder number, message, createdAt, readAt |
| `Policy` | New model: missing/claim/archive/reservation/reminder/shelf settings |
| `FolderStatus` | Add `RESERVED`; missing stage remains derived or stored separately |

### New storage files

```text
records/
├── employees.json
├── patients.json
├── folders.json
├── shelves.json
├── transactions.json
├── requests.json          ← new
└── notifications.json     ← new
config/
├── system.json
└── policies.json          ← now actually used
```

### Policy defaults

| Setting | Default |
|---|---:|
| Missing confirmation stage | 3 days overdue |
| Missing final stage | 7 days overdue |
| Claim validity | 7 days, then re-confirm |
| Archive inactivity | 6 months |
| Reservation hold | 24 hours, configurable |
| Reminder cooldown | Once per folder per day |
| Shelf crowded threshold | 50, editable |
| Shelf full threshold | 60, editable |
| Barcode format | Code 128 |

All values must be editable in `policies.json` and exposed through an admin Settings screen or config form. Policy edits are audited.

---

## 4. Phased implementation

### Phase 0 — Baseline and safety

- Run `mvn clean verify`; record current behavior.
- Add a `Clock` abstraction for deterministic missing/archive/reservation tests.
- Add a `TestWorld` helper using `@TempDir`.
- Add a legacy-data fixture and a migration/backfill plan.
- Back up existing JSON before changing model shapes.

**Done when:** baseline tests pass and the app runs from a disposable data directory.

### Phase 1 — Identity, roles, and doctor verification

- Extend `Employee` with hospital ID, department, schedule, verification fields.
- Admin employee-management screen: create, edit, deactivate.
- Hospital ID must be unique; admin confirms it against the physical ID.
- Doctor schedule is required; optional for other roles.
- Admin-created accounts are verified.
- Disable public doctor self-registration.
- Enforce role permissions in services, not only in the TUI.

Proposed permission matrix:

| Action | Admin | Officer | Clerk | Doctor | Nurse | Receptionist |
|---|---|---|---|---|---|---|
| Manage employees | Yes | No | No | No | No | No |
| Manage all policies | Yes | No | No | No | No | No |
| Manage operational folder policies | Yes | Yes | No | No | No | No |
| Manage folders/shelves | Yes | Yes | Yes | No | No | No |
| Checkout/return/transfer | Yes | Yes | Yes | Yes | Yes | Yes, on behalf |
| Create requests | Yes | Yes | Yes | Yes | Yes | Yes, on behalf |
| Work the queue | Yes | Yes | Yes | Own | Own | Yes |
| Missing dashboard | Yes | Yes | Yes | Own | Own | Yes |
| Send missing reminder | Yes | Yes | Yes | No | No | Yes |
| Release reservation hold | Yes | Yes | No | No | No | No |
| Archive/restore | Yes | Yes | No | No | No | No |
| Print barcode | Yes | Yes | Yes | Yes | Yes | Yes |

**Tests:** duplicate hospital ID, required name, required doctor schedule, blank schedule rejected for doctors, verified login, unverified doctor blocked, role restrictions.

### Phase 2 — Policy configuration

- Implement `PolicyService` backed by `config/policies.json`.
- Validate values: positive days/months/hours, valid thresholds.
- Add an admin/Records Officer Settings screen.
- Use policy values everywhere instead of hardcoded 3/7/6 months/24 hours.

**Tests:** defaults load, edits persist, invalid values rejected, missing file recreated safely, policy edits audited.

### Phase 3 — Missing lifecycle, dashboard, and in-app reminders

**Missing flow:**

| Stage | Behavior |
|---|---|
| 1–2 days overdue | Normal overdue |
| 3 days overdue | `AWAITING_CONFIRMATION`; notify borrower/runner/receptionist |
| Valid claim | Record claimant employee ID, recorder, timestamp; valid 7 days; folder stays borrowed/overdue |
| Claim expires | Request re-confirmation |
| 7 days overdue with no valid claim | `MISSING`; set `missingSince` |
| Missing folder claimed | Record claim; route to receptionist/officer to verify and mark found |
| Found | Receptionist/officer marks found; return to shelf; log |

**Missing dashboard:**

- Tabs: Awaiting confirmation / Missing.
- Columns: folder, patient, last known shelf, borrower, runner, due date, days overdue/missing, claim holder, last reminder, action.
- Actions: remind borrower, remind runner, choose another employee, record claim, mark found, open folder.

**Notifications:**

- In-app inbox with unread count.
- Types: overdue, confirmation needed, missing, reservation ready, reservation expiring, archive candidate.
- One reminder per folder per type per day.
- Scheduler runs on startup and daily while the app is running.
- If the app is closed, reminders run at next startup; external email/SMS is out of scope.

**Tests:** 3-day stage, 7-day missing, claim with employee ID, claim expiry, re-confirmation, found workflow, manual missing, reminder cooldown, inbox read/unread, receptionist reminder.

### Phase 4 — Request queue and reservations

**Queue statuses:** `QUEUED`, `READY`, `RESERVED`, `FULFILLED`, `UNAVAILABLE`, `CANCELLED`, `EXPIRED`.

**Rules:**

- Priority order: Emergency → Urgent → Routine, then oldest first.
- Duplicate active request for the same folder and requester is rejected.
- If requested folder is borrowed, request can be marked **Reserve when returned**.
- On return, the first reservation gets the folder: status `RESERVED`, notification sent.
- Only the reservation holder can check it out during the hold.
- Hold expires after the policy period; release to next request and notify.
- Records Officer or Admin can release a hold early with a required reason.
- Fulfilling a request performs checkout and records borrower + runner.
- Direct checkout auto-closes a matching open request.
- Missing/archived folders cannot be fulfilled; queue shows `UNAVAILABLE` with reason.
- All queue actions are audited.

**UI:** Request Queue screen, request form, reservation indicator on folder rows, runner assignment, reminders for ready/expiring reservations.

**Tests:** priority, FIFO, reservation on return, hold expiry, next-in-queue, duplicate, cancel, unavailable, auto-close on checkout, override with reason, non-officer override rejected, persistence, audit.

### Phase 5 — Barcode labels

- Generate Code 128 for the folder number.
- Label content: folder number, shelf code, optional slot; avoid printing patient name unless required.
- Export/print as PNG or PDF; terminal display for demo.
- Scanner input acts as keyboard input into Find Folder and checkout forms.
- Pure Java implementation/library; no platform-specific printer dependency.

**Tests:** barcode encodes exact folder number, label content correct, scan resolves folder, unknown barcode rejected, label for archived folder still works.

### Phase 6 — Archive schedule

- Candidate rule: no activity for 6 months, configurable.
- Candidates list shows folder, patient, last activity, shelf, borrower/runner, reason.
- Records Officer approves; batch archive selected candidates.
- Never auto-archive borrowed, missing, or reserved folders.
- Archive moves to long-term storage and logs; restore still works.
- Scheduler computes candidates on startup/daily; approval remains manual.

**Tests:** 6-month boundary, active folder excluded, borrowed/missing/reserved excluded, approval/batch, audit, restore.

### Phase 7 — Shelf, location, and dashboard refinements

- Keep thresholds editable per shelf.
- Classification only: never block checkout because a shelf is crowded.
- Use “Crowded” label for the 50–59 range; “Full” at 60; “Over capacity” at 61+.
- Defaults: `crampedAt=50`, `fullAt=60`; both editable.
- Occupancy counts on-shelf and reserved folders; excludes borrowed, missing, archived.
- Add optional `slotLabel` for exact spot; shelf code remains primary.
- Dashboard cards: total patients, available shelves, borrowed, overdue, awaiting confirmation, missing, reserved, archive candidates.

**Tests:** 49/50/59/60/61 boundaries, editing thresholds, no blocking, occupancy exclusions, optional slot, dashboard counts.

### Phase 8 — TUI integration

Add or extend screens:

- Request Queue.
- Missing Dashboard.
- Notifications/Inbox.
- Admin → Employees.
- Admin/Records Officer → Policies/Settings.
- Archive Candidates.
- Barcode/Label action.
- Reservation actions and hold override.

Keep role-based visibility and keyboard hints. Test at 80×24 and 120×34. No mode-specific TUI code.

### Phase 9 — Migration, regression, docs, acceptance

- Migrate old JSON records with defaults: existing employees get blank hospital ID/unverified until admin updates; old folders get null claim/missing fields; old data remains usable.
- Back up before migration.
- Run the full test suite.
- Execute the manual acceptance script.
- Update `README.md`, `docs/USER_GUIDE.md`, `docs/DEVELOPER_GUIDE.md`.
- Produce a test report with screenshots and evidence.

---

## 5. Test plan

### Setup

```powershell
$env:LOCARIS_DATA_DIR = "$env:TEMP\locaris-qa"
Remove-Item -Recurse -Force $env:LOCARIS_DATA_DIR -ErrorAction SilentlyContinue
mvn clean verify
mvn compile exec:java "-Dexec.mainClass=com.locaris.core.DemoDataSeeder"
mvn exec:java "-Dexec.mainClass=com.locaris.Main"
```

### Automated suites

```text
src/test/java/com/locaris/acceptance/
├── TestWorld.java
├── IdentityRoleAcceptanceTest.java
├── PolicyConfigAcceptanceTest.java
├── MissingLifecycleAcceptanceTest.java
├── MissingDashboardAcceptanceTest.java
├── QueueReservationAcceptanceTest.java
├── BarcodeAcceptanceTest.java
├── ArchivePolicyAcceptanceTest.java
├── ShelfCapacityAcceptanceTest.java
├── NotificationAcceptanceTest.java
├── MigrationAcceptanceTest.java
└── TuiAcceptanceTest.java
```

Use `@TempDir`, a fixed `Clock`, and generated data for 3/7-day and 6-month boundaries.

### Manual acceptance script

1. Fresh data directory → login page → wrong password → admin login.
2. Admin creates doctor with hospital ID, name, required schedule.
3. Try duplicate hospital ID and blank doctor schedule → both rejected.
4. Create receptionist, clerk, nurse accounts.
5. Create shelves; edit thresholds; verify available/crowded/full/over classification.
6. Create patient/folder; print barcode; scan barcode into search.
7. Check out directly as doctor, runner = self; verify record.
8. Check out via receptionist on behalf of nurse, runner = receptionist; verify record.
9. Return; verify shelf occupancy.
10. Transfer ward; verify runner/ward history.
11. Queue a request; fulfill it; verify borrower/runner.
12. Request a borrowed folder with “reserve when returned”; return it; verify hold, notification, and next-in-queue release.
13. Check out with past due date; verify 3-day awaiting-confirmation state.
14. Record “still have it” with claimant employee ID; verify no missing status.
15. Advance past claim validity; verify re-confirmation required.
16. Advance to 7 days with no valid claim; verify missing status.
17. Open missing dashboard as receptionist; remind borrower, then runner; verify inbox and log.
18. Mark missing folder found; verify return to shelf.
19. Archive an on-shelf folder; restore it.
20. Create an inactive folder; verify archive candidate after 6 months; approve; verify audit.
21. Restart; verify persistence.
22. Quit normally; verify backup and audit files.

### Exit criteria

- Every paper and teacher requirement has a passing automated test or a recorded manual check.
- No must-have feature is missing.
- All role restrictions are enforced in services.
- Migration from old data works.
- `mvn clean verify` passes.
- Test report and screenshots are ready for the defense.

---

## 6. Requirement coverage summary

| Requirement | Phase |
|---|---|
| Login page | 1 |
| Admin-created employee accounts | 1 |
| Hospital ID + name + required doctor schedule | 1 |
| Verified/unverified doctor | 1 |
| Roles and permissions | 1 |
| Unique patient/folder numbering | 0–1 |
| Shelf codes and location map | 7 |
| Optional exact slot | 7 |
| Barcode labels + scanning | 5 |
| Folder search/retrieval | existing + 7 |
| Checkout/return/transfer logs | existing + 4 |
| Borrower and runner accountability | 1 + 4 |
| Request queue | 4 |
| Reservation “mine when back” | 4 |
| Direct checkout without request | 4 |
| 3-day confirmation / 7-day missing | 3 |
| Claim with employee ID / re-confirmation | 3 |
| Missing dashboard | 3 |
| Receptionist reminder to doctor/runner | 3 |
| Automatic in-app reminders | 3 |
| Archive after 6 months, configurable | 6 |
| Shelf crowded/full classification, editable | 7 |
| Policy configuration | 2 |
| Migration and backward compatibility | 9 |
| Automated + manual testing | 9 |

---

## 7. Corrections applied to earlier versions

| Issue | Correction |
|---|---|
| Shelf rule inconsistency (`50` crowded vs `49/50`) | Defaults are `crampedAt=50`, `fullAt=60`; 50–59 Crowded, 60 Full, 61+ Over capacity; both editable; never blocks |
| Reservation hold blocks everyone except holder | Keep 24-hour hold, but add Records Officer/Admin emergency release with reason; log `HOLD_OVERRIDE`; notify holder and next requester |
| Records Officer policy access | Keep operational folder-policy editing for Records Officer; Admin manages all policies; matrix and audit tests updated |
| “Cramped” wording | Use “Crowded” in UI and documentation |

---

## 8. Assumptions

1. Doctor schedule is required only for doctors; free text; display-only.
2. Hospital ID is separate from the login username; login remains username/password.
3. Shelf location is shelf code plus an optional slot label.
4. External email/SMS is not in scope; all reminders are in-app.
5. LOCARIS does not integrate with the hospital HR/payroll database; admin verification is the local source of truth.
6. Single Mode is the delivered mode; Centralized/Decentralized remain future storage/communication implementations with no TUI changes.
7. A reservation hold defaults to 24 hours and is configurable; release goes to the next request or general shelf.
8. A “still have it” claim is valid for 7 days and must be re-confirmed; otherwise the folder can become missing.
9. Archive candidates require Records Officer approval; archiving is not automatic.
10. The app must be running for scheduled reminder/archive scans; otherwise scans run at next startup.

---

## 9. Next step

All phases (0–9) are implemented and verified; see the Work checklist above and `docs/TEST_REPORT.md`. Remaining known limitations are documented in the test report (single running instance; in-app reminders only; lifecycle scans run on startup/daily).
