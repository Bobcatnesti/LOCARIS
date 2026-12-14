package com.locaris.tui.forms;

import com.locaris.tui.LocarisTui;
import com.locaris.tui.TuiStyles;
import com.williamcallahan.tui4j.compat.bubbles.textinput.TextInput;
import com.williamcallahan.tui4j.compat.lipgloss.Style;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared form state + rendering (extracted from LocarisTui, Problem 1
 * A5b): field creation, focus movement, dirty tracking, titles, and
 * the form body. Submit dispatch and per-form starters stay in the
 * shell until A6; this engine owns only presentation state for forms.
 */
public final class FormEngine {
    private List<TextInput> fields = new ArrayList<>();
    private List<String> labels = new ArrayList<>();
    private List<String> initials = new ArrayList<>();
    private int focus;
    private LocarisTui.FormKind kind = LocarisTui.FormKind.NONE;
    private String editingId = "";

    /** One configured text input (same setup the shell used for auth/query inputs). */
    public static TextInput newInput(String placeholder, int width) {
        TextInput input = new TextInput();
        input.setPrompt("› ");
        input.setPlaceholder(placeholder);
        input.setWidth(Math.min(44, Math.max(24, width / 3)));
        input.setCharLimit(120);
        input.setPromptStyle(Style.newStyle().foreground(TuiStyles.ACCENT));
        input.setTextStyle(TuiStyles.NORMAL.copy());
        input.cursor().setStyle(TuiStyles.TITLE.copy());
        // Default blinking block cursor (Bubbles default): blink ticks are
        // forwarded to the focused input in update().
        return input;
    }

    public void open(LocarisTui.FormKind kind, List<String> labels, List<String> placeholders,
                     List<String> values, int width) {
        this.kind = kind;
        this.labels = new ArrayList<>(labels);
        this.fields = new ArrayList<>();
        for (int i = 0; i < labels.size(); i++) {
            TextInput input = newInput(placeholders.get(i), width);
            input.setValue(values.get(i));
            if ((kind == LocarisTui.FormKind.CHECKOUT && i == 4)
                    || (kind == LocarisTui.FormKind.PATIENT && i == 1)) {
                input.setCharLimit(10);
            }
            fields.add(input);
        }
        this.focus = 0;
        this.initials = new ArrayList<>(values);
        focusField(0);
    }

    public void focusField(int index) {
        if (fields.isEmpty()) {
            return;
        }
        focus = wrap(index, fields.size());
        for (int i = 0; i < fields.size(); i++) {
            if (i == focus) {
                fields.get(i).focus();
                fields.get(i).setPromptStyle(Style.newStyle().foreground(TuiStyles.ACCENT));
                fields.get(i).setTextStyle(TuiStyles.SELECTED.copy());
            } else {
                fields.get(i).blur();
                fields.get(i).setPromptStyle(Style.newStyle().foreground(TuiStyles.DIM));
                fields.get(i).setTextStyle(TuiStyles.NORMAL.copy());
            }
        }
    }

    public boolean isDirty() {
        if (fields.size() != initials.size()) {
            return false;
        }
        for (int i = 0; i < fields.size(); i++) {
            if (!fields.get(i).value().equals(initials.get(i))) {
                return true;
            }
        }
        return false;
    }

    public void clear() {
        kind = LocarisTui.FormKind.NONE;
        editingId = "";
        fields = new ArrayList<>();
        labels = new ArrayList<>();
        initials = new ArrayList<>();
        focus = 0;
    }

    public String[] values() {
        String[] values = new String[fields.size()];
        for (int i = 0; i < fields.size(); i++) {
            values[i] = fields.get(i).value().trim();
        }
        return values;
    }

    public String title() {
        return switch (kind) {
            case PATIENT -> editingId.isBlank() ? "Add patient and folder" : "Edit patient and folder";
            case SHELF -> editingId.isBlank() ? "Add shelf" : "Edit shelf thresholds";
            case CHECKOUT -> "Check out";
            case RETURN -> "Return";
            case TRANSFER -> "Ward transfer";
            case EMPLOYEE -> editingId.isBlank() ? "Add employee" : "Edit / verify employee";
            case POLICY -> "Operational policies";
            case REQUEST -> "New folder request";
            case RELEASE -> "Release reservation hold";
            default -> "Form";
        };
    }

    public String render() {
        StringBuilder body = new StringBuilder(TuiStyles.NORMAL.render(title())).append("\n\n");
        for (int i = 0; i < fields.size(); i++) {
            body.append(TuiStyles.LABEL.render(String.format("%-18s", labels.get(i))))
                    .append(TuiStyles.tintPlaceholder(fields.get(i).view())).append("\n");
        }
        body.append("\n").append(TuiStyles.keyHints("↑↓ move between fields  Enter confirm  Esc cancel"));
        return body.toString();
    }

    public List<TextInput> fields() {
        return fields;
    }

    public List<String> labels() {
        return labels;
    }

    public List<String> initials() {
        return initials;
    }

    public int focus() {
        return focus;
    }

    public void setFocus(int focus) {
        this.focus = focus;
    }

    public LocarisTui.FormKind kind() {
        return kind;
    }

    public void setKind(LocarisTui.FormKind kind) {
        this.kind = kind;
    }

    public String editingId() {
        return editingId;
    }

    public void setEditingId(String editingId) {
        this.editingId = editingId;
    }

    private static int wrap(int value, int size) {
        return (value % size + size) % size;
    }
}
