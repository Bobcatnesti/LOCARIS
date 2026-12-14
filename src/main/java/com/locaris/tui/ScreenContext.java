package com.locaris.tui;

import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.Patient;
import com.locaris.models.Shelf;
import com.locaris.modules.NodeBackend;
import com.locaris.tui.forms.EmployeeForm;
import com.locaris.tui.forms.PatientForm;
import com.locaris.tui.forms.ShelfForm;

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
        PatientForm.start(this, patient);
    }

    public void startShelfForm(Shelf shelf) throws IOException {
        ShelfForm.start(this, shelf);
    }

    public void startEmployeeForm(Employee employee) {
        EmployeeForm.start(this, employee);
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

    // --- Find/Requests/Missing delegates (shell-owned search cache,
    // form starters, and folder actions until the A5b form extraction).

    public String queryView() {
        return shell.queryView();
    }

    public java.util.List<FolderRecord> findFolders() throws IOException {
        return shell.findFolders();
    }

    public FolderRecord selectedFolderForFind() throws IOException {
        return shell.selectedFolderForFind();
    }

    public String folderDetails(FolderRecord folder) throws IOException {
        return shell.folderDetails(folder);
    }

    public void enterFindQuery() {
        shell.enterFindQuery();
    }

    public void startFromSelected(LocarisTui.FormKind kind) throws IOException {
        shell.startFromSelected(kind);
    }

    public void toggleArchiveSelected() throws IOException {
        shell.toggleArchiveSelected();
    }

    public void markMissingSelected() throws IOException {
        shell.markMissingSelected();
    }

    public void requestDeleteFolder() throws IOException {
        shell.requestDeleteFolder();
    }

    public void startRequestForm() throws IOException {
        shell.startRequestForm();
    }

    public void fulfillSelectedRequest() throws IOException {
        shell.fulfillSelectedRequest();
    }

    public void cancelSelectedRequest() throws IOException {
        shell.cancelSelectedRequest();
    }

    public void startReleaseForm() throws IOException {
        shell.startReleaseForm();
    }

    public int missingTab() {
        return shell.missingTab;
    }

    public void setMissingTab(int tab) {
        shell.missingTab = tab;
    }

    /** The shell-owned form engine (field state lives there since A5b). */
    public com.locaris.tui.forms.FormEngine forms() {
        return shell.forms;
    }

    public void createFields(java.util.List<String> labels, java.util.List<String> placeholders,
                             java.util.List<String> values) {
        shell.createFields(labels, placeholders, values);
    }

    public void exitFolderForm() {
        shell.exitFolderForm();
    }

    /** The shell model (for UpdateResult construction in extracted screens). */
    public LocarisTui model() {
        return shell;
    }

    public int width() {
        return shell.width;
    }

    public int height() {
        return shell.height;
    }

    public String noticeText() {
        return shell.notice;
    }

    public com.williamcallahan.tui4j.compat.lipgloss.Style noticeStyle() {
        return shell.noticeStyle;
    }

    public void clearNotice() {
        shell.clearNotice();
    }

    public String modeLabel() {
        return shell.modeLabel();
    }

    /** Clears the open form (shell-owned focus/query restoration). */
    public void clearForm() {
        shell.clearForm();
    }

    /** Marks the content zone active (shell-owned focus state). */
    public void enterContent() {
        shell.enterContent();
    }

    /** Completes a successful login in the shell (A6b auth hand-back). */
    public void loginAs(com.locaris.models.Employee employee) {
        shell.finishLogin(employee);
    }
}
