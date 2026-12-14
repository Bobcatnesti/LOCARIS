package com.locaris.tui;

import com.locaris.models.Employee;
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
}
