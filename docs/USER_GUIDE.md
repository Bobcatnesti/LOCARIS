# LOCARIS Single Mode User Guide

LOCARIS stores records as local JSON files. The sample records described here are fictional; LOCARIS is an index for physical folders and is not an electronic medical record. Local JSON files are not encrypted at rest. Restrict access to the data directory and backups using your operating system; do not use demo data as real patient data.

## 1. Start LOCARIS

You need Java 21 or later and Maven. Open PowerShell in the LOCARIS project folder and run:

```powershell
java -version
mvn -version
mvn clean verify
mvn exec:java "-Dexec.mainClass=com.locaris.Main"
```

The first launch creates the local data folders and a starter account:

- Username: `admin`
- Password: `admin123`
- Recovery code: `LOCARIS1`

Sign in, then use **Ctrl+R** to create a personal account. A self-registered account stays inactive until an administrator activates it in the **0 Employees** screen, so it cannot be signed in with until then. Keep credentials and recovery codes private.

At the sign-in screen, **Ctrl+F** opens account recovery. Enter the account name, its recovery code, a new password, and a new recovery code. After creating a personal account, you can use this flow to replace the starter `admin` password and recovery code with private ones; the initial recovery code is `LOCARIS1` until it is rotated through this same recovery flow.

To use a different data directory in PowerShell, set it before launching:

```powershell
$env:LOCARIS_DATA_DIR = "C:\LOCARIS-data"
mvn exec:java "-Dexec.mainClass=com.locaris.Main"
```

By default the data directory is the `data` folder beside the project/jar LOCARIS was launched from, so double-clicking the packaged jar reuses that database instead of creating one in the working directory. An explicit relative `LOCARIS_DATA_DIR` is resolved against the working directory. The environment variable is read by the Java process; a `.env` file is not loaded automatically.

## 2. Keyboard basics

The screen has a highlighted **MENU** and a content panel.

| What you want to do | Keys |
| --- | --- |
| Move between menu items | Left / Right |
| Open the highlighted menu item | Down |
| Return from content to the menu | Up |
| Jump directly to a menu item | Its number, 1–9 and 0 |
| Open missing dashboard / inbox | Alt+M / Alt+I |
| Open the request queue | q |
| Open archive candidates | Alt+A |
| Move through a table | Up / Down; Up on the first row returns to MENU |
| Move between form fields | Up / Down; Enter also advances or submits |
| Cancel a form | Esc |
| Log out to sign-in | Alt+Q (after sign-in) |
| Quit | Esc (at sign-in) or Ctrl+C |

Left / Right inside a text box move the text cursor. Up / Down move between fields (including on the sign-in screen), and Tab can still cycle through form fields.

### What your role sees

The menu, dashboard cards, shortcuts, and hints are built for your role — screens you cannot use simply do not appear (there are no "access required" screens). Menu numbers are per-role: the Administrator layout below is `1` Find folder … `5` Request queue … `8` Logs, `9` Patients, `0` Employees; other roles are renumbered over their visible items only.

| Role | Workspace |
| --- | --- |
| Administrator | Everything: all ten menu items, employee accounts, archive candidates, all policies, hold release. |
| Records Officer | Records-room operations: patients/folders/shelves, archive + candidates, policies, missing dashboard, full queue incl. hold release. No employee accounts. |
| Clerk | Day-to-day records work: patients/folders/shelves, circulation, missing reminders/marks/claims (but not mark-found), queue work. No archive, policies, or employees. |
| Doctor / Nurse | Clinical workspace: Find folder, own Check out / Return / Ward transfer (verified accounts only; services enforce borrower = self), own Request queue, own Logs ("your activity") and dashboard counts, own inbox. No Patients/Shelves/Archive/Employees/Policies screens. Unverified clinical accounts can queue requests but cannot borrow until an administrator verifies the hospital ID. |
| Receptionist | Front desk: circulation and requests on behalf of others, queue work, full missing dashboard incl. reminders and mark-found. No Patients/Shelves/Archive/Policies/Employees screens. |

Logs are scoped the same way: Administrator/Records Officer see all entries, Clerk/Receptionist see all folder-activity entries, and Doctor/Nurse see only entries where they are the actor, borrower, or runner.

## 3. Recommended first setup

1. Open **6 Shelf capacity** and press `n` to add a shelf. Enter a shelf code such as `A-01`, then the cramped and full thresholds (defaults: 50 and 60). Administrators and Records Officers can change those defaults with **Alt+P**.
2. Repeat for any additional shelves.
3. Open **9 Patients**, or press **Alt+N** from any signed-in screen, to add a patient and their folder together.
4. Use **1 Find folder** to locate folders by folder number, patient name, shelf, holder, runner, ward, or status.

By default the program starts empty (production mode — only the bootstrap `admin` account exists; add real records manually). To generate the fictional dataset automatically on startup instead, set `LOCARIS_DATA_MODE=demo` in the environment before launching. For a quick UI walkthrough on demand, run the fictional-data seeder from the project directory:

```powershell
mvn compile exec:java "-Dexec.mainClass=com.locaris.core.DemoDataSeeder"
```

The seeder creates 78 demo accounts, 12 shelves, and 100 folders (each with its own fictional patient), plus seeded folder requests so the request queue has content on first launch. Sign in with `admin` / `admin123`, `doctor` / `doctor123`, `reception` / `reception123`, `records` / `records123`, `clerk` / `clerk123`, or `nurse` / `nurse123`; all other demo accounts use `demo1234`, and every demo account except the bootstrap `admin` uses recovery code `recover123` (the bootstrap admin uses `LOCARIS1`). It is safe to run more than once.

## 4. Patient and folder fields

The patient form creates or edits the patient and their physical folder together.

- **Patient no.**: required and unique, for example `P-00012`.
- **Date of birth**: optional; if entered, use `YYYY-MM-DD` (for example `1999-12-01`).
- **Full name**: required.
- **Phone** and **Notes**: optional.
- **Folder no.**: required for a new folder and unique, for example `F-00124`.
- **Shelf code**: must match an existing shelf, for example `A-01`.
- **Slot (optional)**: the exact spot inside the shelf, for example `row 2, bay 3`. Leave blank if the shelf code is precise enough. The slot is shown in folder locations and on barcode labels.

If the folder number or shelf is invalid, LOCARIS reports the error and removes the just-created patient instead of leaving a patient with no folder. Correct the value and submit again.

On the Patients page, use Up / Down to select a row, Enter to edit, `n` to add, and `d` to request deletion. Deletion requires `y` confirmation; `n` or Esc cancels. To remove a linked folder, delete it from Find Folder first; borrowed folders must be returned before deletion.

## 5. Folder workflows

### Find a folder

Open **1 Find folder**, type any part of a folder number or patient/location details, then press Down to enter the results with the first matching row selected. Further Up / Down presses change the selected row. Press Enter to return to the search box. The selected row shows the folder’s current location and status. Scanning a barcode into the Search box matches like typed text, tolerating stray spaces and lowercase letters.

From a selected folder:

- `c` opens Check out.
- `r` opens Return.
- `t` opens Ward transfer.
- `a` archives an on-shelf folder or restores an archived folder.
- `m` marks the folder missing.
- `b` exports a printable Code 128 barcode label (PNG) for the folder into the `labels/` folder inside the data directory. The label shows the folder number, shelf, and slot when present. A barcode scanner works like the keyboard: scan into the search box or a form field.
- `d` requests deletion; confirm with `y` or cancel with `n` / Esc. A borrowed folder must be returned first.

### Check out, return, and transfer

Menu items **2 Check out**, **3 Return**, and **4 Ward transfer** open a form. Enter the folder number and the requested borrower, ward, runner, or due-date details. Dates use `YYYY-MM-DD`.

Overdue status is calculated from the due date. **Alt+M** opens the missing dashboard, which shows folders awaiting confirmation and folders marked missing. From there, `b` sends an in-app reminder to the borrower and `r` to the runner. Reminders never leave the workstation.

### Missing folders, claims, and in-app reminders

A borrowed folder becomes **awaiting confirmation** after 3 overdue days. At 7 overdue days with no valid claim it becomes **missing** and records the date it went missing.

- **Still have it**: press `c` on the missing dashboard to record a claim. The claim stores the claimant employee ID, who recorded it, and the timestamp. It stays valid for 7 days; `c` again re-confirms it. A valid claim prevents the automatic missing transition.
- **Mark found**: reception, the Records Officer, or an administrator presses `f` to return a missing folder to the shelf. The recovery is logged.
- **Mark missing manually**: press `m` when a folder cannot be located before the automatic deadline.
- **Inbox**: press **Alt+I** to read in-app notifications. `r` or Enter marks one read; `a` marks all read. The recipient’s unread count is shown in the header.

Only one reminder per folder is allowed each day. If the app is closed, the lifecycle and reminders run at the next startup.

### Request queue and reservations

Press **5** in the menu (or **q**) to open the request queue. Press `n` to request a folder, choose a priority (Emergency, Urgent, or Routine), and optionally tick **Reserve when returned**. Requests are ordered by priority and then oldest first.

- **Fulfill**: press `f` to check the folder out to the requester; the borrower and runner are recorded in the logs.
- **Reserve when returned**: if the folder is borrowed, the first matching request gets a hold when it is returned. The hold lasts 24 hours by default (editable with **Alt+P**). Only the holder can check the folder out during the hold.
- **Cancel**: press `c` to cancel your own request; Records Officers and administrators can cancel any request.
- **Release a hold**: a Records Officer or administrator presses `x` and must enter a reason. The release is audited and the folder moves to the next request.
- **Direct checkout still works**: checking out a folder without a request automatically closes a matching open request.
- Missing or archived folders are shown as **Unavailable** with the reason; borrowed folders stay in the queue until they return.

### Archive

Use `a` on a selected on-shelf folder to archive it. Archived folders remain searchable, but they cannot be checked out or requested until they are restored. Use `a` again in Find Folder or `r` on **7 Archive** to restore a folder to its original shelf. A folder must be on the shelf before it can be archived.

**Archive candidates (Alt+A):** folders with no activity for the configured number of months (6 by default; change it with **Alt+P**) are listed as archive candidates. Borrowed, missing, reserved, and already archived folders are never listed. A Records Officer or administrator presses Space to select folders, `a` to approve the selected folders (or the highlighted one), or `p` to approve all candidates. Every approval is audited. Archiving is never automatic.

## 6. Shelves and safe deletion

On **6 Shelf capacity**, use `n` or `a` to add a shelf, Enter to edit its capacity thresholds, and `d` to request deletion. Confirm with `y`; cancel with `n` or Esc. A shelf that is still referenced by any folder cannot be deleted. Move or remove its folders first.

Shelf occupancy counts folders that are on the shelf plus folders with a live reservation hold; borrowed, missing, and archived folders do not count toward shelf capacity. The dashboard cards across the top show total patients, borrowed, missing, archive-ready folders, and — on tall terminals — available shelves, overdue, awaiting confirmation, and reserved holds.

Shelf status is a warning only: **Available** below the cramped threshold, **Cramped** from the cramped threshold up to full, **Full** exactly at the full threshold, and **Over capacity** above it. A cramped or full shelf never blocks a checkout.

## 7. Logs and local files

**8 Logs** lists recorded checkouts, returns, transfers, reminders, missing-folder actions, and archive actions. It is stored locally and does not synchronize to other machines.

The default data directory contains:

```text
data/
├── records/    employees, patients, folders, shelves, logs, notifications, requests
├── events/     append-only audit history
├── backups/    timestamped snapshots created on startup and normal shutdown
├── config/     local system and policy settings
└── logs/       application log
```

LOCARIS writes JSON records using temporary files and atomic replacement where the filesystem supports it. Do not edit record files while LOCARIS is running.

## 8. Backup and recovery

Log out with `Alt+Q` (returns to sign-in), then quit normally with `Esc` at the sign-in screen or Ctrl+C. On normal shutdown LOCARIS copies record files, audit history, and configuration into `backups` using a shared timestamp prefix. A forced shutdown, power loss, or process crash may happen before a fresh backup is created.

To restore a snapshot:

1. Stop LOCARIS.
2. Make a separate copy of the current data directory before changing anything.
3. In `backups`, choose files with the same timestamp prefix. Do not mix files from different snapshots.
4. Copy the snapshot’s `*-employees.json`, `*-patients.json`, `*-folders.json`, `*-shelves.json`, `*-logs.json`, and `*-notifications.json` files into `records`, removing the timestamp prefix and replacing the matching filenames. (Snapshots taken before the Logs rename contain `*-transactions.json` instead of `*-logs.json`; restore that file as `records/transactions.json` and LOCARIS migrates it into `logs.json` on startup.)
5. Restore `*-audit.jsonl` to `events\audit.jsonl`, and restore `*-system.json` and `*-policies.json` to `config` in the same way.
6. Start LOCARIS and check the Patients, Find Folder, and Logs screens.

Restoring a snapshot replaces newer data. Keep the separate copy until you have confirmed that the restored data is correct.

## 9. Common errors

| Message / symptom | What to do |
| --- | --- |
| Date must use `YYYY-MM-DD` | Use a two-digit month and day, such as `1999-12-01`. |
| Shelf does not exist | Add that shelf on Shelf capacity, or correct the shelf code. |
| Number is already registered | Choose a different patient or folder number. |
| A patient cannot be deleted | Remove the linked folder first; borrowed folders must be returned before deletion. |
| A shelf cannot be deleted | One or more folders still reference it, including archived folders. |
| LOCARIS reports an empty or invalid JSON file | Stop the app and restore that file from a matching backup snapshot. Do not replace it with an empty array unless you intend to discard its records. |
| TUI layout looks clipped | Resize the terminal to at least 80 columns and 24 rows. The TUI responds to terminal resize events. |

## 10. Current Single Mode limits

All data is local to one configured directory. There is no network synchronization, multi-user locking between two running instances, external notification delivery, or automatic backup restoration. Centralized and Decentralized modes are not available in this release.
