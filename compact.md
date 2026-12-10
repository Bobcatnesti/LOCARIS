Objective
Complete the full LOCARIS plan from the paper and teacher feedback, through all phases (Phases 0–9), with tests and a resumable checklist. All phases are now implemented and verified.
Requirements
All paper features and teacher feedback are must-have; nothing gets cut.
Single Mode only; future Centralized/Decentralized may differ only in storage/communication with no TUI changes.
UI work must follow TUI4J/Bubble Tea/Bubbles/Lip Gloss upstream references.
Plan checklist: tick [x] only after code compiles and tests pass.
User must be able to resume by checking C:\Users\ascen\.opencode\plan\LOCARIS_IMPLEMENTATION_PLAN.md (repo copy: LOCARIS_IMPLEMENTATION_PLAN.md); remind user after each sector.
Menu shortcut keys must remain 0-9 only; no 11th menu item.
Decisions
Request queue uses FolderRequest with priority (Emergency, Urgent, Routine) then FIFO ordering; Alt+Q overlay in TUI.
Direct checkout auto-closes matching open request; return triggers reserve-on-return hold (default 24 hours).
Records Officer or Admin emergency hold release audits with HOLD_OVERRIDE and requires a reason.
Barcode generation uses pure-Java Code 128 (code set B) with PNG label export to <data>/labels/ and scanner input normalization.
Label printing triggered via b on Find folder and Archive screens in TUI.
Archive candidates: configurable inactive months (default 6) via PolicyService; borrowed/missing/reserved/archived folders excluded; Records Officer/Admin batch approval via Alt+A overlay (Space select, a approve selected, p approve all), audited as ARCHIVE_APPROVED.
Shelf classification: 0-49 Available, 50-59 Crowded (CapacityStatus.CROWDED; JSON key crampedAt kept for legacy), 60 Full, 61+ Over capacity; never blocks circulation. Occupancy counts on-shelf plus live reservations.
FolderRecord gained optional slotLabel (legacy 20-arg constructor kept); shown in CirculationService.location, patient form, candidate screen, and barcode labels.
Work State
Completed
Phase 0/1: Identity, roles, doctor verification, admin employee management, authorization, legacy migration/backups.
Phase 2: PolicyService with config/policies.json, defaults, fallback repair, audit, and Alt+P form. All defaults now consumed by services (Phase 2 last box ticked).
Phase 3: Missing lifecycle (3-day confirmation, 7-day missing), claims with reconfirmation, in-app notifications/reminders (Alt+I), and missing dashboard (Alt+M).
Phase 4: FolderRequest, RequestPriority, RequestStatus, requests.json, RequestService, circulation hooks, Alt+Q TUI queue overlay, QueueReservationAcceptanceTest (9 tests).
Phase 5: BarcodeService (Code 128 set B, scanner normalization, PNG export), BarcodeAcceptanceTest (7 tests), b key export in TUI, integrated in LocarisApplication.
Phase 6: ArchiveService candidates() with configurable inactive months (injected Clock + PolicyService), exclusions, Records/Admin batch approval with ARCHIVE_APPROVED audit, manual archive blocked for reserved folders, ArchivePolicyAcceptanceTest (5 tests), Alt+A Archive Candidates TUI overlay with smoke test.
Phase 7: CapacityStatus CRAMPED renamed CROWDED (50/60 defaults, JSON keys unchanged), DashboardStats extended (awaitingConfirmation, reserved, archiveCandidates), DashboardService uses injected Clock/PolicyService/ArchiveService, optional slotLabel end-to-end, ShelfCapacityAcceptanceTest (7 tests), two-row dashboard cards at >=34 rows / compact row below.
Phase 8: Archive Candidates screen and Barcode/Label action verified in TUI smoke tests (8 tests); 80x24 and 120x34 layout rendering test; no mode-specific TUI code (grep-verified, display text only).
Phase 9: mvn -o clean verify passes (66 tests, 0 failures; shade plugin pinned 3.6.1 -> 3.6.0 because 3.6.1 was not in the offline cache and the environment had no DNS); README/USER_GUIDE/DEVELOPER_GUIDE updated; docs/TEST_REPORT.md with manual-script-to-test mapping; text screen captures in docs/screenshots/ (01-login, 02-find-folder, 03-archive-candidates at 120x34).
Functional audit (post-Phase 9): every public service function traced to its callers; live exercises passed for demo dataset seeding/logins, TUI form submits and overlay keys (incl. Space-select), claim/reconfirm, recovery, delete guards, and notification helpers. Dead-but-harmless helpers noted: AuthenticationService.listEmployees, RequestService.display/reservedForOther, NotificationService.findById (all exercised live in the audit).
Active
(none) — all phases complete. Push to https://git.328300.xyz/OOP-G1/LOCARIS attempted if network allows.
Blocked
(none)
Next Move
Review docs/TEST_REPORT.md and docs/screenshots/ before the defense; run the live TUI (mvn exec:java -Dexec.mainClass=com.locaris.Main) for real screenshots if needed.
Relevant Files
LOCARIS_IMPLEMENTATION_PLAN.md: resumable plan and status tracker (all boxes ticked).
src/main/java/com/locaris/services/ArchiveService.java: archive/restore plus 6-month candidates and batch approval.
src/main/java/com/locaris/services/BarcodeService.java: Code 128 encoding and label export.
src/main/java/com/locaris/services/RequestService.java: request queue and reservation hold engine.
src/main/java/com/locaris/services/PolicyService.java: policies including archiveInactiveMonths.
src/main/java/com/locaris/services/ShelfService.java: shelf capacity classification (CROWDED).
src/main/java/com/locaris/services/DashboardService.java: extended dashboard counts.
src/main/java/com/locaris/models/FolderRecord.java: slotLabel field with legacy constructor.
src/main/java/com/locaris/tui/LocarisTui.java: TUI controller, Alt+A candidates overlay, dashboard cards.
src/test/java/com/locaris/acceptance/ArchivePolicyAcceptanceTest.java: Phase 6 tests (5).
src/test/java/com/locaris/acceptance/ShelfCapacityAcceptanceTest.java: Phase 7 tests (7).
src/test/java/com/locaris/tui/LocarisTuiSmokeTest.java: TUI smoke tests (9) including candidates space-select + layouts.
docs/TEST_REPORT.md: verification results and acceptance mapping.
docs/screenshots/: 120x34 text captures for the defense.
src/main/java/com/locaris/core/LocarisApplication.java: service wiring (shared Clock, PolicyService into ArchiveService/DashboardService).
Important Context
Build command: & "C:\Program Files\apache-maven-3.10.2\bin\mvn.cmd" -o clean verify (offline) or without -o when network is available.
Current test count: 66 tests, 0 failures.
An unrelated untracked file division.py sits in the repo root; it is not part of LOCARIS and was excluded from commits.
Backup count in shutdownBackupIncludesRecordsAuditAndConfiguration is 10 (7 record JSONs, audit.jsonl, 2 config JSONs).
