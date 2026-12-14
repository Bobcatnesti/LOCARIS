# LOCARIS Test Guide — what every test proves

This guide explains the automated test suite: how to run it, how it's built,
and what each test checks. For the latest pass/fail numbers see
[TEST_REPORT.md](TEST_REPORT.md); for day-to-day operation see the
[User Guide](USER_GUIDE.md). The workbook checklist lives in
[`LOCARIS_IMPLEMENTATION_PLAN.md`](../LOCARIS_IMPLEMENTATION_PLAN.md) — a box
there is only ticked after the relevant tests pass.

## How to run

```powershell
# Everything (compile + all tests + packaged shaded jar):
mvn clean verify

# Just the tests:
mvn test

# One suite, or one test method:
mvn "-Dtest=QueueReservationAcceptanceTest" test
mvn "-Dtest=LocarisTuiSmokeTest#loginFieldsNavigateWithArrowKeys" test
```

Requirements: Java 21+. The first online build downloads plugins/dependencies
from Maven Central; afterwards `mvn -o ...` (offline) works from the local
cache. Tests never touch your real `data/` directory — every suite runs in a
JUnit `@TempDir` that is deleted afterwards.

## How the tests are built

Most suites are **acceptance tests**: they assemble the real services
(`EmployeeService`, `ArchiveService`, `RequestService`, …) over a real
`Storage` rooted in a temporary directory, seed fully-formed data (admin,
doctor, receptionist, records officer, shelves, patients, folders), then call
the same public service methods the TUI calls and assert on stored state,
returned objects, audit events (`events/audit.jsonl`), and transaction logs.

Shared infrastructure:

- **`TestWorld`** (`src/test/java/com/locaris/acceptance/TestWorld.java`) —
  owns the temp data dir, `Storage`, `AuthenticationService`, clock-bound
  `EmployeeService`, and a `bootstrapAdmin()` helper.
- **`MutableClock`** — a `java.time.Clock` tests can advance by days/hours,
  making 3-day/7-day missing transitions, claim expiry, 24-hour reservation
  holds, and 6-month archive boundaries deterministic without sleeping.
- **TUI smoke tests** drive `LocarisTui` with synthetic `WindowSizeMessage`
  and `KeyPressMessage` events and assert on the rendered `view()` string —
  no real terminal needed. Style assertions compare ANSI opening codes
  (`TuiStyles.openingCode(...)`) when colours are emitted.

186 tests total across 21 suites:

| Suite | Tests | Area |
|---|---:|---|
| `IdentityRoleAcceptanceTest` | 16 | Accounts, hospital IDs, doctor verification, pending registration, recovery |
| `PolicyServiceAcceptanceTest` | 8 | `config/policies.json` |
| `MissingLifecycleAcceptanceTest` | 12 | Overdue → awaiting → missing, claims, reminders |
| `QueueReservationAcceptanceTest` | 16 | Request queue + reservation holds, expired/unavailable/legacy-terminal refresh |
| `BarcodeAcceptanceTest` | 7 | Code 128 labels + scanner input |
| `ArchivePolicyAcceptanceTest` | 6 | 6-month archive schedule + batch approval, rename guard |
| `ShelfCapacityAcceptanceTest` | 8 | Shelf classification, slots, dashboard |
| `ServiceAuthorizationAcceptanceTest` | 3 | Role matrix enforced in services |
| `RoleScopedAccessAcceptanceTest` | 4 | Capability table, policy field groups, clinical own-scope, scoped reads |
| `LegacyRecordCompatibilityTest` | 2 | Old JSON shapes still load, missing timestamps |
| `DemoDataSeederAcceptanceTest` | 2 | Demo dataset + every demo login, reseed-after-return |
| `SingleModePersistenceTest` | 15 | Storage, hashing/legacy hashes, corruption/backup incl. torn UTF-8 audit tails, ward transfer, null-element tolerance |
| `LocarisTuiSmokeTest` | 30 | TUI model: rendering, keys, forms, overlays, scanned-number search, per-role workspaces |
| `ShutdownRaceGuardTest` | 5 | tui4j shutdown-race suppression |
| `SingleInstanceLockTest` | 2 | One running instance per data directory |
| `CentralizedStoreTest` | 11 | Centralized client/server socket store loopback |
| `CentralizedFailoverTest` | 10 | Automatic failover: candidate fallback, epoch fencing, standby promotion, replica rejoin |
| `SharedInstanceTest` | 6 | Concurrent instances: owner/attached sharing one store, attached surviving owner restart, same-JVM lock probe |
| `JGitDecentralizedTest` | 6 | Decentralized JGit sync: two-node bare-remote exchange + conflict surfacing, local-only commit |
| `JGitRemoteTransportTest` | 2 | Real remotes: embedded SSH server (public-key auth, upload/receive-pack) + HTTPS server (TLS, Basic auth, git http-backend) clone/push, wrong-key/wrong-password refused |
| `ConfigDataModeTest` | 15 | `LOCARIS_DATA_MODE` (production vs demo) + mode/data-dir/debug/port env parsing, sync/centralized env parsing, ModeStores single composition |

## Suite-by-suite: what each test proves

### Identity and roles — `IdentityRoleAcceptanceTest` (16)

1. `adminCreatesVerifiedDoctorWithHospitalIdAndSchedule` — admin-created doctor is stored verified with hospital ID + required schedule.
2. `duplicateHospitalIdIsRejectedCaseInsensitively` — hospital IDs are unique even across letter case.
3. `doctorScheduleIsRequiredButOptionalForOtherRoles` — blank schedule rejected for doctors, accepted for others.
4. `invalidRoleIsRejected` — unknown roles are refused at creation.
5. `nonAdminCannotCreateOrEditEmployees` — non-admins cannot manage accounts (service-level `SecurityException`).
6. `unverifiedClinicalAccountIsBlockedUntilAdminVerifiesIt` — unverified doctor cannot borrow/check out until admin verification.
7. `inactiveAccountCannotBorrow` — deactivated accounts cannot check folders out.
8. `legacyEmployeeRecordLoadsWithSafeDefaults` — an old employee JSON record (no hospital ID/verification fields) loads with defaults.
9. `selfRegistrationCannotClaimPrivilegedOrUnknownRoles` — public self-registration as Administrator/Records Officer is rejected (`SecurityException`), garbage roles are rejected (`IllegalArgumentException`), and no account is created.
10. `demotedOrDeactivatedAdminSnapshotLosesManagementRights` — a stale login-time admin snapshot whose stored account was demoted to Clerk or deactivated can no longer create employees (actor is re-read from storage).
11. `bootstrapCreatesAdminWhenFirstRecordIsNotAdmin` — with only a legacy clerk record present, `ensureBootstrapAdmin` creates a real administrator instead of returning the clerk.
12. `bootstrapFailsClearlyWhenAdminUsernameTakenByNonAdmin` - if a non-admin account already owns the bootstrap username, startup fails with a clear `IllegalStateException` naming the remedy instead of a duplicate-username error.
13. `lastAdminCannotBeDemotedOrDeactivated` — demoting the sole active administrator (even to Clerk while staying active) is refused; with a second active admin, demotion is allowed.
14. `selfRegisteredAccountCannotSignInUntilAdminActivatesIt` — a Ctrl+R self-registered account persists inactive and cannot sign in even with the correct password; admin activation (Employees flow) enables sign-in, and a wrong password still fails.
15. `recoveryRunsDummyVerifyForUnknownAndInactiveAccounts` — recovery for an unknown username and for an inactive account each run exactly one PBKDF2 verify against a dummy hash (no timing oracle), return the same generic error, and never recover the inactive account even with the correct code; an active account with a wrong code verifies against its real hash, and failed attempts do not change the password.
16. `auditAppendFailureIsLoggedAndDoesNotFailRegistration` — when the audit append fails, registration still persists the (inactive) account and the loss is logged (`Failed to append audit event for ACCOUNT_REGISTERED ...`) instead of failing the registration or being swallowed.

### Policies — `PolicyServiceAcceptanceTest` (8)

1. `emptyPolicyFileIsRecreatedWithDocumentedDefaults` — empty `policies.json` is repaired to 3/7/7/6/24/24/50/60.
2. `invalidOrPartialPolicyFileIsRepairedInsteadOfBlockingStartup` — corrupt/partial values fall back per-field instead of crashing.
3. `adminAndRecordsOfficerCanUpdateAndEveryChangeIsAudited` — edits persist and each changed value writes a `POLICY_UPDATED` audit event (actor, old, new).
4. `clerkCannotChangePoliciesAndInvalidValuesAreRejected` — role restriction + validation (e.g. missing-after must exceed awaiting days).
5. `demotedOfficerSnapshotCanNoLongerUpdatePolicies` — a stale Records Officer snapshot whose stored account was demoted to Clerk can no longer update policies (actor re-read from storage).
6. `rangeInvalidValueFallsBackPerFieldInsteadOfResettingAll` — a range-invalid value (`loanDays=0`) falls back to its own default while other customs survive; a cross-field conflict (`missingAfterDays <= awaiting`) falls back only that pair.
7. `loadOrDefaultsLogsFailureAndReturnsDefaults` — with the policies file unreadable/unwritable, `loadOrDefaults()` logs the failure (including the write error) and returns the documented defaults so render paths still work.

8. `unstampedStoreNeverServesStalePolicyCache` — a delegating store whose `pathStamp` is null (remote-like) always re-reads policies instead of serving the cache forever after another client's edit.

### Missing lifecycle — `MissingLifecycleAcceptanceTest` (12)

1. `threeDaysOverdueAwaitsConfirmationAndSevenDaysBecomesMissing` — at 3 days overdue the derived stage is awaiting-confirmation; at 7 days with no valid claim the folder becomes `MISSING` with `missingSince` set.
2. `validClaimKeepsFolderFromGoingMissingAndReconfirmExtendsIt` — a "still have it" claim blocks the missing transition and re-confirmation extends validity.
3. `stillHaveItRecordsClaimantRecorderAndTimestampForSevenDays` — claim stores claimant employee ID, recorder, and policy-based expiry; after expiry the folder can go missing.
4. `receptionCanMarkMissingFolderFoundAndDoctorCannot` — reception/records/admin mark-found works and returns the folder to the shelf; a doctor is denied.
5. `reminderIsInAppOncePerDayAndUnreadInRecipientInbox` — one reminder per folder per policy cooldown window (second attempt inside the window rejected), recipient sees it unread in the inbox.
6. `selfServiceClaimAndReminderPermissionsAreEnforced` — holders can claim their own folder; others cannot claim/remind on their behalf without a staff role.
7. `manualMissingAndFoundWorkflowRecordsAuditAndDashboardReminder` — manual missing + found recovery are transactional/audited and surface on the missing dashboard data.
8. `deactivatedRecipientSnapshotCannotMarkNotificationsRead` — a login-time recipient snapshot deactivated mid-session can no longer mark notifications read/all-read (`SecurityException`, actor re-read from storage); the notification stays unread.
9. `refreshAppliesLifecycleAndReturnsViews` — `refresh()` both persists the lifecycle transition (7-day overdue borrowed folder becomes `MISSING`) and returns the corresponding missing views.
10. `archiveAndRestoreEventsRecordLogEntries` — `archiveEvent`/`restoreEvent` record `ARCHIVE`/`RESTORE` log entries for the folder; a non-archive-manager is denied.
11. `claimViewRereadFailureIsLoggedAndClaimStillPersists` — if `claim()`'s view re-read fails, the failure is logged, a locally built valid-claim view is returned, and the claim itself stays persisted.

12. `doctorCanClaimOwnFolderBorrowedByEmployeeIdForm` — a folder borrowed under the doctor's employee ID (not display name) can be self-claimed, and ID-form borrowers resolve for reminders.

### Request queue and reservations — `QueueReservationAcceptanceTest` (16)

1. `queueOrdersByPriorityThenOldestAndRejectsDuplicates` — Emergency → Urgent → Routine, oldest first; duplicate active request for same folder+requester rejected.
2. `reserveOnReturnHoldBlocksOthersAndSeparatesFifoQueue` — reserve-when-returned creates a hold on return; non-holders are blocked from checkout; next request stays queued.
3. `expiredHoldPromotesTheNextRequest` — after the hold window (policy hours) the hold expires and the next request is promoted to reserved.
4. `recordsOfficerReleasesHoldWithReasonWhileOthersAreDenied` — clerk denied, blank reason rejected, records-officer release with reason succeeds, audited as `HOLD_OVERRIDE`, next request promoted.
5. `fulfillmentChecksOutToRequesterAndRecordsRunner` — fulfilling performs the checkout to the requester with borrower + runner in the transaction log.
6. `directCheckoutAutoClosesMatchingRequest` — plain checkout closes a matching open request as fulfilled.
7. `borrowedMissingAndArchivedFoldersCannotBeFulfilled` — fulfillment blocked with reasons; missing/archived requests show `UNAVAILABLE`.
8. `onlyReceptionOrAdminMayRequestForAnotherEmployee` — on-behalf requests restricted; requester resolvable by username as well as ID.
9. `queuePersistsAcrossServiceInstances` — requests survive reopening storage; creation is audited.
10. `reservedCheckoutAcceptsRequesterUsername` - the hold holder can check out typing their username (not only display name/employee ID), and the request is fulfilled.
11. `cancellingReservedHoldPromotesNextRequest` — the holder cancelling their own reserved hold cancels it and immediately promotes the next queued reserve request into the hold.
12. `unknownRoleCannotEnqueueButUnverifiedClinicianCan` — a hand-edited account with an unrecognized role cannot enqueue a request (`SecurityException`; on-behalf creation reports "recognized role"), while an unverified clinician can enqueue (verification gates custody at fulfillment, not enqueueing).
13. `failedNotificationIsLoggedAndDoesNotUndoRequestCreation` — when sending the `REQUEST_READY` notification fails (corrupt notifications store), the failure is logged and request creation still succeeds with the request active.
14. `expiredHoldCannotBeFulfilledWithoutRefresh` — fulfilling a request whose 24h hold has expired (25h later, stored state still stale `RESERVED` with no explicit refresh) is rejected; `fulfill` refreshes first, expires the stale hold, promotes the next request, and that promoted request can then be fulfilled.
15. `unavailableClearsReservationAndPromotesNextRequest` — when `refresh()` marks a hold holder `UNAVAILABLE` (deactivated account), the folder reservation is cleared/promoted immediately — the next queued reserve request takes the hold (or the reservation is cleared outright when there is no successor) instead of stalling until `reservedUntil`; the promoted request can be fulfilled.
16. `legacyTerminalHolderDoesNotStallQueue` — legacy persisted state where the hold-holder request is already terminal (`UNAVAILABLE`) in storage but the folder still points at it within its `reservedUntil` window self-heals on `refresh()`: the next request is promoted to the hold immediately instead of stalling until expiry, no expiring-hold notification goes to the terminal holder, and the promoted request can be fulfilled.

### Barcodes — `BarcodeAcceptanceTest` (7)

1. `code128BHasStartDataChecksumAndStop` — known vector: `123456` encodes to start-B, data symbols, checksum 16, stop.
2. `everyPatternUsesValidCode128ElementWidths` — all 107 Code 128 patterns have legal element widths totalling 11 modules (stop = 7 elements).
3. `encodesTheExactFolderNumber` — encoder output matches an independent checksum computation for a real folder number.
4. `rejectsCharactersOutsideCodeSetB` — non-ASCII/empty input rejected.
5. `scannerInputActsLikeTypedTextAndResolvesFolder` — whitespace/CR/LF stripped, upper-cased; known numbers resolve, unknown ones don't.
6. `labelPngContainsFolderNumberAndShelf` — exported PNG exists, is readable, and is sized for folder number + shelf text.
7. `archivedFolderStillExportsALabel` — labels also work for archived folders (prints the folder number, not patient data).

### Archive schedule — `ArchivePolicyAcceptanceTest` (6)

1. `sixMonthBoundaryIsInclusiveAndRecentFoldersAreExcluded` — exactly 6 inactive months qualifies; one day less does not.
2. `borrowedMissingReservedAndArchivedFoldersAreNeverCandidates` — none of those states ever appear as candidates, even when long-inactive.
3. `recordsOfficerBatchApprovalArchivesSelectedCandidatesAndAudits` — clerk denied; records officer archives the batch, each audited (`ARCHIVE_APPROVED` with actor), restore still works afterwards.
4. `inactivityWindowComesFromPolicyConfiguration` — shortening `archiveInactiveMonths` to 3 immediately changes eligibility.
5. `approvalSkipsFoldersThatBecameIneligible` — a folder borrowed after the candidate list was drawn is skipped, not force-archived.
6. `renamingFolderWithActiveRequestsIsRejected` — renaming a folder that has active requests is rejected (error names the old number and the active requests) and leaves the stored folder number unchanged; renaming a folder with no active requests still works.

### Shelves and dashboard — `ShelfCapacityAcceptanceTest` (8)

1. `classificationBoundariesAre49Available50To59Crowded60Full61Over` — 0–49 Available, 50–59 **Cramped**, 60 Full, 61+ Over capacity.
2. `crowdedOrFullShelvesNeverBlockCheckout` — checkout from cramped, full, and over-capacity shelves succeeds, and folder creation on an over-capacity shelf also succeeds (classification is a warning only).
3. `occupancyCountsOnShelfAndReservedButExcludesBorrowedMissingArchived` — occupancy = on-shelf + live reservations only.
4. `optionalSlotLabelIsStoredAndShownInLocation` — `slotLabel` persists and appears in `CirculationService.location(...)`.
5. `dashboardCountsAwaitingReservedMissingAndArchiveCandidates` — extended `DashboardStats` counts each state correctly.
6. `thresholdsRemainEditablePerShelf` — per-shelf cramped/full thresholds can be changed and reclassify immediately.
7. `dashboardStatisticsCompileWithTheExtendedRecord` — stats record exposes the new counters with sane zero-state values.

8. `shelfCodeCannotBeRenamedButThresholdsCanChange` — renaming a shelf code via the service is rejected (folders reference codes); threshold-only updates still work.

### Authorization matrix — `ServiceAuthorizationAcceptanceTest` (3)

1. `catalogChangesRequireAStaffRoleThatManagesFolders` — patients/shelves/folders mutations require a folder-manager role.
2. `verifiedDoctorCanCheckoutButUnverifiedClinicalAccountCannot` — checkout eligibility follows verification state.
3. `receptionistCanHandleMissingButNotArchive` — receptionist may work missing/reminders but may not archive.

### Role capabilities and scoped access — `RoleScopedAccessAcceptanceTest` (4)

1. `capabilityTableMatchesRolesPredicates` — `Capability.of` per role matches the §5.0 matrix (incl. Clerk-but-not-mark-found, unverified Doctor may queue but not borrow, inactive holds no checkout).
2. `policyFieldGroupsDefaultToSecurityOnlyForUnknownKeys` — all nine current policy fields are operational; unknown keys default to security (Admin-only mechanism, D8).
3. `clinicalOwnScopeIsEnforcedInCirculation` — Doctor/Nurse actors may check out only to themselves and return/transfer only their own borrows; admin on-behalf checkout still works (D9).
4. `scopedReadsLimitClinicalRolesToOwnRows` — `statsFor`/`queueFor`/`viewsFor`/`logEntriesFor` return only the clinical user's own borrowed/overdue/awaiting counts, requests, missing views, and log entries, while queue workers/admins see full sets (D10).

### Legacy compatibility — `LegacyRecordCompatibilityTest` (2)

1. `previousRecordShapeLoadsAndGetsBackedUpBeforeUse` — pre-existing JSON (old folder/shelf/patient/transaction/notification/request shapes) loads with safe defaults, and storage snapshots a backup (with verified contents) before first use. The old employee shape is covered in the Identity suite.
2. `nullTimestampsLoadAsEpochAndQueueOrderingDoesNotThrow` — log entries/requests predating the timestamp fields (legacy `transactions.json` migrates into `logs.json` on startup) load with `Instant.EPOCH` (stray JSON `null` elements filtered) so queue ordering sorts them oldest-first instead of throwing; genuinely optional timestamps (`reservedUntil`, `fulfilledAt`) stay null.

### Demo dataset — `DemoDataSeederAcceptanceTest` (2)

1. `everyDemoAccountCanSignInAndDatasetStaysIdempotent` — seeding produces 78 employees / 12 shelves / 100 folders / 100 patients / 6 seeded requests, **every** demo account signs in with its documented password (`admin123`, `doctor123`, `reception123`, `records123`, `clerk123`, `nurse123`, and `demo1234` for the rest), and reseeding adds nothing.
2. `userReturnedOrRestoredDemoFoldersStayOnShelfWhenSeederReruns` — after a user returns a seeded borrowed demo folder and restores a seeded archived one, reseeding leaves both on the shelf (non-archived) and appends no new `CHECKOUT`/`ARCHIVE` transaction for either.

### Persistence — `SingleModePersistenceTest` (15)

1. `createsAndReadsLocalRecordsAfterReopeningStorage` — records written by one storage instance read back identically after reopen.
2. `checkoutReturnAndOverdueStateAreRecorded` — checkout/return log entries and overdue derivation persist.
3. `authenticationHashesPasswordsAndSupportsRecovery` — passwords are PBKDF2-hashed (never stored in plain text), wrong passwords fail, recovery-code reset works.
4. `emptyRecordFileFailsClearlyInsteadOfLookingLikeAnEmptyStore` — a zero-byte JSON record fails loudly instead of masquerading as an empty database.
5. `shutdownBackupIncludesRecordsAuditAndConfiguration` — shutdown backup copies the 7 record JSONs + audit log + both config files (10 data files) plus a `.complete` snapshot marker.
6. `circulationUsesInjectedClock` — with a fixed clock, checkout's last-activity date, default due date (policy `loanDays`, +10 here), and transaction timestamp all come from the injected clock/policy.
7. `unknownJsonFieldsAreIgnoredOnRead` — an extra unknown field in `patients.json` no longer crashes reads; known fields load normally.
8. `readListFiltersJsonNullElementsInArrayAndKeyedObjectShapes` — JSON `null` elements are filtered on read in both the array shape and the legacy keyed-object shape, so services never receive null records; real records load normally.
9. `transferRecordsWardRunnerAndPreservesBorrowerLoan` — a ward transfer on a borrowed folder records a `TRANSFER` transaction and audit event with the stored from-ward, destination ward, new runner, and a "Ward transfer: A -> B" note, while preserving borrower, `BORROWED` status, and due date; a blank runner (and blank from-ward) preserves the current runner/stored department.
10. `transferRejectsOnShelfFolderBlankDestinationAndMismatchedFromWard` — transfer is rejected for an on-shelf folder ("not checked out"), for a blank/null destination ward, and when the supplied from-ward mismatches the stored department (the error names both wards); rejected transfers leave the folder unchanged and record no `TRANSFER` transaction or audit event.
11. `corruptRecordFileFailsInitializeWithoutCreatingBackupSnapshot` — with a good snapshot already present, corrupting `patients.json` makes a fresh `Storage.initialize()` fail with an "invalid JSON" restore instruction and creates no new backup snapshot.
12. `readEventsToleratesTornLastLineButRejectsCorruptMiddleLine` — a torn final audit line (truncated last append) is tolerated and prior events survive, while a malformed middle line is rejected with an error naming its line number.
13. `legacy120kIterationHashStillVerifies` — a pre-upgrade PBKDF2 hash stored at 120,000 iterations still verifies (iteration count is read from the stored hash), and a wrong password is rejected.
14. `byteTornUtf8TailIsToleratedLikeTornLastLine` — a crash-torn final audit append that splits a multi-byte UTF-8 character (lone `0xC3` lead byte) is tolerated like other torn last lines under lenient decoding: the valid preceding events survive instead of the read failing on malformed input.

15. `appendAfterTornTailPreservesLaterEvents` — appends after a torn (unterminated) audit tail are preserved: the incomplete fragment is truncated and later events remain readable instead of merging into/losing behind the fragment.

### TUI smoke tests — `LocarisTuiSmokeTest` (30)

These drive the real `LocarisTui` model with window-size and key events:

1. `rendersReferenceInspiredAuthenticationShell` — sign-in screen fills 100×30 exactly (frame width and height), shows LOCARIS/SIGN IN hints.
2. `spuriousStartupCursorReplyRIsIgnored` — a lone `R` as the very first key event (the leaked cursor-position reply, see TEST_REPORT) is swallowed; a second, genuine `R` still types.
3. `loginFieldsNavigateWithArrowKeys` — ↓ moves username→password, ↑ moves back, ↓ past the last field wraps to the first (like Tab).
4. `signsInAndOpensFindScreenThroughModelUpdates` — keyboard sign-in lands on FIND FOLDER at exactly 100×30; navigation, checkout-form typing, shelf selection, patient-form rollback on a bad shelf, and delete-confirmation (y/n) all flow through model updates.
5. `adminCreatesAndVerifiesDoctorFromEmployeesScreen` — menu `0` Employees: admin creates a doctor by typing the full form; account is saved verified.
6. `enteredTextStaysReadableAfterTabAndFieldChange` — after Tab (login) and after ↓ (employee form), previously entered text stays in the normal foreground instead of fading to placeholder gray.
7. `employeeFormFieldLosesHighlightWhenReturningToMenu` — the focused field's accent highlight clears when ↑ returns to the menu, and returns when ↓ re-enters the form.
8. `adminEditsOperationalPoliciesFromKeyboardShortcut` — `Alt+P` opens the policy form; editing and submitting persists the new value.
9. `missingDashboardAndInboxOpenFromShortcuts` — `Alt+M` shows awaiting/missing tabs; `Alt+I` opens the inbox.
10. `requestQueueOpensFromQShortcutAndShowsRequestForm` — `b` exports a label PNG for the selected folder; `q` opens the queue; `n` opens the new-request form.
11. `archiveCandidatesScreenApprovesSelectedFolder` — `Alt+A` lists an inactive folder; `a` approves/archives it with a success notice, and the ARCHIVE transaction logs FROM the shelf it came from.
12. `archiveCandidatesSpaceSelectsThenApprovesSelectedAndAll` — real Space (`KeySpace`) toggles `[x]` selection; `a` archives only the selected folder; `p` archives the rest.
13. `rendersAtSmallAndLargeReferenceLayouts` — at both 80×24 and 120×34 the view renders the shell with no line wider than the terminal.
14. `findFolderRowHighlightFollowsTableFocus` — the folder row is highlighted only while the table itself has focus (not at the menu, not while the search box has focus); ↑ back to the menu clears it. (Verified with forced ANSI colour; assertions are conditional where no colour profile is emitted.)
15. `contentPanelStretchesToFooterWithoutFillerGap` — at 120×40 the view fills the height exactly with the content panel stretched to the footer (one blank separator line), instead of filler blank rows between panels.
16. `tableGrowsIntoLeftoverSpaceOnTallTerminal` — with 30 folders at 120×40 the table grows into the leftover rows (more folder rows visible) instead of leaving blank space inside the panel; total height stays exact.
17. `footerHintsColorShortcutKeysAccent` — every shortcut in the footer (↑↓, ←→, 1-9/0, Alt+N…Alt+A, q, Alt+Q) renders in the accent key color with descriptions in dim help color. (The footer text is single-spaced, so groups are colorized explicitly; verified with forced ANSI colour.)
18. `requestQueueOpensFromMenuDigit5` — menu item 5 opens the Request Queue screen (replacing the former Overdue screen) and `n` opens the new-request form there; the `q` overlay path is covered by test 10.
19. `altQLogsOutToLoginInsteadOfQuitting` — after sign-in, `Alt+Q` returns to the sign-in screen (from the menu and from an overlay); signing back in works. Exiting the program is `Esc` at sign-in or Ctrl+C.
20. `focusedInputCursorBlinks` — the focused input's library block cursor blinks: driving the blink loop (initial blink message → execute returned command → feed tick back, unwrapping batches like the Program runtime) toggles the reverse-video cursor off and on, the loop sustains itself via commands returned through `LocarisTui.update()` forwarding, and moving focus (Tab) restarts the loop for the newly focused field. No literal pipe is drawn.
21. `requestQueueScreenRefreshesHoldsOnEntry` — with a 24h hold expired in storage (mutable clock advanced, no refresh yet), hovering menu item 5 (Right arrows) does not refresh, but entering the screen (Down, or digit 5 directly) refreshes first: the expired hold disappears instead of showing stale RESERVED.
22. `altQLogoutClearsFindSearch` — typing a Find query, logging out with `Alt+Q`, and signing back in shows the empty search placeholder again, not the previous user's query.
23. `altShortcutGuardsFormsAndPrompts` — an Alt shortcut with a dirty form prompts `Discard form changes?` (`n` keeps edits, `y` discards and continues — for `Alt+Q`, logs out); during a delete confirmation an Alt shortcut cancels the prompt and continues to its target instead of being swallowed.
24. `nonAdminCannotOpenEmployeeForm` — as a Clerk, Employees is absent from the workspace entirely (digit `0` is a no-op on Find) and Enter does not open the edit/verify form.
25. `patientEditFailureLeavesPatientRecordUnchanged` — editing a patient name together with a duplicate folder number fails on the folder change first, leaving the stored patient record untouched.
26. `gatedAltShortcutsAreSwallowedWithoutDiscardPrompt` — a Doctor's dirty checkout form ignores Alt+N/Alt+P entirely (no discard prompt, form kept, shortcuts are not registered for the role); allowed Alt+I still prompts and lands on the inbox after confirming.
27. `patientEditWithFutureDobLeavesPatientAndFolderUnchanged` — editing a patient with a future date of birth (and a new folder number) is rejected up front: the stored patient name/DOB and folder number are all unchanged, so no partial folder-only update is applied or audited.
28. `findViewFindsScannedFolderNumber` — the Find view renders at 120×34 and 80×24 with no line wider than the terminal at either size; a scanned-style query (`f- 1`, lowercase with an internal space) is scan-normalized to find `F-1` and filter out `F-2`.
29. `roleWorkspacesHideForbiddenScreensShortcutsAndCards` — signing in as Doctor, Clerk, then Administrator shows each role's own menu (Doctor: 1–6 incl. Logs at 6, no Shelves/Patients/Employees; Clerk: no Archive/Employees/Policies), dashboard cards (Doctor: MY BORROWED/RESERVED FOR ME, no totals/archive-ready), footer shortcuts, and Find hints; forbidden digits/Alt keys are no-ops.
30. `syncScreenSlotAppearsOnlyForSyncCapableRoles` — with a fake sync provider installed, a Doctor sees no Sync item and Alt+Y is a no-op, while an Administrator gets `Y Sync status`, Alt+Y opens the status screen (remote/last-result/conflict), and `s` runs `syncNow()`.

### Shutdown race guard — `ShutdownRaceGuardTest` (5)

The guard in `LocarisApplication` suppresses only tui4j's late-resize
`RejectedExecutionException` from `CommandExecutor` during exit:

1. `recognizesTheShutdownRace` — direct rejection from `CommandExecutor` is recognised.
2. `recognizesTheRaceWhenWrapped` — wrapped as a cause, still recognised.
3. `rejectionFromElsewhereIsNotSuppressed` — a rejection from another pool is not swallowed.
4. `otherFailuresFromCommandExecutorAreNotSuppressed` — non-rejection errors from the same class still surface.
5. `nullIsNotSuppressed` — null input is handled safely.

### Decentralized JGit sync — `JGitDecentralizedTest` (5)

1. `twoNodesSyncThroughBareRemoteAndConflictIsSurfaced` — node A pushes employees to a bare `file://` remote, node B clones and sees them, B pushes a patient A then pulls, and concurrent same-line `employees.json` edits surface as a conflict (status flag + file in detail), never a silent overwrite.
2. `localOnlyModeCommitsWithoutRemote` — blank remote commits locally with a "(local only)" status and no transport.

3. `changedGitRemoteRepointsOriginOnSync` — a changed `LOCARIS_GIT_REMOTE` repoints origin (and creates the missing bare remote) instead of silently syncing to the stale URL.

4. `conflictQuarantineKeepsStoreReadableAndTheirsResolutionConverges` — after a forced merge conflict the losing node stays readable (ours in tree, theirs sidecarred under `backups/conflicts/`), resolving theirs + syncing converges both nodes.
5. `abortMergeRestoresPreMergeState` — aborting a merge clears MERGE_HEAD/sidecars and keeps the pre-merge content.

### Centralized socket store — `CentralizedStoreTest` (11)

1. `clientAndMasterShareOneAuthoritativeStoreOverSocket` — `RemoteRecordStore` write/read round-trips employees through a real loopback socket to the master's Storage (direct master-side read agrees), config JSON (`writeJson`/`readJson`) lands in the master's `config/policies.json`, audit events land in the master's audit stream, record stamps change after writes, and `syncNow()` ping refreshes the status snapshot.
2. `centralizedClientBackendIsTheCentralizedNodeItself` — a centralized-client `LocarisApplication` exposes a `Centralized` instance as its `NodeBackend` (mode `centralized`, store-only, sync provider pings the master).

3. `malformedWriteListDoesNotTruncateRecords` — a raw-socket non-array `writeList` body is rejected with `ok:false` and the existing records stay intact (audit regression).
4. `silentMasterTimesOutAndCloseDoesNotHang` — against an accept-and-never-reply stub, reads fail within the socket timeout and `close()` returns promptly instead of wedging behind the stuck read.
5. `requestLineCapRejectsOversizedLines` — the capped line reader returns normal lines and rejects oversized ones after draining.
6. `secondMasterOnSameDataDirIsRejectedAndCloseDropsClients` — a second master on the same data directory fails on the instance lock, and server close drops connected clients (their next op fails fast).

7. `clientReconnectsAfterMasterRestart` — after the master restarts on the same port, the same client's next read reconnects transparently and succeeds.
8. `unsupportedProtocolVersionIsRejected` — requests without `v:1` are rejected; `v:1` ping works.

9. `tokenAuthRejectsWrongTokenAndAcceptsRightToken` — a token-protected master rejects wrong/empty-token clients at handshake and accepts the right token.
10. `nonLoopbackMasterWithoutTokenIsRefused` — a non-loopback master without `LOCARIS_MASTER_TOKEN` refuses to start.

11. `tlsMasterServesTlsClientsAndRefusesPlaintextNonLoopback` — non-loopback plaintext masters refuse to start without TLS/ack; a keytool-generated TLS master rejects plaintext clients and serves TLS clients end to end.

### Config / environment parsing — `ConfigDataModeTest` (15)

1. `unsetOrBlankDefaultsToProduction` — null/empty/blank `LOCARIS_DATA_MODE` defaults to production.
2. `productionIsAcceptedCaseInsensitively` — "production" is accepted in any case, trimmed.
3. `demoIsAcceptedCaseInsensitively` — "demo" is accepted in any case, trimmed.
4. `unknownModeIsRejectedLoudly` — an unknown data mode is rejected with an error naming `LOCARIS_DATA_MODE` and the value.
5. `blankModeDefaultsToSingle` — null/empty/blank `LOCARIS_MODE` (trimmed, case-insensitive) defaults to `single`.
6. `trimmedDataDirTreatsBlankAsUnset` — a blank data-dir setting is treated as unset (null); surrounding whitespace is trimmed from real values.
7. `debugAcceptsTruthySpellings` — `true`/`TRUE`/`1`/`yes`/`on` (trimmed, case-insensitive) enable debug; null/empty/`false`/`0`/`no`/`off` do not.
8. `blankPortDefaultsTo6403AndIsTrimmed` — a blank port defaults to 6403, surrounding whitespace is trimmed, and a non-numeric port is rejected.
9. `syncAndCentralizedConfigParsing` — git remote trimmed/blank-empty, sync peers split+drop blanks, sync interval default 5 with Single-Mode fallback vs network-mode rejection, centralized role master/client validation.
10. `envInjectedConfigReadsSyncDefaultsAndMasterFallbacks` — env-map constructor: sync defaults, master host falls back to node IP, master port 6403, decentralized fields read through.
11. `invalidSyncIntervalInNetworkModeFailsConstruction` — decentralized mode with a bad interval fails at startup instead of silently defaulting.
12. `modeStoresSingleComposesLocalStorageWithoutSync` — Single composition returns the local Storage as both store and local storage with no sync provider/lifecycle; unknown modes are rejected.
13. `singleModeBackendIsTheSingleNodeItself` — `LocarisApplication.initialize` in Single mode exposes a `Single` instance as the `NodeBackend` (mode `single`, no sync provider).
14. `decentralizedModeBackendIsTheDecentralizedNodeItself` — Decentralized initialize exposes a `Decentralized` instance as the `NodeBackend` with a JGit sync provider and local storage.

13. `singleModeBackendIsTheSingleNodeItself` — Single-mode initialize exposes the `Single` node itself as the `NodeBackend` (mode `single`, no sync provider).
14. `decentralizedModeBackendIsTheDecentralizedNodeItself` — Decentralized initialize exposes a `Decentralized` instance carrying the JGit sync provider and local storage.
15. `shadedJarStripsDependencySignatureFiles` — `pom.xml` shade filters exclude `META-INF/*.SF`/`*.RSA` (regression: signed JGit jars made `java -jar` fail JarVerifier).

## Demo-data verification (manual procedure the tests mirror)

```powershell
$env:LOCARIS_DATA_DIR = "$env:TEMP\locaris-qa"
mvn compile exec:java "-Dexec.mainClass=com.locaris.core.DemoDataSeeder"
mvn exec:java "-Dexec.mainClass=com.locaris.Main"
```

Equivalently, set `LOCARIS_DATA_MODE=demo` (with `LOCARIS_DATA_DIR`
pointing at the target directory) and simply launching the app seeds the
same dataset during startup; production mode (the default) leaves the
database empty apart from the bootstrap admin (`ConfigDataModeTest` covers
the parsing, and live startup checks confirm both modes).

Expected: seeder reports 78 employees / 12 shelves / 100 folders (100 added
first time, 0 added on rerun). Sign in as `admin`/`admin123`,
`doctor`/`doctor123`, `reception`/`reception123`, `records`/`records123`,
`clerk`/`clerk123`, `nurse`/`nurse123`;
all other demo accounts use `demo1234`. Recovery code is `recover123`
(`LOCARIS1` for the bootstrap admin).

## What is *not* automated

- **Real-terminal rendering** (actual Windows Terminal/ConPTY behaviour,
  the cursor-position reply leak, resize repainting): covered at the model
  level (tests 2–3 above) plus the shaded jar must be launched by hand;
  screenshots in `docs/screenshots/` are rendered captures for the defense,
  not test output.
- **Printing** a label on a physical printer: the PNG export is tested;
  sending it to a specific printer is OS spooler behaviour.
- **Concurrent multi-instance access**: Single Mode is documented as a
  single running instance; there is no locking test.
- **Scheduled scans while the app sits open**: the daily lifecycle scheduler
  thread is smoke-covered indirectly through `applyLifecycle`/`refresh`
  calls in tests; the 24-hour timer itself is not waited out.

## Adding a test

- **Business rule?** Add it to the matching acceptance suite using
  `TestWorld` + `MutableClock` and `@TempDir`; assert on stored state and
  audit events, not on log output.
- **Key or screen behaviour?** Add a `LocarisTuiSmokeTest` case that sends
  synthetic key events and asserts on `view()`.
- Run the single suite, then `mvn clean verify`, and only then tick the
  plan checklist box in `LOCARIS_IMPLEMENTATION_PLAN.md`.
