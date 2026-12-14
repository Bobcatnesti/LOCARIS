package com.locaris.tui.forms;

import com.locaris.identity.Roles;
import com.locaris.models.Shelf;
import com.locaris.services.PolicyService;
import com.locaris.tui.LocarisTui;
import com.locaris.tui.ScreenContext;
import com.locaris.utils.Validation;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/** Shelf form (extracted from LocarisTui, Problem 1 A6c). */
public final class ShelfForm {
    private ShelfForm() {
    }

    public static void start(ScreenContext ctx, Shelf shelf) {
        if (!Roles.canManageFolders(ctx.user())) {
            if (ctx.forms().kind() != LocarisTui.FormKind.NONE) {
                ctx.clearForm();
            }
            ctx.showError("Administrator, Records Officer, or Clerk access is required "
                    + "to manage patients, folders, and shelves.");
            return;
        }
        ctx.forms().setKind(LocarisTui.FormKind.SHELF);
        ctx.forms().setEditingId(shelf == null ? "" : shelf.id());
        PolicyService.Policies current = ctx.backend().policies().loadOrDefaults();
        List<String> labels = List.of("Shelf code", "Cramped from", "Full at");
        List<String> placeholders = List.of("e.g. A-01", String.valueOf(current.defaultCrampedAt()),
                String.valueOf(current.defaultFullAt()));
        List<String> values = shelf == null
                ? List.of("", String.valueOf(current.defaultCrampedAt()), String.valueOf(current.defaultFullAt()))
                : List.of(shelf.code(), String.valueOf(shelf.crampedAt()), String.valueOf(shelf.fullAt()));
        ctx.createFields(labels, placeholders, values);
    }

    public static void submit(ScreenContext ctx, String[] values) throws IOException {
        int cramped = Validation.positiveInt(values[1], "Cramped from");
        int full = Validation.positiveInt(values[2], "Full at");
        String username = ctx.user().username();
        if (ctx.forms().editingId().isBlank()) {
            ctx.backend().shelves().create(values[0], cramped, full, username);
            ctx.showSuccess("Shelf " + values[0].toUpperCase(Locale.ROOT) + " added.");
        } else {
            Shelf existing = ctx.backend().shelves().list().stream()
                    .filter(s -> s.id().equals(ctx.forms().editingId())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Shelf no longer exists."));
            String code = Validation.required(values[0], "Shelf code").toUpperCase(Locale.ROOT);
            if (!existing.code().trim().equalsIgnoreCase(code)) {
                throw new IllegalArgumentException("Shelf code cannot be changed here; edit only the thresholds.");
            }
            ctx.backend().shelves().update(existing.withThresholds(cramped, full), username);
            ctx.showSuccess("Shelf thresholds updated.");
        }
        ctx.clearForm();
    }
}
