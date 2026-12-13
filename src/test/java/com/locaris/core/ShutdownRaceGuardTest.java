package com.locaris.core;

import com.locaris.modules.LocarisApplication;
import org.junit.jupiter.api.Test;

import java.util.concurrent.RejectedExecutionException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The guard in {@link LocarisApplication} must suppress only the tui4j
 * shutdown race (a {@code RejectedExecutionException} raised from
 * {@code CommandExecutor} while the JLine pump delivers a late resize),
 * never genuine failures.
 */
class ShutdownRaceGuardTest {
    private static RejectedExecutionException rejectedFromCommandExecutor() {
        RejectedExecutionException error = new RejectedExecutionException("executor shut down");
        error.setStackTrace(new StackTraceElement[]{
                new StackTraceElement("java.base/java.util.concurrent.ThreadPerTaskExecutor",
                        "ensureNotShutdown", "ThreadPerTaskExecutor.java", 107),
                new StackTraceElement("com.williamcallahan.tui4j.runtime.CommandExecutor",
                        "executeIfPresent", "CommandExecutor.java", 45),
                new StackTraceElement("com.williamcallahan.tui4j.compat.bubbletea.ProgramSignals",
                        "lambda$registerResize$4", "ProgramSignals.java", 110),
        });
        return error;
    }

    @Test
    void recognizesTheShutdownRace() {
        assertTrue(LocarisApplication.isBenignCommandExecutorShutdownRace(rejectedFromCommandExecutor()));
    }

    @Test
    void recognizesTheRaceWhenWrapped() {
        assertTrue(LocarisApplication.isBenignCommandExecutorShutdownRace(
                new IllegalStateException("resize during shutdown", rejectedFromCommandExecutor())));
    }

    @Test
    void rejectionFromElsewhereIsNotSuppressed() {
        RejectedExecutionException error = new RejectedExecutionException("other pool");
        error.setStackTrace(new StackTraceElement[]{
                new StackTraceElement("com.example.SomePool", "submit", "SomePool.java", 1),
        });
        assertFalse(LocarisApplication.isBenignCommandExecutorShutdownRace(error));
    }

    @Test
    void otherFailuresFromCommandExecutorAreNotSuppressed() {
        IllegalStateException error = new IllegalStateException("real bug");
        error.setStackTrace(new StackTraceElement[]{
                new StackTraceElement("com.williamcallahan.tui4j.runtime.CommandExecutor",
                        "executeIfPresent", "CommandExecutor.java", 45),
        });
        assertFalse(LocarisApplication.isBenignCommandExecutorShutdownRace(error));
    }

    @Test
    void nullIsNotSuppressed() {
        assertFalse(LocarisApplication.isBenignCommandExecutorShutdownRace(null));
    }
}
