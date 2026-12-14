package com.locaris.tui.forms;

import com.locaris.services.PolicyService;
import com.locaris.tui.LocarisTui;
import com.locaris.tui.ScreenContext;
import com.locaris.utils.Validation;

import java.io.IOException;
import java.util.List;

/** Operational-policies form (extracted from LocarisTui, Problem 1 A6c). */
public final class PolicyForm {
    private PolicyForm() {
    }

    /** Reachable only via alt+p, which altAllowed gates to Administrator/Records Officer before any discard prompt. */
    public static void open(ScreenContext ctx) {
        ctx.enterContent();
        start(ctx);
    }

    public static void start(ScreenContext ctx) {
        PolicyService.Policies current = ctx.backend().policies().loadOrDefaults();
        ctx.forms().setKind(LocarisTui.FormKind.POLICY);
        ctx.forms().setEditingId("");
        ctx.createFields(
                List.of("Awaiting confirmation (days)", "Missing after (days)", "Claim validity (days)",
                        "Archive inactive (months)", "Reservation hold (hours)", "Reminder cooldown (hours)",
                        "Default cramped at", "Default full at", "Loan period (days)"),
                List.of("3", "7", "7", "6", "24", "24", "50", "60", "3"),
                List.of(String.valueOf(current.awaitingConfirmationDays()), String.valueOf(current.missingAfterDays()),
                        String.valueOf(current.claimValidityDays()), String.valueOf(current.archiveInactiveMonths()),
                        String.valueOf(current.reservationHoldHours()), String.valueOf(current.reminderCooldownHours()),
                        String.valueOf(current.defaultCrampedAt()), String.valueOf(current.defaultFullAt()),
                        String.valueOf(current.loanDays())));
    }

    public static void submit(ScreenContext ctx, String[] values) throws IOException {
        PolicyService.Policies requested = new PolicyService.Policies(
                Validation.positiveInt(values[0], "Awaiting confirmation days"),
                Validation.positiveInt(values[1], "Missing after days"),
                Validation.positiveInt(values[2], "Claim validity days"),
                Validation.positiveInt(values[3], "Archive inactive months"),
                Validation.positiveInt(values[4], "Reservation hold hours"),
                Validation.positiveInt(values[5], "Reminder cooldown hours"),
                Validation.positiveInt(values[6], "Default cramped at"),
                Validation.positiveInt(values[7], "Default full at"),
                Validation.positiveInt(values[8], "Loan period days"));
        ctx.backend().policies().update(ctx.user(), requested);
        ctx.showSuccess("Operational policies updated.");
        ctx.clearForm();
    }
}
