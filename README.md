# LOCARIS
### Location and Organization of Clinical Archives and Records Indexing System

A Java-based system for indexing, locating, borrowing, tracking, and archiving physical patient folders.

---
> do to time-constrain, i will only be doing Single.
---

## I. Introduction

In hospitals and multi-department clinics, paper patient folders remain important for legal and medical records even alongside digital tools, making proper storage and borrowing management vital for smooth patient care.

When doctors, nurses, and records clerks need to retrieve a patient's folder, knowing its exact shelf location and current holder determines how quickly medical staff can review previous health records during checkups or emergencies.

However, traditional paper logbooks in records rooms often cause daily problems, such as unrecorded folder transfers between wards, missing charts, doctors keeping folders too long, and overcrowded storage shelves.

Addressing these everyday tracking problems is essential to transforming manual logbooks into a reliable and traceable system. LOCARIS aims to improve physical folder indexing, prevent misplaced folders, establish borrower accountability, and speed up file retrieval.

## II. Statement of the Problem

### General Problem

Despite using paper logbooks and basic filing labels, hospital records rooms still experience lost patient folders, slow file retrieval, and overcrowded shelves because borrowed charts are not properly tracked.

### Specific Problems

This project aims to address the following core issues:

1. **Untracked Borrowing and Ward Transfers**

   How can the system record every folder checkout, doctor borrowing, and ward-to-ward handoff so records clerks can identify the exact location and current holder of any patient folder?

2. **Slow File Searches and Missing Folders**

   How can the system use barcode labels, clear shelf codes, and request queues to help staff locate folders faster and prevent delays during checkups or emergencies?

3. **Overdue Folders and Crowded Storage Shelves**

   How can the system provide automatic reminders for overdue returns and identify old, inactive patient folders that need to be transferred to long-term archive storage?

## III. Scope and Limitations

### Scope

LOCARIS focuses on indexing physical patient folders, tracking their locations and borrowing history, and managing long-term archive storage records for authorized hospital personnel, including records officers, clerks, doctors, and nurses.

The system covers:

- Unique patient folder numbering and identification.
- Shelf and storage location indexing.
- Folder location mapping and retrieval.
- Folder checkout and return tracking.
- Ward-to-ward folder transfer logs.
- Borrower and runner accountability.
- Automatic overdue reminders.
- Folder request queues.
- Archive schedules for inactive patient folders based on hospital policies.
- Shelf capacity monitoring and status classification.

### Shelf Capacity Classification

The system classifies shelf occupancy according to the following folder counts:

| Folder Count | Classification |
|---:|---|
| 0–49 | Available |
| 50–59 | Cramped |
| 60 | Full |
| 61 or more | Over capacity |

### Limitations

LOCARIS is designed strictly to index and track the physical location, borrowing history, and archive status of paper medical folders.

It does not:

- Store or scan complete medical histories into an Electronic Health Record (EHR) system.
- Handle patient appointment scheduling.
- Process hospital billing or payments.
- Provide medical diagnoses or treatment recommendations.

Furthermore, while the system enforces borrower accountability through digital checkout records and reminders, it cannot physically prevent folder damage, staff from returning folders to incorrect shelves, or unrecorded handoffs when personnel fail to follow the required procedures.

Accurate folder tracking ultimately depends on records clerks and authorized hospital personnel recording folder movements, borrowings, and returns promptly.

## IV. Project Objectives

The primary objective of LOCARIS is to develop a reliable physical medical folder indexing and tracking system that improves folder retrieval, borrowing accountability, storage organization, and archive management.

The system aims to:

- Reduce misplaced and unaccounted-for patient folders.
- Improve the speed and accuracy of folder retrieval.
- Maintain traceable borrowing and transfer records.
- Monitor overdue folders and return schedules.
- Improve shelf utilization and archive organization.

## V. Project Identity

| Property | Description |
|---|---|
| Acronym | LOCARIS |
| Full Name | Location and Organization of Clinical Archives and Records Indexing System |
| Project Type | Physical Medical File Indexing and Tracking System |
| Application Language | Java |
| Interface | Terminal User Interface (TUI) |
| Operating Modes | Single, Centralized, Decentralized |
| Primary Purpose | Physical patient folder indexing and tracking |

## VI. Operating Modes

LOCARIS is designed to support three operating modes:

1. **Single Mode** — Runs independently on one machine with local storage and no network dependency.
2. **Centralized Mode** — Multiple machines communicate through an authoritative master node, with support for master election and failover.
3. **Decentralized Mode** — Multiple independent nodes communicate and synchronize their records without depending on one permanent central master.

The operating modes share the same application logic and core functionality while using different networking and synchronization implementations.