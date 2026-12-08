package com.locaris.models;

public record DashboardStats(
        int patients,
        int folders,
        int availableShelves,
        int borrowed,
        int overdue,
        int missing,
        int archived
) {
}
