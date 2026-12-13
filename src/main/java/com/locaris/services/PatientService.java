package com.locaris.services;

import com.locaris.identity.UuidGenerator;
import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.Patient;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;
import com.locaris.utils.Validation;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public final class PatientService {
    private final RecordStore storage;
    private final AuthorizationService authorization;
    private final Clock clock;

    public PatientService(RecordStore storage) {
        this(storage, Clock.systemDefaultZone());
    }

    public PatientService(RecordStore storage, Clock clock) {
        this.storage = storage;
        this.authorization = new AuthorizationService(storage);
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    private List<Patient> cachedSorted;
    private String cachedStamp;

    public List<Patient> list() throws java.io.IOException {
        synchronized (storage) {
            String stamp = storage.recordStamp(Storage.PATIENTS);
            if (stamp != null && stamp.equals(cachedStamp) && cachedSorted != null) {
                return new java.util.ArrayList<>(cachedSorted);
            }
            List<Patient> sorted = storage.readList(Storage.PATIENTS, Patient.class).stream()
                    .sorted(Comparator.comparing(Patient::fullName, String.CASE_INSENSITIVE_ORDER))
                    .toList();
            if (stamp != null) {
                cachedSorted = sorted;
                cachedStamp = stamp;
            }
            return new java.util.ArrayList<>(sorted);
        }
    }

    public Optional<Patient> findById(String id) throws java.io.IOException {
        return list().stream().filter(p -> p.id().equals(id)).findFirst();
    }

    public Optional<Patient> findByNumber(String patientNumber) throws java.io.IOException {
        if (patientNumber == null) {
            return Optional.empty();
        }
        return list().stream().filter(p -> p.patientNumber().equalsIgnoreCase(patientNumber.trim())).findFirst();
    }

    public Patient create(String patientNumber, String fullName, LocalDate dateOfBirth,
                          String phone, String notes, String actor) throws java.io.IOException {
        synchronized (storage) {
            return createLocked(patientNumber, fullName, dateOfBirth, phone, notes, actor);
        }
    }

    private Patient createLocked(String patientNumber, String fullName, LocalDate dateOfBirth,
                          String phone, String notes, String actor) throws java.io.IOException {
        Employee staff = authorization.requireFolderManager(actor);
        requireValidDob(dateOfBirth);
        String number = Validation.required(patientNumber, "Patient number").toUpperCase(Locale.ROOT);
        String name = Validation.required(fullName, "Patient name");
        if (findByNumber(number).isPresent()) {
            throw new IllegalArgumentException("Patient number " + number + " already exists.");
        }
        Patient patient = new Patient(UuidGenerator.generateV7().toString(), number, name, dateOfBirth,
                Validation.optional(phone), Validation.optional(notes), Instant.now(clock));
        List<Patient> patients = new java.util.ArrayList<>(list());
        patients.add(patient);
        storage.writeList(Storage.PATIENTS, patients);
        audit("PATIENT_CREATED", staff, patient);
        return patient;
    }

    public Patient update(Patient patient, String actor) throws java.io.IOException {
        synchronized (storage) {
            return updateLocked(patient, actor);
        }
    }

    private Patient updateLocked(Patient patient, String actor) throws java.io.IOException {
        Employee staff = authorization.requireFolderManager(actor);
        requireValidDob(patient.dateOfBirth());
        String number = Validation.required(patient.patientNumber(), "Patient number")
                .toUpperCase(Locale.ROOT);
        String name = Validation.required(patient.fullName(), "Patient name");
        List<Patient> patients = new java.util.ArrayList<>(list());
        int index = indexOf(patients, patient.id());
        if (index < 0) {
            throw new IllegalArgumentException("Patient no longer exists.");
        }
        if (patients.stream().anyMatch(existing -> !existing.id().equals(patient.id())
                && existing.patientNumber().trim().equalsIgnoreCase(number))) {
            throw new IllegalArgumentException("Patient number " + number + " already exists.");
        }
        Patient existing = patients.get(index);
        Patient stored = new Patient(existing.id(), number, name, patient.dateOfBirth(),
                Validation.optional(patient.phone()), Validation.optional(patient.notes()),
                existing.createdAt());
        patients.set(index, stored);
        storage.writeList(Storage.PATIENTS, patients);
        audit("PATIENT_UPDATED", staff, stored);
        return stored;
    }

    public void delete(String patientId, String actor) throws java.io.IOException {
        synchronized (storage) {
            deleteLocked(patientId, actor);
        }
    }

    private void deleteLocked(String patientId, String actor) throws java.io.IOException {
        Employee staff = authorization.requireFolderManager(actor);
        List<Patient> patients = new java.util.ArrayList<>(list());
        int index = indexOf(patients, patientId);
        if (index < 0) {
            return;
        }
        List<FolderRecord> folders = storage.readList(Storage.FOLDERS, FolderRecord.class);
        if (folders.stream().anyMatch(folder -> folder.patientId().equals(patientId))) {
            throw new IllegalArgumentException("Remove the patient's folder before deleting the patient.");
        }
        Patient removed = patients.remove(index);
        storage.writeList(Storage.PATIENTS, patients);
        audit("PATIENT_DELETED", staff, removed);
    }

    private void requireValidDob(LocalDate dateOfBirth) {
        if (dateOfBirth != null && dateOfBirth.isAfter(LocalDate.now(clock))) {
            throw new IllegalArgumentException("Date of birth cannot be in the future.");
        }
    }

    private void audit(String action, Employee actor, Patient patient) throws java.io.IOException {
        try {
            storage.appendEvent(Map.of(
                    "action", action,
                    "actor", actor.username(),
                    "patientNumber", patient.patientNumber(),
                    "timestamp", Instant.now(clock).toString()));
        } catch (java.io.IOException | RuntimeException failure) {
            Logs.error("Failed to audit " + action + " for patient " + patient.patientNumber(), failure);
        }
    }

    private static int indexOf(List<Patient> patients, String id) {
        for (int i = 0; i < patients.size(); i++) {
            if (patients.get(i).id().equals(id)) {
                return i;
            }
        }
        return -1;
    }
}
