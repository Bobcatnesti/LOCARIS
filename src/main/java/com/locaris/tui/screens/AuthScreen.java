package com.locaris.tui.screens;

import com.locaris.identity.Roles;
import com.locaris.models.Employee;
import com.locaris.modules.Logs;
import com.locaris.tui.ScreenContext;
import com.locaris.tui.TuiRender;
import com.locaris.tui.TuiStyles;
import com.locaris.tui.forms.FormEngine;
import com.williamcallahan.tui4j.compat.bubbletea.KeyPressMessage;
import com.williamcallahan.tui4j.compat.bubbletea.QuitMessage;
import com.williamcallahan.tui4j.compat.bubbletea.UpdateResult;
import com.williamcallahan.tui4j.compat.bubbles.textinput.EchoMode;
import com.williamcallahan.tui4j.compat.bubbles.textinput.TextInput;
import com.williamcallahan.tui4j.compat.lipgloss.Style;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Sign-in / register / recover screen (extracted from LocarisTui,
 * Problem 1 A6b): owns auth view state and inputs; login completion
 * is handed back to the shell via the context.
 */
public final class AuthScreen {
    public enum AuthView { LOGIN, REGISTER, RECOVER }

    private AuthView view = AuthView.LOGIN;
    private TextInput[] inputs = new TextInput[0];
    private int focus;

    public void show(AuthView next, int width) {
        view = next;
        List<String> placeholders = switch (next) {
            case LOGIN -> List.of("username", "password");
            case REGISTER -> List.of("username", "display name", "role (Clerk or Receptionist)", "password (8+ chars)", "recovery code (8+ chars)");
            case RECOVER -> List.of("username", "recovery code", "new password (8+ chars)", "new recovery code (8+ chars)");
        };
        inputs = new TextInput[placeholders.size()];
        for (int i = 0; i < placeholders.size(); i++) {
            inputs[i] = FormEngine.newInput(placeholders.get(i), width);
            if ((next == AuthView.LOGIN && i == 1) || (next == AuthView.REGISTER && i == 3)
                    || (next == AuthView.RECOVER && (i == 2 || i == 3))) {
                inputs[i].setEchoMode(EchoMode.EchoPassword);
                inputs[i].setEchoCharacter('•');
            }
        }
        focus = 0;
        focusTo(0);
    }

    public TextInput focused() {
        return inputs.length == 0 ? null : inputs[focus];
    }

    public void resize(int width) {
        for (TextInput input : inputs) {
            input.setWidth(Math.min(44, Math.max(24, width / 3)));
        }
    }

    public UpdateResult<?> update(ScreenContext ctx, KeyPressMessage message, String key) {
        if ("esc".equals(key)) {
            if (view != AuthView.LOGIN) {
                show(AuthView.LOGIN, ctx.width());
                ctx.clearNotice();
                return UpdateResult.from(ctx.model());
            }
            return UpdateResult.from(ctx.model(), QuitMessage::new);
        }
        if ("ctrl+r".equals(key)) {
            show(AuthView.REGISTER, ctx.width());
            ctx.clearNotice();
            return UpdateResult.from(ctx.model());
        }
        if ("ctrl+f".equals(key)) {
            show(AuthView.RECOVER, ctx.width());
            ctx.clearNotice();
            return UpdateResult.from(ctx.model());
        }
        if ("ctrl+l".equals(key)) {
            show(AuthView.LOGIN, ctx.width());
            ctx.clearNotice();
            return UpdateResult.from(ctx.model());
        }
        if ("down".equals(key)) {
            focusTo(focus + 1);
            return UpdateResult.from(ctx.model());
        }
        if ("up".equals(key)) {
            focusTo(focus - 1);
            return UpdateResult.from(ctx.model());
        }
        if ("tab".equals(key) || "shift+tab".equals(key)) {
            focusTo(focus + ("shift+tab".equals(key) ? -1 : 1));
            return UpdateResult.from(ctx.model());
        }
        if ("enter".equals(key)) {
            if (focus < inputs.length - 1) {
                focusTo(focus + 1);
                return UpdateResult.from(ctx.model());
            }
            submit(ctx);
            return UpdateResult.from(ctx.model());
        }
        // Alt-modified rune keys are shortcuts, never typed text: tui4j's
        // TextInput would otherwise insert the rune (e.g. Alt+Q would
        // append 'q' to the password). Swallow only those: TextInput's own
        // Alt bindings (tui4j textinput Keys defaults) and Ctrl+Alt/AltGr
        // rune combos (key string contains "ctrl+") must reach the focused
        // input, as must non-rune Alt keys, which carry no runes.
        char[] runes = message.runes();
        Set<String> textInputAltBindings = Set.of(
                "alt+backspace", "alt+delete", "alt+d", "alt+f", "alt+b", "alt+left", "alt+right");
        if (message.alt()
                && runes != null
                && runes.length > 0
                && !key.contains("ctrl+")
                && !textInputAltBindings.contains(key)) {
            return UpdateResult.from(ctx.model());
        }
        try {
            return UpdateResult.from(ctx.model(), inputs[focus].update(message).command());
        } catch (Exception error) {
            ctx.showError(error.getMessage());
            Logs.error("Sign-in input update failed", error);
            return UpdateResult.from(ctx.model());
        }
    }

    private void submit(ScreenContext ctx) {
        try {
            String[] values = new String[inputs.length];
            for (int i = 0; i < inputs.length; i++) {
                values[i] = inputs[i].value().trim();
            }
            if (view == AuthView.LOGIN) {
                Optional<Employee> result = ctx.backend().authentication().authenticate(values[0], values[1]);
                if (result.isEmpty()) throw new IllegalArgumentException("Invalid username or password.");
                ctx.loginAs(result.get());
            } else if (view == AuthView.REGISTER) {
                if (Roles.requiresVerification(values[2])) {
                    throw new IllegalArgumentException(
                            "Doctor and nurse accounts are created by an administrator after hospital ID verification.");
                }
                ctx.backend().authentication().register(values[0], values[1], values[2], values[3], values[4]);
                show(AuthView.LOGIN, ctx.width());
                ctx.showSuccess("Account created. Pending administrator activation before sign-in.");
            } else {
                ctx.backend().authentication().recover(values[0], values[1], values[2], values[3]);
                show(AuthView.LOGIN, ctx.width());
                ctx.showSuccess("Password and recovery code updated. Sign in again.");
            }
        } catch (Exception e) {
            ctx.showError(e.getMessage());
            Logs.error("Authentication action failed", e);
        }
    }

    private void focusTo(int index) {
        if (inputs.length == 0) {
            return;
        }
        focus = wrap(index, inputs.length);
        for (int i = 0; i < inputs.length; i++) {
            if (i == focus) {
                inputs[i].focus();
                inputs[i].setPromptStyle(Style.newStyle().foreground(TuiStyles.ACCENT));
                inputs[i].setTextStyle(TuiStyles.NORMAL.copy());
            } else {
                inputs[i].blur();
                inputs[i].setPromptStyle(Style.newStyle().foreground(TuiStyles.DIM));
                // Keep entered text in the normal foreground so it does not
                // look like gray placeholder text once the field loses focus.
                inputs[i].setTextStyle(TuiStyles.NORMAL.copy());
            }
        }
    }

    public String view(ScreenContext ctx) {
        String title = switch (view) {
            case LOGIN -> "Sign in";
            case REGISTER -> "Create account";
            case RECOVER -> "Recover account";
        };
        StringBuilder body = new StringBuilder();
        body.append(TuiStyles.TITLE.render("LOCARIS")).append("\n")
                .append(TuiStyles.SUBTITLE.render(ctx.modeLabel() + " · records room workstation")).append("\n\n")
                .append(TuiStyles.HEADING.render(title.toUpperCase(Locale.ROOT))).append("\n\n");
        for (TextInput input : inputs) {
            body.append(TuiStyles.tintPlaceholder(input.view())).append("\n");
        }
        body.append("\n").append(TuiStyles.keyHints("↑↓/Tab cycle  Enter confirm  Ctrl+R register  Ctrl+F recover  Esc back/quit"));
        if (view != AuthView.RECOVER) {
            body.append("\n").append(TuiStyles.HELP.render(
                    "New accounts need administrator activation before sign-in."));
        }
        if (!ctx.noticeText().isBlank()) {
            body.append("\n\n").append(ctx.noticeStyle().render(ctx.noticeText()));
        }
        Style style = Style.newStyle().border(com.williamcallahan.tui4j.compat.lipgloss.border.StandardBorder.NormalBorder,
                        true, true, true, true).borderForeground(TuiStyles.ACCENT).padding(1, 2);
        int innerWidth = Math.max(1, ctx.width() - style.getHorizontalFrameSize());
        int innerHeight = Math.max(1, ctx.height() - style.getVerticalFrameSize());
        int bodyLines = body.toString().split("\\R", -1).length;
        for (int i = bodyLines; i < innerHeight; i++) {
            body.append("\n").append(" ".repeat(innerWidth));
        }
        return TuiRender.renderFullWidth(style, body.toString(), ctx.width());
    }

    private static int wrap(int value, int size) {
        return (value % size + size) % size;
    }
}
