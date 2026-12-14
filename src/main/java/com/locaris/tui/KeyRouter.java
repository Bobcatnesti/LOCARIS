package com.locaris.tui;

import com.locaris.identity.Capability;
import com.locaris.modules.Logs;
import com.locaris.tui.forms.EmployeeForm;
import com.locaris.tui.forms.PatientForm;
import com.locaris.tui.forms.PolicyForm;
import com.locaris.tui.forms.ReleaseForm;
import com.locaris.tui.forms.RequestForm;
import com.locaris.tui.forms.ShelfForm;
import com.locaris.tui.screens.ArchiveScreen;
import com.locaris.tui.screens.CandidatesScreen;
import com.locaris.tui.screens.CirculationScreen;
import com.locaris.tui.screens.EmployeesScreen;
import com.locaris.tui.screens.FindScreen;
import com.locaris.tui.screens.InboxScreen;
import com.locaris.tui.screens.LogsScreen;
import com.locaris.tui.screens.MissingScreen;
import com.locaris.tui.screens.PatientsScreen;
import com.locaris.tui.screens.RequestsScreen;
import com.locaris.tui.screens.ShelvesScreen;
import com.locaris.tui.screens.SyncScreen;
import com.williamcallahan.tui4j.compat.bubbletea.Command;
import com.williamcallahan.tui4j.compat.bubbletea.KeyPressMessage;
import com.williamcallahan.tui4j.compat.bubbletea.Message;
import com.williamcallahan.tui4j.compat.bubbletea.Model;
import com.williamcallahan.tui4j.compat.bubbletea.QuitMessage;
import com.williamcallahan.tui4j.compat.bubbletea.UpdateResult;
import com.williamcallahan.tui4j.compat.bubbletea.WindowSizeMessage;
import com.williamcallahan.tui4j.compat.bubbles.textinput.TextInput;

import java.io.IOException;
import java.util.List;

/**
 * Key/message routing (extracted from LocarisTui, Problem 1 A10):
 * Bubble Tea update dispatch, pending-confirmation and dirty-form
 * guards, Alt shortcuts, overlay openers, and delegation to the
 * active screen/form. Presentation state stays in the shell.
 */
final class KeyRouter {
    private final LocarisTui shell;
    private final ScreenContext ctx;
    private final TableBuilder tables;

    KeyRouter(LocarisTui shell, ScreenContext ctx, TableBuilder tables) {
        this.shell = shell;
        this.ctx = ctx;
        this.tables = tables;
    }

    public UpdateResult<? extends Model> update(Message message) {
        tables.clearRenderCaches();
        if (message instanceof WindowSizeMessage size) {
            shell.width = Math.max(1, size.width());
            shell.height = Math.max(1, size.height());
            shell.resizeTable();
            return UpdateResult.from(shell);
        }
        if (!(message instanceof KeyPressMessage keyMessage)) {
            return forwardToFocusedInput(message);
        }
        String key = keyMessage.key();
        if (!shell.startupKeySeen) {
            shell.startupKeySeen = true;
            if (isSpuriousStartupRune(keyMessage)) {
                // The terminal's reply to the startup cursor-position query
                // (ESC[row;colR) can leak its final 'R' as a typed rune.
                return UpdateResult.from(shell);
            }
        }
        if ("ctrl+c".equals(key)) {
            return UpdateResult.from(shell, QuitMessage::new);
        }
        TextInput before = focusedInput();
        UpdateResult<? extends Model> result = shell.user == null
                ? shell.authScreen.update(ctx, keyMessage, key)
                : updateApplication(keyMessage, key);
        return restartBlinkIfFocusChanged(before, result);
    }

    /**
     * If this keypress moved focus to a different input and the handler did
     * not already return a command (focus commands are discarded at most
     * call sites), start that input's blink loop so its cursor blinks too.
     */
    private UpdateResult<? extends Model> restartBlinkIfFocusChanged(
            TextInput before, UpdateResult<? extends Model> result) {
        TextInput after = focusedInput();
        if (after == null || after == before) {
            return result;
        }
        Command command = result.command();
        if (command != null && !Command.isNone(command)) {
            return result;
        }
        return new UpdateResult<>(result.model(), after.cursor().blinkCommand());
    }

    /** True for a lone unmodified 'R' rune, as leaked by a cursor-position reply. */
    private static boolean isSpuriousStartupRune(KeyPressMessage message) {
        char[] runes = message.runes();
        return !message.alt() && runes != null && runes.length == 1 && runes[0] == 'R';
    }

    /**
     * Passes non-key messages (cursor blink ticks) to the focused input, the
     * way a Bubble Tea parent forwards messages to its child components, and
     * returns the child's resulting command so the blink loop keeps running.
     * If the tick belonged to a previously focused cursor (focus moved), the
     * child ignores it and returns no command; restart the loop for the
     * currently focused cursor instead.
     */
    private UpdateResult<? extends Model> forwardToFocusedInput(Message message) {
        TextInput focused = focusedInput();
        if (focused == null) {
            return UpdateResult.from(shell);
        }
        try {
            Command command = focused.update(message).command();
            if (command == null) {
                command = focused.cursor().blinkCommand();
            }
            return UpdateResult.from(shell, command);
        } catch (Exception error) {
            Logs.error("Focused input update failed", error);
            try {
                return UpdateResult.from(shell, focused.cursor().blinkCommand());
            } catch (Exception ignored) {
                return UpdateResult.from(shell);
            }
        }
    }

    private TextInput focusedInput() {
        if (shell.user == null) {
            return shell.authScreen.focused();
        }
        if (shell.forms.kind() != LocarisTui.FormKind.NONE && !shell.forms.fields().isEmpty()) {
            return shell.forms.focus() >= 0 && shell.forms.focus() < shell.forms.fields().size() ? shell.forms.fields().get(shell.forms.focus()) : null;
        }
        return shell.queryFocused ? shell.queryInput : null;
    }

    private UpdateResult<? extends Model> updateApplication(KeyPressMessage message, String key) {
        if (shell.pendingAction != LocarisTui.PendingAction.NONE) {
            // Enter may confirm discarding a form, but never a deletion:
            // the prompt advertises only y/n for destructive actions.
            if ("y".equalsIgnoreCase(key)
                    || ("enter".equals(key) && shell.pendingAction == LocarisTui.PendingAction.DISCARD_FORM)) {
                LocarisTui.PendingAction action = shell.pendingAction;
                shell.pendingAction = LocarisTui.PendingAction.NONE;
                if (action == LocarisTui.PendingAction.DISCARD_FORM) {
                    String shortcut = shell.pendingShortcut;
                    shell.pendingShortcut = null;
                    runAltShortcut(shortcut);
                } else {
                    try {
                        if (action == LocarisTui.PendingAction.DELETE_PATIENT) PatientsScreen.deleteSelected(ctx);
                        else if (action == LocarisTui.PendingAction.DELETE_SHELF) ShelvesScreen.deleteSelected(ctx);
                        else FindScreen.deleteSelected(ctx);
                    } catch (Exception e) {
                        shell.showError(e.getMessage());
                        Logs.error("Confirmed deletion failed", e);
                    }
                }
                return UpdateResult.from(shell);
            }
            if ("n".equalsIgnoreCase(key) || "esc".equals(key)) {
                boolean discard = shell.pendingAction == LocarisTui.PendingAction.DISCARD_FORM;
                shell.pendingAction = LocarisTui.PendingAction.NONE;
                shell.pendingShortcut = null;
                shell.showSuccess(discard ? "Form kept." : "Deletion canceled.");
                return UpdateResult.from(shell);
            }
            if (!isAltShortcut(key)) {
                return UpdateResult.from(shell);
            }
            // An Alt shortcut cancels the prompt and falls through to be handled.
            boolean discard = shell.pendingAction == LocarisTui.PendingAction.DISCARD_FORM;
            shell.pendingAction = LocarisTui.PendingAction.NONE;
            shell.pendingShortcut = null;
            shell.showSuccess(discard ? "Form kept." : "Deletion canceled.");
        }
        if (isAltShortcut(key)) {
            if (!altAllowed(key)) {
                // Not registered for this role: swallow the key entirely
                // (no discard prompt, no error) — as if it did not exist.
                return UpdateResult.from(shell);
            }
            if (shell.forms.kind() != LocarisTui.FormKind.NONE && isFormDirty()) {
                shell.pendingAction = LocarisTui.PendingAction.DISCARD_FORM;
                shell.pendingShortcut = key;
                shell.notice = "Discard form changes? Press y to discard and continue, n to stay.";
                shell.noticeStyle = TuiStyles.WARN_STYLE;
                return UpdateResult.from(shell);
            }
            runAltShortcut(key);
            return UpdateResult.from(shell);
        }
        if (shell.overlay != LocarisTui.Overlay.NONE && shell.forms.kind() == LocarisTui.FormKind.NONE) {
            return updateOverlay(message, key);
        }
        if ("up".equals(key) && shell.contentZone && shell.forms.kind() != LocarisTui.FormKind.NONE) {
            // focusField wraps, so Up from the first field goes to the last
            // instead of exiting the content zone and stranding the form.
            shell.focusField(shell.forms.focus() - 1);
            return UpdateResult.from(shell);
        }
        if ("down".equals(key) && shell.contentZone && shell.forms.kind() != LocarisTui.FormKind.NONE) {
            shell.focusField(shell.forms.focus() + 1);
            return UpdateResult.from(shell);
        }
        if ("up".equals(key) && shell.contentZone && shell.forms.kind() == LocarisTui.FormKind.NONE && shell.tableFocused) {
            if (shell.tableCursor > 0) {
                shell.moveTable(-1);
                return UpdateResult.from(shell);
            }
            shell.tableFocused = false;
        }
        if ("up".equals(key)) {
            shell.contentZone = false;
            shell.blurContentInputs();
            return UpdateResult.from(shell);
        }
        if ("down".equals(key) && shell.contentZone && shell.forms.kind() == LocarisTui.FormKind.NONE) {
            if (shell.currentScreenId() == ScreenId.FIND && shell.queryFocused) {
                shell.queryFocused = false;
                shell.queryInput.blur();
                shell.tableFocused = true;
                shell.tableCursor = 0;
                if (tables.table() != null) tables.table().setCursor(0);
                return UpdateResult.from(shell);
            }
            shell.tableFocused = true;
            shell.moveTable(1);
            return UpdateResult.from(shell);
        }
        if ("down".equals(key) && !shell.contentZone) {
            if (shell.currentScreenId() == ScreenId.REQUESTS) {
                refreshQueueQuietly();
            }
            shell.contentZone = true;
            shell.focusContentInput();
            return UpdateResult.from(shell);
        }
        if (!shell.contentZone && ("left".equals(key) || "h".equals(key))) {
            shell.setScreen(Math.max(0, shell.screen - 1), false);
            return UpdateResult.from(shell);
        }
        if (!shell.contentZone && ("right".equals(key) || "l".equals(key))) {
            shell.setScreen(Math.min(shell.visibleScreens().size() - 1, shell.screen + 1), false);
            return UpdateResult.from(shell);
        }
        if (shell.contentZone && shell.forms.kind() != LocarisTui.FormKind.NONE) {
            return updateForm(message, key);
        }
        if (shell.contentZone && shell.currentScreenId() == ScreenId.FIND && shell.queryFocused) {
            if ("esc".equals(key)) { shell.contentZone = false; shell.blurContentInputs(); return UpdateResult.from(shell); }
            if ("enter".equals(key)) { shell.queryFocused = false; shell.tableFocused = true; shell.queryInput.blur(); return UpdateResult.from(shell); }
            Command command;
            try {
                command = shell.queryInput.update(message).command();
            } catch (Exception error) {
                shell.showError(error.getMessage());
                Logs.error("Search input update failed", error);
                return UpdateResult.from(shell);
            }
            shell.tableCursor = 0;
            return UpdateResult.from(shell, command);
        }
        // Plain q opens the request queue here (menu/content zones only:
        // form fields above and the search box capture q as typed text).
        if ("q".equals(key)) { openRequests(); return UpdateResult.from(shell); }
        Integer directScreen = shell.menuIndex(key);
        if (directScreen != null) { shell.setScreen(directScreen, true); return UpdateResult.from(shell); }
        if ("esc".equals(key)) { shell.contentZone = false; shell.tableFocused = false; shell.blurContentInputs(); return UpdateResult.from(shell); }
        if ("k".equals(key)) {
            shell.moveTable(-1);
            return UpdateResult.from(shell);
        }
        if ("j".equals(key)) {
            shell.moveTable(1);
            return UpdateResult.from(shell);
        }
        if (!shell.contentZone && shell.forms.kind() != LocarisTui.FormKind.NONE && "enter".equals(key)) {
            // Enter on a hovered folder form enters its fields.
            shell.contentZone = true;
            shell.focusContentInput();
            return UpdateResult.from(shell);
        }
        handleScreenKey(key);
        return UpdateResult.from(shell);
    }

    private static boolean isAltShortcut(String key) {
        return List.of("alt+n", "alt+s", "alt+p", "alt+m", "alt+i", "alt+q", "alt+a", "alt+y").contains(key);
    }

    private boolean isFormDirty() {
        return shell.forms.isDirty();
    }

    /** Runs an Alt shortcut, containing failures as an error shell.notice instead of escaping update(). */
    private void runAltShortcut(String key) {
        try {
            handleAltShortcut(key);
        } catch (Exception error) {
            shell.showError(error.getMessage());
            Logs.error("Alt shortcut failed", error);
        }
    }

    /** Alt shortcuts registered for the signed-in role (Phase 2); others do not exist. */
    private boolean altAllowed(String key) {
        return switch (key) {
            case "alt+n", "alt+s" -> Capability.MANAGE_FOLDERS.allows(shell.user);
            case "alt+p" -> Capability.OPERATIONAL_POLICIES.allows(shell.user);
            case "alt+m" -> Capability.HANDLE_MISSING.allows(shell.user);
            case "alt+a" -> Capability.ARCHIVE.allows(shell.user);
            case "alt+y" -> shell.syncProvider != null && Capability.VIEW_SYNC_STATUS.allows(shell.user);
            default -> true; // alt+i inbox, alt+q logout: every signed-in role
        };
    }

    private void handleAltShortcut(String key) {
        if ("alt+n".equals(key)) {
            shell.overlay = LocarisTui.Overlay.NONE;
            shell.jumpToScreen(ScreenId.PATIENTS);
            try { PatientForm.start(ctx, null); } catch (IOException e) { shell.showError(e.getMessage()); }
        } else if ("alt+s".equals(key)) {
            shell.overlay = LocarisTui.Overlay.NONE;
            shell.jumpToScreen(ScreenId.SHELVES);
            ShelfForm.start(ctx, null);
        } else if ("alt+p".equals(key)) {
            shell.overlay = LocarisTui.Overlay.NONE;
            PolicyForm.open(ctx);
        } else if ("alt+m".equals(key)) {
            openMissingDashboard();
        } else if ("alt+i".equals(key)) {
            openInbox();
        } else if ("alt+q".equals(key)) {
            shell.logout();
        } else if ("alt+a".equals(key)) {
            openCandidates();
        } else if ("alt+y".equals(key)) {
            shell.jumpToScreen(ScreenId.SYNC);
        }
    }

    private UpdateResult<? extends Model> updateForm(KeyPressMessage message, String key) {
        if (shell.forms.fields().isEmpty()) {
            shell.clearForm();
            return UpdateResult.from(shell);
        }
        if ("esc".equals(key)) {
            LocarisTui.FormKind previous = shell.forms.kind();
            if (previous == LocarisTui.FormKind.CHECKOUT || previous == LocarisTui.FormKind.RETURN || previous == LocarisTui.FormKind.TRANSFER) {
                shell.exitFolderForm();
            } else {
                shell.clearForm();
                if (previous == LocarisTui.FormKind.REQUEST || previous == LocarisTui.FormKind.RELEASE) {
                    shell.focusOverlayTable();
                }
            }
            return UpdateResult.from(shell);
        }
        if ("tab".equals(key) || "shift+tab".equals(key)) {
            shell.focusField(shell.forms.focus() + ("shift+tab".equals(key) ? -1 : 1));
            return UpdateResult.from(shell);
        }
        if ("enter".equals(key)) {
            if (shell.forms.focus() < shell.forms.fields().size() - 1) {
                shell.focusField(shell.forms.focus() + 1);
            } else {
                submitForm();
            }
            return UpdateResult.from(shell);
        }
        try {
            return UpdateResult.from(shell, shell.forms.fields().get(shell.forms.focus()).update(message).command());
        } catch (Exception error) {
            shell.showError(error.getMessage());
            Logs.error("Form input update failed", error);
            return UpdateResult.from(shell);
        }
    }

    private void handleScreenKey(String key) {
        try {
            switch (shell.currentScreenId()) {
                case FIND -> FindScreen.handleKey(ctx, key);
                case SHELVES -> ShelvesScreen.handleKey(ctx, key);
                case ARCHIVE -> ArchiveScreen.handleKey(ctx, key);
                case REQUESTS -> RequestsScreen.handleKey(ctx, key);
                case LOGS -> LogsScreen.handleKey(ctx, key);
                case PATIENTS -> PatientsScreen.handleKey(ctx, key);
                case EMPLOYEES -> EmployeesScreen.handleKey(ctx, key);
                case SYNC -> SyncScreen.handleKey(ctx, key);
                default -> {
                }
            }
        } catch (Exception e) {
            shell.showError(e.getMessage());
            Logs.error("TUI action failed", e);
        }
    }

    private UpdateResult<? extends Model> updateOverlay(KeyPressMessage message, String key) {
        if ("q".equals(key)) { openRequests(); return UpdateResult.from(shell); }
        if ("esc".equals(key)) {
            shell.closeOverlay();
            return UpdateResult.from(shell);
        }
        if (shell.overlay == LocarisTui.Overlay.MISSING
                && ("left".equals(key) || "right".equals(key) || "tab".equals(key))) {
            shell.missingTab = 1 - shell.missingTab;
            shell.tableCursor = 0;
            if (tables.table() != null) tables.table().setCursor(0);
            return UpdateResult.from(shell);
        }
        if ("up".equals(key)) {
            shell.moveTable(-1);
            return UpdateResult.from(shell);
        }
        if ("down".equals(key)) {
            shell.moveTable(1);
            return UpdateResult.from(shell);
        }
        try {
            if (shell.overlay == LocarisTui.Overlay.MISSING) MissingScreen.handleKey(ctx, key);
            else if (shell.overlay == LocarisTui.Overlay.REQUESTS) RequestsScreen.handleKey(ctx, key);
            else if (shell.overlay == LocarisTui.Overlay.CANDIDATES) CandidatesScreen.handleKey(ctx, key);
            else InboxScreen.handleKey(ctx, key);
        } catch (Exception error) {
            shell.showError(error.getMessage());
            Logs.error("Overlay action failed", error);
        }
        return UpdateResult.from(shell);
    }

    private void openMissingDashboard() {
        if (!Capability.HANDLE_MISSING.allows(shell.user)) return;
        try {
            shell.backend().missing().applyLifecycle();
        } catch (Exception error) {
            shell.showError(error.getMessage());
            Logs.error("Missing lifecycle refresh failed", error);
        }
        shell.clearForm();
        shell.overlay = LocarisTui.Overlay.MISSING;
        shell.missingTab = 0;
        shell.contentZone = true;
        shell.queryFocused = false;
        shell.queryInput.blur();
        shell.tableFocused = true;
        shell.tableCursor = 0;
    }

    private void openInbox() {
        shell.clearForm();
        shell.overlay = LocarisTui.Overlay.INBOX;
        shell.contentZone = true;
        shell.queryFocused = false;
        shell.queryInput.blur();
        shell.tableFocused = true;
        shell.tableCursor = 0;
    }

    void refreshQueueQuietly() {
        try {
            shell.backend().requests().refresh();
        } catch (Exception error) {
            shell.showError(error.getMessage());
            Logs.error("Request queue refresh failed", error);
        }
    }

    private void openRequests() {
        refreshQueueQuietly();
        shell.clearForm();
        shell.overlay = LocarisTui.Overlay.REQUESTS;
        shell.contentZone = true;
        shell.queryFocused = false;
        shell.queryInput.blur();
        shell.tableFocused = true;
        shell.tableCursor = 0;
    }

    private void openCandidates() {
        if (!Capability.ARCHIVE.allows(shell.user)) return;
        try {
            shell.backend().requests().refresh();
        } catch (Exception error) {
            shell.showError(error.getMessage());
            Logs.error("Archive candidate refresh failed", error);
        }
        shell.clearForm();
        shell.overlay = LocarisTui.Overlay.CANDIDATES;
        shell.candidateSelection.clear();
        shell.contentZone = true;
        shell.queryFocused = false;
        shell.queryInput.blur();
        shell.tableFocused = true;
        shell.tableCursor = 0;
    }

    private void submitForm() {
        try {
            String[] values = LocarisTui.values(shell.forms.fields());
            switch (shell.forms.kind()) {
                case PATIENT -> PatientForm.submit(ctx, values);
                case SHELF -> ShelfForm.submit(ctx, values);
                case CHECKOUT, RETURN, TRANSFER -> CirculationScreen.submit(ctx, values);
                case EMPLOYEE -> EmployeeForm.submit(ctx, values);
                case POLICY -> PolicyForm.submit(ctx, values);
                case REQUEST -> RequestForm.submit(ctx, values);
                case RELEASE -> ReleaseForm.submit(ctx, values);
                default -> {
                }
            }
        } catch (Exception e) {
            shell.showError(e.getMessage());
            Logs.error("Form submission failed", e);
        }
    }
}
