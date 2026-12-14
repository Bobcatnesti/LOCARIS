# LOCARIS UI Role Redesign Plan

**Saved:** 2026-12-13
**Status:** Approved direction; **Phase 1 (Logs rename) and Phase 2
(role workspaces + D8–D10 service changes) implemented 2026-12-13** —
`mvn -o clean verify`: 183 tests, 0 failures. Demo dataset scaled down
the same day (78 employees / 100 folders).
**§5.0 verified role-capability list locked 2026-12-13** (service-enforced
today). Three follow-up decisions locked the same day (D8–D10, §10.6–§10.8
resolved): Admin-only security policies, service-enforced Doctor/Nurse
own-scope, service scoped reads in Phase 2. Phases 3–7 are planned, not
yet implemented. Tick a phase only after its tests pass.
**Companion docs:** `LOCARIS_IMPLEMENTATION_PLAN.md` (phases 0–9, delivered),
`README.md`, `docs/USER_GUIDE.md`, `docs/DEVELOPER_GUIDE.md`, `CONTINUE_HERE.md`.

---

## 0. Decisions taken (2026-12-13)

| # | Decision | Rule |
|---|---|---|
| D1 | Roles are already right — do not change them | The service permission matrix (`Roles`, `AuthorizationService`, per-service fresh-actor checks) is the authority, and this redesign primarily changes what the UI **shows**. Three locked service exceptions (D8–D10, 2026-12-13) narrow services to match the planned UI; everything else in §5.0 stands. |
| D2 | One UI per role, not one UI with warnings | Each role gets its own menu, dashboard, shortcuts, and action hints. A screen a role may not use is **absent** — not shown with "Administrator access is required…". |
| D3 | "Movement log" → "Logs", full internal rename | Menu/screen/docs/tests say **Logs**. Internal `Transaction` → `LogEntry`, `transactions.json` → `logs.json`, with a data migration (Phase 1). |
| D4 | Logs visibility scoped by role | Admin/Records Officer: all entries. Clerk/Receptionist: all folder-activity entries. Doctor/Nurse: only entries where they are actor, borrower, runner, or requester ("my activity"). |
| D5 | UI must be modular before future modes land | Screens become independent modules behind a role-filtered navigation registry, so Centralized/Decentralized later plug in storage/sync behind the same services with no screen rewrites. |
| D6 | Decentralized sync uses JGit under one unified store | JGit (Java Git implementation) is added **only** in the decentralized sync boundary. Direction from the product owner: one unified, DB-like storage exposed as a single store (vs. scattering one file per record); Single Mode's multiple JSON files remain the storage behind that store today. The exact git working-tree layout is decided by the Phase 6 proof-of-concept gate (§8.3) — whole-list JSON in git vs. an embedded DB file — because a binary DB file merges badly in git. |
| D7 | Centralized/Decentralized after the UI redesign | Order: Logs rename → role UI → modular split → sync seams → decentralized JGit → centralized. No mode code is built before Phase 5. |
| D8 | Security policies are Admin-only (service-enforced) | `PolicyService` gains field groups: **operational** (Officer allowed) vs **security** (Admin only). All nine current fields are operational, so effective permissions today are unchanged; any future security field defaults Admin-only and Officer's update attempting one is rejected in service. Exceptions to D1: see §10.6. |
| D9 | Doctor/Nurse own-scope is service-enforced | In `CirculationService`, a Doctor/Nurse actor may check out only **to self**, and return/transfer only folders **borrowed by self** (borrower resolved by id/username/display name; free-text self match). Non-clinical operators keep on-behalf behavior. Exception to D1: §10.7. |
| D10 | Scoped reads live in services (Phase 2) | TUI-facing read methods take the signed-in employee and scope rows/counts by role (clinical: own loans/requests/logs/dashboard; handlers/admins: full where §5 allows). Internal unscoped `list()` stays for service-internal use (existence checks, seeder). Folder search-by-number stays available to all roles (location lookup is core function). Exception to D1: §10.8. |

Out of scope: adding a SQL database to Single Mode, network transports,
e-mail/SMS reminders. (Service permission *changes* are in scope only as
D8–D10; the §5.0 list otherwise stands.)

---

## 1. Current state (audited 2026-12-13)

Verified in code (`src/main/java/com/locaris/tui/LocarisTui.java`, ~2,400 lines):

- **One static menu for everyone:**
  `MENU = [Find folder, Check out, Return, Ward transfer, Request queue,
  Shelf capacity, Archive, Movement log, Patients, Employees]` (line 72).
  Navigation is an `int screen` (0–9) with `switch (screen)` dispatch in
  `screenBody()`/`handleScreenKey()`/`refreshTable()` — adding/removing a
  screen for one role today means renumbering everyone else's keys.
- **Forbidden screens are visible, then refuse:** `employeesBody()` renders
  an "Administrator access is required…" warning; `candidatesBody()` does the
  same for Archive/Officer. Other screens show actions to everyone and let
  the service reject them: `patientsBody()` hints `n/Enter/d`,
  `shelvesBody()` hints `n/Enter/d`, `archiveBody()` hints restore,
  `findBody()` hints `c r t a b d q` to all roles.
- **Shortcuts advertised to all:** the footer always lists
  `Alt+N patient, Alt+S shelf, Alt+P policy, Alt+M missing, Alt+I inbox,
  q queue, Alt+A archive, Alt+Q logout` (line 2364) regardless of role.
  `openMissingDashboard()`/`openCandidates()` have no role gate on open.
- **Dashboard totals shown to all:** `statsCards()` renders total patients,
  available shelves, missing totals and archive-ready counts to every role.
- **Authorization lives correctly in services** (`Roles.java` predicates +
  `AuthorizationService.require*` re-reading the actor from storage on every
  mutation). The TUI gates are display-only — this is correct and stays.
- **Mode seams exist but are stubs:** `Config.mode`
  (`single|centralized|decentralized`), `Main` dispatch to
  `nodes.{Single,Centralized,Decentralized}.start()`,
  `storage.RecordStore` interface, and `modules/network/*` placeholders that
  throw "not implemented". `LocarisApplication.initialize()` hard-rejects
  non-single modes and hardcodes `new Storage(...)`.
- The `Transaction` model + `transactions.json` are written by
  `CirculationService`, `RequestService`, `MissingService`, `DemoDataSeeder`.

Target of this redesign is therefore the **presentation layer only**:
navigation, per-role workspace definitions, screen modules, hints,
dashboard scoping, and the Logs rename — plus, later, the sync seams.

---

## 2. Principles

1. **Hide, don't warn.** If a role cannot use a screen/action, it does not
   appear in the menu bar, has no digit-key jump, no Alt shortcut, no footer
   hint, and its dashboard card is absent. No "access required" screens.
2. **Services remain the authority.** Hiding is UX and least-disclosure, not
   security. Every mutation keeps today's fresh-actor service check
   (`AuthorizationService.require*`). A hidden action reached any other way
   still fails in the service.
3. **Roles unchanged.** `Roles.ALL` stays: Administrator, Records Officer,
   Clerk, Doctor, Nurse, Receptionist. Permission predicates in `Roles`
   (`canManageEmployees`, `canManageFolders`, `canArchive`,
   `canHandleMissing`, `canMarkFound`, `canCheckout`,
   `canCreateRequests[ForOthers]`, `canWorkQueue`, `canReleaseHold`, …)
   are the single source both the UI visibility layer and services read.
4. **No mode branching in screens.** Screens depend on services +
   `RecordStore` + an optional sync-status read model — never on files,
   sockets, git, or `Config.mode`. Modes change composition
   (`LocarisApplication`), not screens. (Existing rule, `README.md` §VII.)
5. **Follow the upstream TUI references** (TUI4J + Bubble Tea/Bubbles/Lip
   Gloss model-update-view), per `LOCARIS_IMPLEMENTATION_PLAN.md`.
6. **One screen = one module.** Each screen owns its view, keys, and form(s);
   the shell owns header, menu bar, footer, notices, and routing.

---

## 3. Target architecture

```text
LocarisTui (shell: auth gate, header, menu bar, footer, routing, notices)
   ├─ Navigation: RoleWorkspace -> ordered List<ScreenDef> for the signed-in role
   ├─ Screens (one module each, see §4)
   │    Find · Circulation(checkout/return/transfer forms) · Patients ·
   │    Shelves · Archive(+candidates) · Requests · Missing · Inbox ·
   │    Employees · Policies · Logs · [Sync/Node — future slot]
   ├─ Forms (shared form engine, per-form field definitions)
   └─ Components (table, dashboard cards, key hints, panels — TuiStyles)

Services (unchanged)  ──►  RecordStore (unchanged interface)
                              ├─ Storage            (Single, today)
                              ├─ JGitRecordStore    (Decentralized, Phase 6)
                              └─ RemoteRecordStore  (Centralized, Phase 7)
SyncStatus (read-only status for the future Sync screen; absent in Single)
```

### 3.1 Capability layer (new, Phase 2)

Add `com.locaris.identity.Capability` (enum) mapping 1:1 onto existing
`Roles` predicates, e.g. `MANAGE_EMPLOYEES`, `MANAGE_FOLDERS`,
`MANAGE_SHELVES`, `ARCHIVE_FOLDERS`, `EDIT_OPERATIONAL_POLICIES`,
`EDIT_SECURITY_POLICIES`, `CHECKOUT`, `RETURN_OWN`, `TRANSFER`,
`CREATE_REQUEST`, `CREATE_REQUEST_FOR_OTHERS`, `WORK_QUEUE`,
`RELEASE_HOLD`, `HANDLE_MISSING`, `MARK_FOUND`, `VIEW_LOGS_ALL`,
`VIEW_LOGS_OWN`, `VIEW_INBOX`. `Roles` stays the authority; `Capability`
is derived from it in one place (`Capability.of(Employee)`) so UI and tests
share a single table. No permission logic is duplicated into the TUI.

### 3.2 Navigation registry (new, Phase 2; split in Phase 3)

Replace the static `MENU` list + `int screen` with:

- `ScreenId` enum: `FIND, CHECKOUT, RETURN, TRANSFER, REQUESTS, SHELVES,
  ARCHIVE, LOGS, PATIENTS, EMPLOYEES, (MISSING, INBOX, CANDIDATES are
  screens too, reached by shortcut)`.
- `ScreenDef(id, label, capability, shortcut?)` — one row per screen.
- `RoleWorkspace.of(Employee)` → ordered, visible `List<ScreenDef>` for
  that role (§5 matrix). Digit keys `1…9,0` map onto the **visible list
  index**, so each role's numbering is its own. Alt shortcuts and `q` are
  registered per screen/capability and simply do not exist for roles
  without the capability.
- `screenBody()`/`handleScreenKey()` switch on `ScreenId`, not `int`.

### 3.3 Screen modules (Phase 3 split of `LocarisTui`)

`LocarisTui` (~2,400 lines, 14 constructor services) becomes the shell.
Extract, one screen per file under `com.locaris.tui.screens.*`, each with
`view(ctx)`, `handleKey(ctx, key)`, `rows(ctx)`; forms under
`com.locaris.tui.forms.*`; a `Services` record bundles the 14 services so
screens don't each take a 14-arg constructor. `TuiStyles` and the table /
form engines stay shared. Extract **one screen at a time** behind the
Phase-2 registry, running tests after each, keeping behavior identical.

### 3.4 Composition root (Phase 5)

`LocarisApplication.initialize()` today: rejects non-single modes, then
`new Storage(...)`. Refactor to a composition step:
`RecordStore store = ModeStores.create(config)` (Single → `Storage`;
Decentralized → `JGitRecordStore`; Centralized → remote store), optional
`SyncService`/`SyncStatus` only for network modes, same services, same
(role-filtered) TUI. `nodes.Centralized/Decentralized.start()` gain a
`Config` parameter (today `Main` calls them argument-less). Screens never
learn which mode composed them.

---

## 4. Screen modules inventory

| Module | Today | Notes |
|---|---|---|
| Find folder | menu 1 | Search/scan + detail; action hints become per-role (§5.2) |
| Check out / Return / Ward transfer | menus 2–4 (forms) | One circulation module, three forms |
| Request queue | menu 5 + `q` overlay (duplicate!) | Collapse to **one** module; role-scoped rows (§5) |
| Shelf capacity | menu 6 | Manage screen |
| Archive (+candidates overlay) | menu 7 + `Alt+A` | Candidates become part of this module |
| Logs | menu 8 (`movementBody`) | Renamed Phase 1; scoped Phase 2 |
| Patients | menu 9 | Manage screen |
| Employees | menu 0 | Administration screen |
| Missing dashboard | `Alt+M` overlay | Becomes a module screen for handling roles |
| Inbox | `Alt+I` overlay | Own notifications, all roles |
| Policies | `Alt+P` form | All policy fields, Admin/Officer (service today; no security split — see §5.0) |
| Sync/Node status | — (future) | Slot reserved; Phase 5–7. Hidden in Single. |

---

## 5. What each role can do — verified list, then per-role UI matrix

### 5.0 Verified capability list (service-enforced today, 2026-12-13)

Source of truth: `Roles.java` predicates + `AuthorizationService`
(`requireActive`/`requireFolderManager`/`requireArchiveManager`/
`requireCheckout`/`requireMissingHandler`) + the checks inside each
service. This is what the code enforces **now**; §5.1–§5.5 are the
planned UI on top of it. Where planned UI is stricter than today's
service, it is footnoted — stricter UI alone does not change services.

Legend: **✓** can · **own** only own/self-scoped · **—** cannot.

| Capability (service-enforced) | Administrator | Records Officer | Clerk | Doctor | Nurse | Receptionist |
|---|:---:|:---:|:---:|:---:|:---:|:---:|
| Create / edit / verify / activate-deactivate employee accounts | ✓ | — | — | — | — | — |
| Patients: create, edit, delete | ✓ | ✓ | ✓ | — | — | — |
| Folders: create, edit (number/shelf/slot), delete | ✓ | ✓ | ✓ | — | — | — |
| Shelves: create, edit thresholds, delete | ✓ | ✓ | ✓ | — | — | — |
| Archive / restore a folder | ✓ | ✓ | — | — | — | — |
| Approve archive candidates (batch) | ✓ | ✓ | — | — | — | — |
| Update policies (`policies.json`, all 9 fields¹) | ✓ | ✓ | — | — | — | — |
| Check out a folder (as operator/actor) | ✓ | ✓ | ✓ | ✓² | ✓² | ✓ |
| Return a folder | ✓ | ✓ | ✓ | ✓² | ✓² | ✓ |
| Ward transfer | ✓ | ✓ | ✓ | ✓² | ✓² | ✓ |
| Mark a folder missing (manual) | ✓ | ✓ | ✓ | — | — | ✓ |
| Send missing/overdue reminder to borrower or runner | ✓ | ✓ | ✓ | — | — | ✓ |
| Record/re-confirm a "still have it" claim for someone else | ✓ | ✓ | ✓ | — | — | ✓ |
| Record/re-confirm a claim for **self** (folder held by you) | ✓ | ✓ | ✓ | own | own | ✓ |
| Mark a missing folder **found** (return to shelf) | ✓ | ✓ | —³ | — | — | ✓ |
| Create a folder request for self | ✓ | ✓ | ✓ | ✓⁴ | ✓⁴ | ✓ |
| Create a request **for someone else** | ✓ | — | — | — | — | ✓ |
| Fulfill / cancel **others'** requests (queue work) | ✓ | ✓ | ✓ | — | — | ✓ |
| Fulfill / cancel **own** request | ✓ | ✓ | ✓ | ✓² | ✓² | ✓ |
| Release a reservation hold early (reason required) | ✓ | ✓ | — | — | — | — |
| Export barcode label, search/scan folders | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| Read own inbox, mark own notifications read | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |

¹ **Correction (2026-12-13):** there is no operational/security split in
the service today. `PolicyService.update()` lets Admin **and** Records Officer
change all nine fields (awaiting-confirmation days, missing-after days,
claim validity days, archive-inactivity months, reservation-hold hours,
reminder-cooldown hours, default shelf cramped/full thresholds, loan
days). `Roles.canManageSecurityPolicies` exists but is unused.
**Decided (D8):** split in Phase 2 — all nine current fields are
*operational* (Officer keeps them); *security* fields (none exist yet)
become Admin-only, enforced in `PolicyService`.

² Doctor/Nurse: only if **verified** (admin checked the hospital ID).
Unverified clinical staff cannot take custody: checkout/return/transfer
and request fulfillment are blocked. They may still queue a request (⁴).

³ Clerk exception: handlers may mark missing, remind, and claim, but
**mark-found is Admin/Officer/Receptionist only** (`canMarkFound`
excludes Clerk).

⁴ `canCreateRequests` is active-only: an unverified Doctor/Nurse may
queue; verification is required only at fulfillment (`canCheckout`
re-checked on the requester).

**Per role, in plain words:**

- **Administrator** — everything above; the only account manager.
  Guards: cannot deactivate own account; cannot demote/deactivate the
  last active administrator. Admin-created accounts start verified;
  Doctors additionally require a schedule. Admin/Records Officer cannot
  self-register — only an administrator creates them.
- **Records Officer** — records room: patients/folders/shelves, archive
  + candidates, all policies, missing (remind/mark/claim/found), queue
  work, hold release, circulation for any borrower. No employee
  management; requests for self only.
- **Clerk** — day-to-day records work: patients/folders/shelves,
  circulation, missing reminders/marks/claims, queue work. No archive,
  policies, employees, hold release, or mark-found; requests self only.
- **Doctor / Nurse** — clinical borrowers: find, borrow/return/transfer
  (verified), own requests (fulfill/cancel own), self-claim held
  folders, own inbox, barcode labels. No records management. Doctor ≠
  Nurse only in administration: Doctor requires a schedule to verify,
  Nurse does not.
- **Receptionist** — front desk: circulation and requests **on behalf
  of others** (unique besides Admin), queue work, full missing handling
  including mark-found and reminders. No patients/folders/shelves
  management, archive, policies, employees, or hold release.

**Rules for everyone:** self-registration (Clerk/Doctor/Nurse/
Receptionist) creates an *inactive + unverified* account that cannot
sign in until an Admin activates it (clinical also needs verification);
inactive/unknown accounts cannot mutate anything (actor re-read from
storage on every mutation); unknown/legacy roles fail closed for
borrowing/requests; checkout *to* a known account requires that account
to be borrow-eligible; folder delete is blocked while
borrowed/missing/reserved; archive only from on-shelf with no active
reservation; fulfill only head-of-queue with the folder on-shelf, not
archived, and not reserved for another request.

**Gap the redesign must close:** read paths (patient/folder/shelf/
employee lists, dashboard totals, missing views, Logs list) have **no
service role check today** — any signed-in user can read everything.
**Decided (D10):** Phase 2 adds actor-scoped service reads for the TUI
(scoped dashboard counts, own requests/logs for Doctor/Nurse, handler-
only views where §5.1 says absent); internal unscoped `list()` remains
for service-internal use. Likewise **D9:** Doctor/Nurse own-scope for
checkout/return/transfer becomes service-enforced in Phase 2, not
UI-only. Both are exceptions to D1 (§10.7–§10.8).

### Planned UI workspaces (detail in §5.1–§5.5 below; authority for Phase 2 + tests)

Legend: **✓** full access · **own** scoped to the signed-in user ·
**read** read-only · **—** absent (not in menu, no shortcut, no hint).

`Roles` predicates behind the matrix: `canManageEmployees` (Admin);
`canManageFolders` (Admin/Officer/Clerk); `canArchive` (Admin/Officer);
`canManageOperationalPolicies` (Admin/Officer — today gates *all*
policy fields, see §5.0¹); `canHandleMissing`
(Admin/Officer/Clerk/Receptionist); `canMarkFound`
(Admin/Officer/Receptionist); `canCheckout` (all known roles, clinical
must be verified); `canCreateRequests` (all active);
`canCreateRequestsForOthers` (Admin/Receptionist); `canWorkQueue`
(= `canHandleMissing`); `canReleaseHold` (Admin/Officer).
`canManageSecurityPolicies` is currently unused (see §5.0¹).

### 5.1 Screens

| Screen | Administrator | Records Officer | Clerk | Doctor | Nurse | Receptionist |
|---|---|---|---|---|---|---|
| Find folder | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| Check out | ✓ | ✓ | ✓ | own, verified only | own, verified only | ✓ on behalf |
| Return | ✓ | ✓ | ✓ | own | own | ✓ on behalf |
| Ward transfer | ✓ | ✓ | ✓ | own | own | ✓ on behalf |
| Request queue | ✓ work all | ✓ work all | ✓ work all | own | own | ✓ work all |
| Shelf capacity | ✓ manage | ✓ manage | ✓ manage | — | — | — |
| Archive (+ candidates) | ✓ | ✓ | — | — | — | — |
| Logs | ✓ all | ✓ all | ✓ folder activity | own activity | own activity | ✓ folder activity |
| Patients | ✓ manage | ✓ manage | ✓ manage | — | — | — |
| Employees | ✓ manage | — | — | — | — | — |
| Policies (`Alt+P`) | ✓ all fields | ✓ operational fields¹ | — | — | — | — |
| Missing dashboard (`Alt+M`) | ✓ | ✓ | ✓ | —* | —* | ✓ |
| Inbox (`Alt+I`) | own | own | own | own | own | own |
| Sync/Node (future) | ✓ (modes only) | read (modes only) | — | — | — | — |

\* Doctor/Nurse get no Missing dashboard. Their overdue items arrive via
Inbox, and the "still have it" claim action is offered on their **own**
borrowed folders in Find/Details. Verified in service 2026-12-13:
`MissingService.claim` already allows a non-handler to claim **self**
when the folder's borrower/runner matches their account
(`MissingService.java:332-339`) — Phase 2 wires exactly that, no service
change. Note the Doctor/Nurse "own" scoping for
checkout/return/transfer (§5.1) is stricter than today's service, which
allows any eligible borrower; **decided D9:** Phase 2 enforces own-scope
in `CirculationService` (checkout to self only; return/transfer only own
borrows), not UI-only.

Archived folders remain **findable read-only** in Find for every role
(today's behavior); restore/archive actions are absent for non-managers.

### 5.2 Find-folder actions per role (footer hints generated from capabilities)

| Key | Action | Who sees it |
|---|---|---|
| `c` | Check out | Admin/Officer/Clerk/Receptionist; Doctor/Nurse only if verified (borrower = self) |
| `r` | Return | Admin/Officer/Clerk/Receptionist; Doctor/Nurse for own borrows |
| `t` | Transfer | Admin/Officer/Clerk/Receptionist; Doctor/Nurse for own borrows |
| `a` | Archive/restore | Admin/Officer only |
| `m` | Mark missing | Admin/Officer/Clerk/Receptionist |
| `b` | Barcode label | All roles |
| `d` | Delete folder | Admin/Officer/Clerk (folder managers) |
| `q` | Request | All active roles (own; Receptionist/Admin may request for others) |

Unverified Doctor/Nurse: Find still works, but `c` is absent and the detail
pane shows "Account pending verification — ask an administrator" instead.
Requests remain available (`canCreateRequests` is active-only today).

### 5.3 Dashboard cards per role

| Card | Admin | Officer | Clerk | Doctor | Nurse | Receptionist |
|---|---|---|---|---|---|---|
| Total patients | ✓ | ✓ | ✓ | — | — | — |
| Available shelves / capacity | ✓ | ✓ | ✓ | — | — | — |
| Borrowed (total) | ✓ | ✓ | ✓ | own borrowed | own borrowed | ✓ |
| Overdue (total) | ✓ | ✓ | ✓ | own overdue | own overdue | ✓ |
| Awaiting confirmation | ✓ | ✓ | ✓ | own | own | ✓ |
| Reserved holds | ✓ | ✓ | ✓ | own ready/expiring | own ready/expiring | ✓ |
| Missing | ✓ | ✓ | ✓ | — | — | ✓ |
| Archive ready | ✓ | ✓ | — | — | — | — |
| Unread notifications | ✓ own | ✓ own | ✓ own | ✓ own | ✓ own | ✓ own |

### 5.4 Shortcuts per role

| Shortcut | Administrator | Records Officer | Clerk | Doctor | Nurse | Receptionist |
|---|---|---|---|---|---|---|
| `Alt+N` new patient | ✓ | ✓ | ✓ | — | — | — |
| `Alt+S` new shelf | ✓ | ✓ | ✓ | — | — | — |
| `Alt+P` policies | ✓ | ✓ | — | — | — | — |
| `Alt+M` missing | ✓ | ✓ | ✓ | — | — | ✓ |
| `Alt+I` inbox | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `Alt+A` archive candidates | ✓ | ✓ | — | — | — | — |
| `q` request queue | ✓ | ✓ | ✓ | ✓ own | ✓ own | ✓ |
| `Alt+Q` log out | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |

The footer is built from the role's registered shortcuts only.

### 5.5 Logs scoping (D4)

- **All:** Administrator, Records Officer.
- **Folder activity (all `LogEntry` rows):** Clerk, Receptionist —
  `LogEntry` is by definition folder circulation history; policy/security
  audit events live in `events/audit.jsonl`, not in this screen.
- **Own activity:** Doctor/Nurse — rows where the signed-in user is the
  actor, borrower, or runner. Borrower identity verified 2026-12-13:
  stored as free text, resolved case-insensitively against employee
  **id / username / display name** (`CirculationService.java:200-211`);
  request fulfillment stores the requester's **display name**
  (`RequestService.java:400`). The Phase 2 scoped read must match all
  three forms (plus `actor` = username). Implemented as an
  actor-scoped service read (D10) — the TUI renders what the service
  returns; today's Logs read has no service role check (§5.0 gap).
- The screen title is **Logs** for every role; the own-scoped view adds the
  subtitle "your activity".

---

## 6. Phase 1 — "Movement log" → "Logs" full rename ✅

User-visible and internal, with data migration:

- [x] Menu item `Movement log` → `Logs`; `movementBody()` → `logsBody()`;
  `transactions()` → `logEntries()`; empty-state "No logs recorded yet."
- [x] Model `com.locaris.models.Transaction` → `LogEntry` (same fields/JSON
  shape); all service/TUI/seeder/test references updated.
- [x] `Storage.TRANSACTIONS` (`transactions.json`) → `Storage.LOGS`
  (`logs.json`); `LEGACY_TRANSACTIONS = "transactions.json"` retained for
  migration.
- [x] **Migration in `Storage.initialize()`** (after validate + startup
  backup, which now also snapshots a legacy file when present):
  legacy-only → atomic move to `logs.json`; both present → merge legacy
  entries whose `id` is absent from `logs.json`, then preserve the legacy
  file as `records/transactions.json.migrated`. Legacy fixtures in
  `LegacyRecordCompatibilityTest` now assert this migration.
- [x] Docs (`README`, `USER_GUIDE`, `DEVELOPER_GUIDE`, `TEST_GUIDE`),
  screenshots, and `latestUIReference.html` updated to "Logs".
- [x] `mvn clean verify` passes (test count unchanged).
- Not renamed: `events/audit.jsonl` (audit stream, different record) and
  `com.locaris.modules.Logs` (diagnostic file logger `logs/locaris.log` —
  distinct from folder `LogEntry` records shown on the Logs screen).

Exit criteria: no `Transaction`/`transactions.json`/`Movement log`
references remain except the legacy-migration constant/tests and the
historical `LOCARIS_IMPLEMENTATION_PLAN.md` phases 0–9 record.

---

## 7. Phases 2–4 — Role workspaces, then modular split

### Phase 2 — Capability + role-filtered navigation (in current `LocarisTui`)

- Add `Capability` (§3.1) derived from `Roles`; unit-test the full
  role × capability table against `Roles` predicates.
- Add `ScreenId` + `ScreenDef` + `RoleWorkspace` (§3.2) implementing §5.
- Menu bar, digit keys, footer, Alt shortcuts, and `q` render/register
  **only** the signed-in role's screens/shortcuts. Remove the
  "access required" bodies from `employeesBody()`/`candidatesBody()`
  (unreachable by construction; keep service checks as backstop).
- Dashboard cards per §5.3; Find hints per §5.2; Logs scoping per §5.5;
  queue rows scoped to own for Doctor/Nurse (fulfill/cancel own only;
  `x` release-hold absent without `canReleaseHold`).
- **Service changes (locked D8–D10):**
  `PolicyService` field groups — operational (all nine current fields,
  Officer allowed) vs security (Admin-only; none exist yet, group +
  rejection wired and tested); `CirculationService` clinical own-scope
  (Doctor/Nurse: checkout-to-self, return/transfer own borrows only);
  actor-scoped TUI reads (`DashboardService` counts, `RequestService`
  queue rows, Logs entries — clinical own, handlers per §5) with
  internal unscoped `list()` kept for service-internal use. Update
  service/TUI acceptance tests for the new denials (officer security
  edit, clinical checkout-to-other, clinical return of another's
  borrow, scoped-read row sets per role).
- Requests screen duplication (menu 5 + `q` overlay) collapses behind the
  same `ScreenId.REQUESTS` module registration.
- New `RoleUiVisibilityAcceptanceTest`: for each of the 6 roles, sign in,
  assert menu labels/order, dashboard cards, footer shortcuts, that
  forbidden digit/Alt keys are no-ops, and Logs row scoping.
- Demo logins: add primary Clerk and Nurse demo accounts if absent (today:
  admin/doctor/reception/records) so every workspace is explorable.

**Done when:** each role sees only its §5 workspace; `mvn clean verify`
green. (Per-role screenshots are Phase 4 polish.)
**Status 2026-12-13:** done — `Capability` + `ScreenId`/`visibleScreens`
in `LocarisTui`, per-role dashboard/Find/footer/requests, D8 policy
groups, D9 clinical own-scope, D10 scoped reads
(`statsFor`/`queueFor`/`viewsFor`/`logEntriesFor`), Clerk+Nurse demo
logins, `RoleScopedAccessAcceptanceTest` (4) +
`roleWorkspacesHideForbiddenScreensShortcutsAndCards` smoke test;
139 tests green.

### Phase 3 — Split `LocarisTui` into shell + screen modules

Extract screens/forms one at a time (§3.3) with tests green after each.
`LocarisTui` keeps only: auth views, shell layout (header/menu/footer),
routing to the active `ScreenDef`, shared table/form engines, notices.
No behavior change in this phase.

**Done when:** no screen logic remains in `LocarisTui` except routing;
smoke/acceptance tests unchanged and green.
**Status 2026-12-13 (first extraction):** shell layout components moved
to `com.locaris.tui` — `TuiRender` (full-width/truncate/fit helpers),
`DashboardCards`, `MenuBarRenderer`, `FooterBar`, plus top-level
`ScreenId`/`ScreenDef`; `LocarisTui` delegates (`statsCards()`,
`menuBar()`, `footer()` are now one-liners). Smoke suite green,
behavior unchanged. Per-screen bodies/handlers remain in `LocarisTui`
behind the Phase 2 routing (further extraction continues screen by
screen; tracked here rather than silently dropped).

### Phase 4 — Polish per workspace

Per-role dashboard polish (§5.3 visual layout only — scoped count
queries land in Phase 2 per D10),
unverified-clinical Find notice (§5.2), own-profile display in the shell
header (name/role/department; doctor schedule already on the employee
record), docs (`USER_GUIDE` per-role sections, `README` controls table),
screenshots at 80×24 and 120×34 for Clerk/Doctor/Nurse/Receptionist.

---

## 8. Phases 5–7 — Future modes (Centralized / Decentralized + JGit)

Design constraint for everything below: **screens and services do not
change.** Only composition (`LocarisApplication`, `nodes.*`), the
`RecordStore` implementation, and a new sync component change.

### Phase 5 — Sync seams (no mode goes live)

- `ModeStores.create(config)` + `SyncStatus` read model (mode, node id,
  peer/remote reachability, last sync time/result, conflict state);
  `null`/absent in Single.
- `nodes.Centralized.start(Config)` / `Decentralized.start(Config)`
  signatures; `Main` passes config. Stubs still fail loudly until their
  phase, with the existing clear message.
- Reserved Sync screen module slot (§4), registered only when a sync
  component is present, capability `VIEW_SYNC_STATUS` (Admin; Officer
  read-only per §5.1).
- Config additions, parsed/validated now, used later:
  `LOCARIS_GIT_REMOTE`, `LOCARIS_SYNC_PEERS`, `LOCARIS_SYNC_INTERVAL_MINUTES`
  (defaults documented in `.env.example`).

**Done when:** Single Mode behavior/tests identical; unit tests cover
config parsing and composition selection.
**Status 2026-12-13:** done — `ModeStores.Composed` composition in
`LocarisApplication` (RecordStore + optional local Storage + sync
provider/lifecycle), `SyncStatus`/`SyncStatusProvider`, Sync screen
slot (`ScreenId.SYNC`, `Y` menu key / `Alt+Y`, Admin sync-now,
Officer read-only, hidden in Single), `nodes.*.start(Config)`, Main
port-check only for a listening master, `RecordStore` JSON-object
defaults with `PolicyService` on the interface, config additions
(`LOCARIS_GIT_REMOTE`, `LOCARIS_SYNC_PEERS`,
`LOCARIS_SYNC_INTERVAL_MINUTES`, `LOCARIS_CENTRALIZED_ROLE`,
`LOCARIS_MASTER_HOST/PORT`) with env-injectable `Config` for tests.
144 tests green.

### Phase 6 — Decentralized mode with JGit

**Dependency:** `org.eclipse.jgit:org.eclipse.jgit` in `pom.xml`
(transitives: JavaEWAH, `slf4j-api`, commons-codec — shade plugin already
bundles transitives). Pin the latest JGit verified compatible with Java 21
at implementation time (checked 2026-12-13: latest on Maven Central is
`8.0.0.202612020050-r`; fall back to the newest 7.x if 8.x requires a newer
JDK). JGit is referenced **only** from the decentralized sync package, so
Single Mode never loads it.

**New package:** `com.locaris.sync.jgit` (sibling of `storage`):

- `JGitRecordStore implements RecordStore` — delegates reads/writes to a
  local `Storage` (the unified store, D6) in a git working tree; after a
  write batch it `git add`s the changed record files and commits
  (author/committer = node id + acting user where known, message =
  operation, e.g. audit action). Uses JGit APIs: `Git.cloneRepository/init`,
  `Repository`, `AddCommand`, `CommitCommand`, `StatusCommand`.
- `JGitSyncService` — `fetch` + merge (`PullCommand`/`FetchCommand` +
  `MergeCommand`) and `PushCommand` to the configured remote
  (`LOCARIS_GIT_REMOTE`, POC transport: `file://` bare repository on a
  shared folder/LAN path; no SSH key management in POC scope). Runs on a
  schedule (`LOCARIS_SYNC_INTERVAL_MINUTES`) on its own executor, and on
  demand from the Sync screen (Admin). All store access stays under the
  existing `synchronized(storage)` monitor discipline (`CONTINUE_HERE.md`).
- Working-tree rules: `.gitignore` inside the data repo excludes
  `locaris.lock`, `logs/`, `labels/`, `backups/`. Commit only record/config
  files that services actually wrote. **Warning to document:** a synced
  repo contains `employees.json` password hashes — peer/shared remotes
  only, never a public remote; excluding `employees.json` (accounts stay
  per-node) is a Phase 6 gate decision.

**Phase 6 gate — file layout POC (decides D6 concretely).** Prototype
two-node sync (two temp data dirs + one bare `file://` remote) and compare:
(a) today's whole-list JSON files committed verbatim (one unified store,
multiple files — simplest, but concurrent edits to the same list conflict);
(b) an embedded DB single file (e.g. SQLite) inside git (unified like a
real DB, **but** binary diffs/conflicts in git are unmergeable textually —
likely rejected by POC evidence unless sync is whole-file last-writer-wins
with explicit operator acknowledgement); (c) one file per record (best
merge behavior, largest migration — currently against D6 direction).
Pick based on conflict behavior in the POC, record the decision here, then
implement. Whichever layout wins, conflicts are **never** silently
overwritten: the Sync screen lists conflicted files and Admin/Officer
resolve ours/theirs per file (JGit `MergeResult`).

**Tests:** two-node JGit loopback (`@TempDir`): node A checkout → sync →
node B sees it; concurrent different-folder edits merge; concurrent
same-file conflict surfaces as conflict state, not data loss; legacy
migration still applies; Single Mode tests untouched/green.
Deterministic JSON note: `Storage` already writes indented, field-ordered
JSON; if POC diffs are noisy, sort list-by-`id` on write in the JGit store
only (gate decision, documented).

**Done when:** `LOCARIS_MODE=decentralized` runs the full role UI against
`JGitRecordStore` with the POC-chosen layout; docs updated.
**Status 2026-12-13:** done. POC decision: **(a) whole-list JSON verbatim**
(one unified store — today's files in a git working tree); (b) binary DB
rejected (unmergeable in git), (c) per-record files rejected per D6.
`JGitRecordStore` delegates to local `Storage` and marks writes dirty;
`JGitSyncService` commits, fetches/merges `FETCH_HEAD`, pushes (push
rejections are errors, not silence), on schedule + Sync screen + close.
Conflicts surface in `SyncStatus` (`conflict=true`, file list in detail)
and are left for an administrator to resolve in the working tree —
never auto-overwritten. `employees.json` (password hashes) syncs with
the rest: private peer remotes only, never a public remote (documented
in README). JGit pinned at 7.8.1.202611041320-r (Java 17 target;
8.x needs Java 25). `JGitDecentralizedTest` (2) green; 146 tests total.

### Phase 7 — Centralized mode

Master-authoritative store behind `RecordStore` (remote client), replacing
the `modules/network/*` stubs (`Communication`, `Sync`, `Replication`,
`Transport`) with real implementations; master election/failover per
`README.md` §VI stays a **design gate** before coding (protocol, auth
between nodes, offline behavior). The Sync screen shows master
reachability/last-sync from the same `SyncStatus` model. JGit is not used
here. No screen/service changes.

**Done when:** a second machine/process can run against a master; failover
behavior documented and tested at the store level.
**Status 2026-12-13:** master/client done; election/failover remains the
open gate. `CentralServer` (authoritative local Storage, newline-JSON
wire protocol, thread-per-client) + `RemoteRecordStore` client
(`SyncStatusProvider` too: ping = syncNow) composed via `RemoteMode`;
master role (`LOCARIS_CENTRALIZED_ROLE=master`) blocks serving with no
TUI, client role runs the full role UI against the master (demo seeding
skipped for clients — seed the master's data dir instead; shutdown
backup skipped — the master backs up). Old `modules/network` stubs
(`Communication`, `Sync`, `Replication`, `Transport`, `PingPong`)
deleted; `PortChecker` kept for the master's bind pre-check.
`CentralizedStoreTest` (1, real loopback socket) green; 147 tests
total. **Not implemented (documented gate):** master election,
failover/reconnect, wire authentication/encryption — trusted LAN only.

---

## 9. Testing & docs per phase

- Every phase: `mvn clean verify` green; keep the reported test count in
  `README`/`docs/TEST_REPORT.md`/`docs/TEST_GUIDE.md` in sync.
- Phase 2 adds `RoleUiVisibilityAcceptanceTest` (the §5 matrix as tests).
- Phase 6 adds JGit two-node/conflict tests (above); no network beyond
  `file://` temp dirs.
- Manual script per phase: sign in as each of the 6 demo roles; confirm
  menu/dashboard/shortcuts match §5; forbidden keys do nothing; services
  still reject direct calls (existing `ServiceAuthorizationAcceptanceTest`).
- Screenshots per role at 120×34 (+80×24 spot checks) in `docs/screenshots/`.

## 10. Risks / open gates

1. **Borrower identity in `LogEntry`** — verified 2026-12-13: free text
   resolved by id/username/display name; fulfillment stores display
   name. Phase 2's §5.5 filter must match all three forms. (Closed as a
   question; implementation follows §5.5.)
2. **Whole-list JSON git conflicts** may make layout (a) unworkable for
   busy multi-node use — that is exactly what the Phase 6 POC must prove
   or refute before committing to it.
3. **Password hashes in a synced repo** — private remotes only; decide
   `employees.json` exclusion at the Phase 6 gate.
4. **Mode composition refactor** touches startup/locking
   (`LocarisApplication`, instance lock, lifecycle scheduler) — Phase 5
   must keep Single Mode byte-for-byte behavior; covered by existing
   persistence/lock tests.
5. Run/dynamic-search loops in `CONTINUE_HERE.md` apply to every phase.
6. **Policies split — RESOLVED (D8, 2026-12-13):** security policies
   Admin-only, enforced in `PolicyService` via field groups. All nine
   current fields are operational (Officer keeps effective rights
   today); future security fields default Admin-only. Phase 2 adds the
   grouping + rejection tests (Officer change touching a security field
   is denied and unaudited-partial writes cannot occur).
7. **Doctor/Nurse own-scope — RESOLVED (D9, 2026-12-13):**
   service-enforced in Phase 2. `CirculationService`: Doctor/Nurse
   actor → checkout borrower must resolve to self; return/transfer only
   when the folder's borrower resolves to self. Free-text borrower that
   does not resolve to the actor is denied for clinical actors.
8. **Scoped reads — RESOLVED (D10, 2026-12-13):** actor-scoped service
   reads for TUI paths in Phase 2 (dashboard counts, requests, logs;
   handler-only internal lists stay internal). Folder search-by-number
   remains available to all signed-in roles.

## 11. Phase checklist

- [x] **Phase 1** — Logs full rename + `logs.json` migration (with this plan)
- [x] **Phase 2** — `Capability`, role-filtered menu/dashboard/shortcuts, Logs scoping, visibility tests, Clerk/Nurse demo logins (2026-12-13; + D8–D10 service changes; demo scaled to 78 employees/100 folders)
- [x] **Phase 3** — Split `LocarisTui` into shell + screen/form modules (2026-12-13 first extraction: TuiRender/DashboardCards/MenuBarRenderer/FooterBar/ScreenId/ScreenDef; screen bodies remain behind routing in shell)
- [x] **Phase 4** — Per-role dashboard queries (landed in Phase 2 per D10), unverified-clinical notice (Phase 2), docs + screenshots (2026-12-13: header profile line at tall heights, USER_GUIDE roles section, `docs/screenshots/10-role-*-120x34.txt` per role)
- [x] **Phase 5** — Sync seams: composition, `SyncStatus`, reserved Sync slot, config (2026-12-13)
- [x] **Phase 6** — Decentralized JGit store + sync, layout POC gate, two-node tests (2026-12-13; whole-list JSON chosen, JGit 7.8.1)
- [x] **Phase 7** — Centralized remote store (2026-12-13 master/client done; election/failover/authenticated transport remain a documented future gate)
