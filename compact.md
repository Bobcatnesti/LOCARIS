Objective
Complete the full LOCARIS plan from the paper and teacher feedback, through all phases (Phases 0–9), with tests and a resumable checklist. Phases 0–4 are done, Phase 5 is implemented and tested, and remaining phases are 6 through 9.
Requirements
All paper features and teacher feedback are must-have; nothing gets cut.
Single Mode only; future Centralized/Decentralized may differ only in storage/communication with no TUI changes.
UI work must follow TUI4J/Bubble Tea/Bubbles/Lip Gloss upstream references.
Plan checklist: tick [x] only after code compiles and tests pass.
User must be able to resume by checking C:\Users\ascen\.opencode\plan\LOCARIS_IMPLEMENTATION_PLAN.md; remind user after each sector.
Menu shortcut keys must remain 0-9 only; no 11th menu item.
Decisions
Request queue uses FolderRequest with priority (Emergency, Urgent, Routine) then FIFO ordering; Alt+Q overlay in TUI.
Direct checkout auto-closes matching open request; return triggers reserve-on-return hold (default 24 hours).
Records Officer or Admin emergency hold release audits with HOLD_OVERRIDE and requires a reason.
Barcode generation uses pure-Java Code 128 (code set B) with PNG label export to <data>/labels/ and scanner input normalization.
Label printing triggered via b on Find folder and Archive screens in TUI.
Work State
Completed
Phase 0/1: Identity, roles, doctor verification, admin employee management, authorization, legacy migration/backups.
Phase 2: PolicyService with config/policies.json, defaults, fallback repair, audit, and Alt+P form.
Phase 3: Missing lifecycle (3-day confirmation, 7-day missing), claims with reconfirmation, in-app notifications/reminders (Alt+I), and missing dashboard (Alt+M).
Verified login for all demo accounts (admin, doctor, reception, records, nurse1, clerk1) against seeded data.
Phase 4: FolderRequest, RequestPriority, RequestStatus, requests.json, RequestService, circulation hooks, Alt+Q TUI queue overlay, QueueReservationAcceptanceTest (9 tests).
Phase 5: BarcodeService (Code 128 set B, scanner normalization, PNG export), BarcodeAcceptanceTest (7 tests), b key export in TUI, integrated in LocarisApplication.
mvn clean verify passes with 51 tests, 0 failures.
Active
Updating plan checklist for Phase 5, then implementing Phase 6 (archive schedule: 6-month inactivity candidates, Records Officer batch approval, excluding active/borrowed/missing/reserved).
Blocked
(none)
Next Move
Mark Phase 5 items [x] in C:\Users\ascen\.opencode\plan\LOCARIS_IMPLEMENTATION_PLAN.md.
Implement Phase 6: archive candidate calculation in ArchiveService (6-month rule from PolicyService), candidate list, Records Officer batch approval, excluding borrowed/missing/reserved folders.
Add ArchivePolicyAcceptanceTest for Phase 6.
Add Archive Candidates screen / action to TUI and test it.
Proceed to Phase 7 (Shelf capacity reclassification: 0-49 Available, 50-59 Crowded, 60 Full, 61+ Over capacity; slotLabel; dashboard cards).
Proceed to Phase 8 and Phase 9 (full verification, docs, final report).
Relevant Files
C:\Users\ascen\.opencode\plan\LOCARIS_IMPLEMENTATION_PLAN.md: resumable plan and status tracker.
src/main/java/com/locaris/services/ArchiveService.java: archive/restore logic to extend with 6-month candidates and batch approval.
src/main/java/com/locaris/services/BarcodeService.java: Code 128 encoding and label export.
src/test/java/com/locaris/acceptance/BarcodeAcceptanceTest.java: Phase 5 acceptance tests (7 tests).
src/main/java/com/locaris/services/RequestService.java: request queue and reservation hold engine.
src/test/java/com/locaris/acceptance/QueueReservationAcceptanceTest.java: Phase 4 acceptance tests (9 tests).
src/main/java/com/locaris/services/PolicyService.java: policies including archiveInactiveMonths.
src/main/java/com/locaris/services/ShelfService.java: shelf capacity logic for Phase 7.
src/main/java/com/locaris/tui/LocarisTui.java: TUI controller and views.
src/test/java/com/locaris/tui/LocarisTuiSmokeTest.java: smoke tests for TUI views and shortcuts.
src/main/java/com/locaris/core/LocarisApplication.java: service wiring and lifecycle scheduler.
Important Context
Build command: & "C:\Program Files\apache-maven-3.10.2\bin\mvn.cmd" -q clean verify.
Current test count: 51 tests, 0 failures.
Changes are uncommitted in git; do not discard modified files.
Backup count in shutdownBackupIncludesRecordsAuditAndConfiguration is now 10 (7 record JSONs, audit.jsonl, 2 config JSONs).