package com.locaris.services;

import com.locaris.identity.UuidGenerator;
import com.locaris.models.FolderRecord;
import com.locaris.models.Patient;
import com.locaris.modules.Storage;
import com.locaris.storage.RecordStore;
import com.locaris.utils.Validation;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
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

    public List<Patient> list() throws java.io.IOException {
        return storage.readList(Storage.PATIENTS, Patient.class).stream()
                .sorted(Comparator.comparing(Patient::fullName, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    public Optional<Patient> findById(String id) throws java.io.IOException {
        return list().stream().filter(p -> p.id().equals(id)).findFirst();
    }

    public Optional<Patient> findByNumber(String patientNumber) throws java.io.IOException {
        return list().stream().filter(p -> p.patientNumber().equalsIgnoreCase(patientNumber.trim())).findFirst();
    }

    public Patient create(String patientNumber, String fullName, LocalDate dateOfBirth,
                          String phone, String notes, String actor) throws java.io.IOException {
        authorization.requireFolderManager(actor);
        String number = Validation.required(patientNumber, "Patient number").toUpperCase();
        String name = Validation.required(fullName, "Patient name");
        if (findByNumber(number).isPresent()) {
            throw new IllegalArgumentException("Patient number " + number + " already exists.");
        }
        Patient patient = new Patient(UuidGenerator.generateV7().toString(), number, name, dateOfBirth,
                Validation.optional(phone), Validation.optional(notes), Instant.now(clock));
        List<Patient> patients = new java.util.ArrayList<>(list());
        patients.add(patient);
        storage.writeList(Storage.PATIENTS, patients);
        return patient;
    }

    public Patient update(Patient patient, String actor) throws java.io.IOException {
        authorization.requireFolderManager(actor);
        Validation.required(patient.patientNumber(), "Patient number");
        Validation.required(patient.fullName(), "Patient name");
        List<Patient> patients = new java.util.ArrayList<>(list());
        int index = indexOf(patients, patient.id());
        if (index < 0) {
            throw new IllegalArgumentException("Patient no longer exists.");
        }
        if (patients.stream().anyMatch(existing -> !existing.id().equals(patient.id())
                && existing.patientNumber().equalsIgnoreCase(patient.patientNumber()))) {
            throw new IllegalArgumentException("Patient number " + patient.patientNumber() + " already exists.");
        }
        patients.set(index, patient);
        storage.writeList(Storage.PATIENTS, patients);
        return patient;
    }

    public void delete(String patientId, String actor) throws java.io.IOException {
        authorization.requireFolderManager(actor);
        List<Patient> patients = new java.util.ArrayList<>(list());
        int index = indexOf(patients, patientId);
        if (index < 0) {
            return;
        }
        List<FolderRecord> folders = storage.readList(Storage.FOLDERS, FolderRecord.class);
        if (folders.stream().anyMatch(folder -> folder.patientId().equals(patientId))) {
            throw new IllegalArgumentException("Remove the patient's folder before deleting the patient.");
        }
        patients.remove(index);
        storage.writeList(Storage.PATIENTS, patients);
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
