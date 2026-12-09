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

Sign in, then use **Ctrl+R** to create a personal account. Keep credentials and recovery codes private.

At the sign-in screen, **Ctrl+F** opens account recovery. Enter the account name, its recovery code, and a new password. After creating a personal account, you can use this flow to replace the starter `admin` password with a private one; the initial recovery code is `LOCARIS1` unless it has already been changed.

To use a different data directory in PowerShell, set it before launching:

```powershell
$env:LOCARIS_DATA_DIR = "C:\LOCARIS-data"
mvn exec:java "-Dexec.mainClass=com.locaris.Main"
```

The default data directory is `.\data` under the folder from which LOCARIS is launched. The environment variable is read by the Java process; a `.env` file is not loaded automatically.

## 2. Keyboard basics

The screen has a highlighted **MENU** and a content panel.

| What you want to do | Keys |
| --- | --- |
| Move between menu items | Left / Right |
| Open the highlighted menu item | Down |
| Return from content to the menu | Up |
| Jump directly to a menu item | Its number, 1–9 |
| Move through a table | Up / Down; Up on the first row returns to MENU |
| Move between form fields | Up / Down; Enter also advances or submits |
| Cancel a form | Esc |
| Quit | q or Ctrl+C |

Left / Right inside a text box move the text cursor. Tab can still cycle through form fields, but is not needed for normal navigation.

## 3. Recommended first setup

1. Open **6 Shelf capacity** and press `n` to add a shelf. Enter a shelf code such as `A-01`, then the crowded and full thresholds (defaults: 50 and 60). Administrators and Records Officers can change those defaults with **Alt+P**.
2. Repeat for any additional shelves.
3. Open **9 Patients**, or press **Alt+N** from any signed-in screen, to add a patient and their folder together.
4. Use **1 Find folder** to locate folders by folder number, patient name, shelf, holder, runner, ward, or status.

For a quick UI walkthrough, run the fictional-data seeder from the project directory:

```powershell
mvn compile exec:java "-Dexec.mainClass=com.locaris.core.DemoDataSeeder"
```

The seeder adds `DEMO-` patients, folders, and shelves without replacing existing records. It is safe to run more than once.

## 4. Patient and folder fields

The patient form creates or edits the patient and their physical folder together.

- **Patient no.**: required and unique, for example `P-00012`.
- **Date of birth**: optional; if entered, use `YYYY-MM-DD` (for example `1999-12-01`).
- **Full name**: required.
- **Phone** and **Notes**: optional.
- **Folder no.**: required for a new folder and unique, for example `F-00124`.
- **Shelf code**: must match an existing shelf, for example `A-01`.

If the folder number or shelf is invalid, LOCARIS reports the error and removes the just-created patient instead of leaving a patient with no folder. Correct the value and submit again.

On the Patients page, use Up / Down to select a row, Enter to edit, `n` to add, and `d` to request deletion. Deletion requires `y` confirmation; `n` or Esc cancels. To remove a linked folder, delete it from Find Folder first; borrowed folders must be returned before deletion.

## 5. Folder workflows

### Find a folder

Open **1 Find folder**, type any part of a folder number or patient/location details, then press Down to enter the results with the first matching row selected. Further Up / Down presses change the selected row. Press Enter to return to the search box. The selected row shows the folder’s current location and status.

From a selected folder:

- `c` opens Check out.
- `r` opens Return.
- `t` opens Ward transfer.
- `a` archives an on-shelf folder or restores an archived folder.
- `m` marks the folder missing.
- `d` requests deletion; confirm with `y` or cancel with `n` / Esc. A borrowed folder must be returned first.

### Check out, return, and transfer

Menu items **2 Check out**, **3 Return**, and **4 Ward transfer** open a form. Enter the folder number and the requested borrower, ward, runner, or due-date details. Dates use `YYYY-MM-DD`.

Overdue status is calculated from the due date. The reminder action on **5 Overdue** records a reminder in the local movement history; it does not send email, text messages, or external notifications.

### Archive

Use `a` on a selected on-shelf folder to archive it. Archived folders remain searchable. Use `a` again in Find Folder or `r` on **7 Archive** to restore a folder to its original shelf. A folder must be on the shelf before it can be archived.

## 6. Shelves and safe deletion

On **6 Shelf capacity**, use `n` or `a` to add a shelf, Enter to edit its capacity thresholds, and `d` to request deletion. Confirm with `y`; cancel with `n` or Esc. A shelf that is still referenced by any folder cannot be deleted. Move or remove its folders first.

Shelf occupancy counts folders that are on the shelf; borrowed, missing, and archived folders do not count toward shelf capacity.

## 7. Movement history and local files

**8 Movement log** lists recorded checkouts, returns, transfers, reminders, missing-folder actions, and archive actions. It is stored locally and does not synchronize to other machines.

The default data directory contains:

```text
data/
├── records/    employees, patients, folders, shelves, transactions
├── events/     append-only audit history
├── backups/    timestamped snapshots created on normal shutdown
├── config/     local system and policy settings
└── logs/       application log
```

LOCARIS writes JSON records using temporary files and atomic replacement where the filesystem supports it. Do not edit record files while LOCARIS is running.

## 8. Backup and recovery

Quit normally with `q` or Ctrl+C. On normal shutdown LOCARIS copies record files, audit history, and configuration into `backups` using a shared timestamp prefix. A forced shutdown, power loss, or process crash may happen before a fresh backup is created.

To restore a snapshot:

1. Stop LOCARIS.
2. Make a separate copy of the current data directory before changing anything.
3. In `backups`, choose files with the same timestamp prefix. Do not mix files from different snapshots.
4. Copy the snapshot’s `*-employees.json`, `*-patients.json`, `*-folders.json`, `*-shelves.json`, and `*-transactions.json` files into `records`, removing the timestamp prefix and replacing the matching filenames.
5. Restore `*-audit.jsonl` to `events\audit.jsonl`, and restore `*-system.json` and `*-policies.json` to `config` in the same way.
6. Start LOCARIS and check the Patients, Find Folder, and Movement Log screens.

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
