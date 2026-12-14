package com.locaris.tui;

import com.locaris.models.Employee;
import com.locaris.models.Patient;
import com.locaris.models.Shelf;
import com.locaris.modules.NodeBackend;

import java.io.IOException;

/**
 * Frontend-only context handed to extracted screens (Problem 1, A2/A3):
 * shell presentation state (signed-in user, notices, table cursor,
 * logout, table rendering) plus the node's backend session for
 * operations. It holds no business logic and is not a backend type —
 * composition stays in {@code nodes}/{@code modules}; this context only
 * bridges screens in {@code com.locaris.tui.screens} to the shell that
 * still owns shared presentation state.
 */
public final class ScreenContext {
    private final LocarisTui shell;

    ScreenContext(LocarisTui shell) {
        this.shell = shell;
    }

    /** The running node's backend (single / decentralized / centralized-client). */
    public NodeBackend backend() {
        return shell.backend();
    }

    public Employee user() {
        return shell.user;
    }

    public void showError(String message) {
        shell.showError(message);
    }

    public void showSuccess(String message) {
        shell.showSuccess(message);
    }

    public void logout() {
        shell.logout();
    }

    /** Live sync provider (shell field; tests may install a fake after construction). */
    public com.locaris.sync.SyncStatusProvider syncProvider() {
        return shell.syncProvider;
    }

    public void refreshTable() throws IOException {
        shell.refreshTable();
    }

    public String tableView() {
        return shell.tableView();
    }

    public int tableCursor() {
        return shell.tableCursor;
    }

    public void setTableCursor(int cursor) {
        shell.tableCursor = cursor;
    }

    /** Live archive-candidate selection set owned by the shell. */
    public java.util.Set<String> candidateSelection() {
        return shell.candidateSelection;
    }

    // Form starters/deleters still owned by the shell until A5 extracts
    // the form engine; screens delegate through here.

    public void startPatientForm(Patient patient) throws IOException {
        shell.startPatientForm(patient);
    }

    public void startShelfForm(Shelf shelf) throws IOException {
        shell.startShelfForm(shelf);
    }

    public void startEmployeeForm(Employee employee) {
        shell.startEmployeeForm(employee);
    }

    public void requestDeletePatient() throws IOException {
        shell.requestDeletePatient();
    }

    public void requestDeleteShelf() throws IOException {
        shell.requestDeleteShelf();
    }

    public void toggleSelectedEmployee() throws IOException {
        shell.toggleSelectedEmployee();
    }

    public void restoreSelectedArchive() throws IOException {
        shell.restoreSelected();
    }

    public void printSelectedLabel() throws IOException {
        shell.printSelectedLabel();
    }
}
