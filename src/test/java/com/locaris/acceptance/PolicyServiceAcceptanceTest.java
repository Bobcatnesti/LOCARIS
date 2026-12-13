package com.locaris.acceptance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.locaris.storage.RecordStore;
import com.locaris.identity.Roles;
import com.locaris.models.Employee;
import com.locaris.modules.Logs;
import com.locaris.modules.Storage;
import com.locaris.services.PolicyService;
import com.locaris.services.PolicyService.Policies;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PolicyServiceAcceptanceTest {
    @TempDir
    Path dataDir;

    /** Delegates everything to a local Storage but inherits the null pathStamp (remote-like). */
    private static final class UnstampedStore implements RecordStore {
        private final Storage delegate;

        UnstampedStore(Storage delegate) {
            this.delegate = delegate;
        }

        @Override
        public <T> List<T> readList(String filename, Class<T> type) throws IOException {
            return delegate.readList(filename, type);
        }

        @Override
        public <T> void writeList(String filename, List<T> records) throws IOException {
            delegate.writeList(filename, records);
        }

        @Override
        public void appendEvent(java.util.Map<String, String> event) throws IOException {
            delegate.appendEvent(event);
        }

        @Override
        public String recordStamp(String filename) {
            return delegate.recordStamp(filename);
        }

        @Override
        public JsonNode readJson(Path path) throws IOException {
            return delegate.readJson(path);
        }

        @Override
        public void writeJson(Path path, JsonNode data) throws IOException {
            delegate.writeJson(path, data);
        }

        @Override
        public Path resolvePath(String directory, String filename) {
            return delegate.resolvePath(directory, filename);
        }

        @Override
        public ObjectMapper mapper() {
            return delegate.mapper();
        }
        // pathStamp intentionally not overridden: default null = do not cache.
    }

    @Test
    void unstampedStoreNeverServesStalePolicyCache() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            PolicyService direct = new PolicyService(world.storage, world.clock);
            assertEquals(3, direct.load().loanDays());

            PolicyService remoteView = new PolicyService(new UnstampedStore(world.storage), world.clock);
            assertEquals(3, remoteView.load().loanDays());

            direct.update(admin, new Policies(3, 7, 7, 6, 24, 24, 50, 60, 9));
            assertEquals(9, remoteView.load().loanDays(),
                    "An unstamped (remote) store must re-read policies, never serve a stale cache");
        }
    }

    @Test
    void emptyPolicyFileIsRecreatedWithDocumentedDefaults() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            PolicyService policies = new PolicyService(world.storage, world.clock);

            Policies loaded = policies.load();

            assertEquals(new Policies(3, 7, 7, 6, 24, 24, 50, 60), loaded);
            JsonNode written = world.storage.read(world.storage.getPath("config", PolicyService.FILE));
            assertEquals(3, written.get("awaitingConfirmationDays").asInt());
            assertEquals(60, written.get("defaultFullAt").asInt());
        }
    }

    @Test
    void invalidOrPartialPolicyFileIsRepairedInsteadOfBlockingStartup() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Path file = world.storage.getPath("config", PolicyService.FILE);
            Files.writeString(file, "{\"awaitingConfirmationDays\":\"many\",\"missingAfterDays\":2}");
            PolicyService policies = new PolicyService(world.storage, world.clock);

            Policies loaded = policies.load();

            assertEquals(policies.defaults(), loaded);
            assertEquals(7, world.storage.read(file).get("missingAfterDays").asInt());

            Files.writeString(file, "not json at all");
            assertEquals(policies.defaults(), policies.load());
        }
    }

    @Test
    void adminAndRecordsOfficerCanUpdateAndEveryChangeIsAudited() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            Employee officer = world.employees.create(admin, "officer.one", "Officer One",
                    Roles.RECORDS_OFFICER, "H-7001", "Records", "", "officer123", "recover123");
            PolicyService policies = new PolicyService(world.storage, world.clock);

            Policies updated = policies.update(officer, new Policies(3, 8, 7, 9, 48, 24, 50, 60));

            assertEquals(9, policies.load().archiveInactiveMonths());
            assertEquals(48, updated.reservationHoldHours());
            List<JsonNode> events = world.storage.readEvents().stream()
                    .filter(event -> "POLICY_UPDATED".equals(event.path("action").asText()))
                    .toList();
            assertEquals(3, events.size(), "Only the changed values should be audited.");
            assertTrue(events.stream().anyMatch(event -> "missingAfterDays".equals(event.path("policy").asText())
                    && "7".equals(event.path("oldValue").asText())
                    && "8".equals(event.path("newValue").asText())
                    && "officer.one".equals(event.path("actor").asText())
                    && "2026-01-05T09:00:00Z".equals(event.path("at").asText())));
            assertTrue(events.stream().anyMatch(event -> "archiveInactiveMonths".equals(event.path("policy").asText())
                    && "6".equals(event.path("oldValue").asText())
                    && "9".equals(event.path("newValue").asText())
                    && "officer.one".equals(event.path("actor").asText())
                    && "2026-01-05T09:00:00Z".equals(event.path("at").asText())));
            assertTrue(events.stream().anyMatch(event -> "reservationHoldHours".equals(event.path("policy").asText())
                    && "24".equals(event.path("oldValue").asText())
                    && "48".equals(event.path("newValue").asText())));
        }
    }

    @Test
    void clerkCannotChangePoliciesAndInvalidValuesAreRejected() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            Employee clerk = world.employees.create(admin, "clerk.one", "Clerk One", Roles.CLERK,
                    "H-7002", "Front desk", "", "clerk1234", "recover123");
            PolicyService policies = new PolicyService(world.storage, world.clock);

            assertThrows(SecurityException.class,
                    () -> policies.update(clerk, new Policies(3, 7, 7, 6, 24, 24, 50, 60)));
            assertThrows(IllegalArgumentException.class,
                    () -> policies.update(admin, new Policies(7, 7, 7, 6, 24, 24, 50, 60)));
            assertEquals(policies.defaults(), policies.load());

            Policies current = policies.load();
            assertEquals(3, current.awaitingConfirmationDays());
            assertEquals(7, current.missingAfterDays(),
                    "Rejected policy edits must leave the stored values untouched.");
        }
    }

    @Test
    void rangeInvalidValueFallsBackPerFieldInsteadOfResettingAll() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            PolicyService policies = new PolicyService(world.storage, world.clock);
            policies.update(admin, new Policies(3, 7, 7, 12, 24, 24, 50, 60, 5));
            Path file = world.storage.getPath("config", PolicyService.FILE);

            String json = Files.readString(file).replaceAll("\"loanDays\"\\s*:\\s*5", "\"loanDays\" : 0");
            Files.writeString(file, json);
            Policies loaded = policies.load();
            assertEquals(3, loaded.loanDays(), "Out-of-range loanDays falls back to its default.");
            assertEquals(12, loaded.archiveInactiveMonths(), "Other custom policies must survive.");

            policies.update(admin, new Policies(3, 7, 7, 12, 24, 24, 50, 60, 5));
            json = Files.readString(file).replaceAll("\"missingAfterDays\"\\s*:\\s*7", "\"missingAfterDays\" : 2");
            Files.writeString(file, json);
            loaded = policies.load();
            assertEquals(7, loaded.missingAfterDays(), "Conflicting missing-after falls back to its default.");
            assertEquals(12, loaded.archiveInactiveMonths(), "Cross-field repair must keep other customs.");
        }
    }

    @Test
    void demotedOfficerSnapshotCanNoLongerUpdatePolicies() throws Exception {
        try (TestWorld world = new TestWorld(dataDir)) {
            Employee admin = world.bootstrapAdmin();
            Employee officer = world.employees.create(admin, "officer.two", "Officer Two",
                    Roles.RECORDS_OFFICER, "H-7101", "Records", "", "officer123", "recover123");
            world.employees.update(admin, officer.id(), "Officer Two", Roles.CLERK,
                    "H-7101", "Records", "", true);
            PolicyService policies = new PolicyService(world.storage, world.clock);

            // The officer snapshot still says Records Officer, but the stored
            // account is now a clerk, so policy edits must be refused.
            assertThrows(SecurityException.class,
                    () -> policies.update(officer, new Policies(3, 8, 7, 6, 24, 24, 50, 60)));
            assertEquals(policies.defaults(), policies.load());
        }
    }

    @Test
    void loadOrDefaultsLogsFailureAndReturnsDefaults() throws Exception {
        Storage broken = new Storage(dataDir) {
            @Override
            public synchronized ObjectNode readObject(Path path) throws IOException {
                throw new IOException("simulated unreadable policies");
            }

            @Override
            public synchronized void write(Path path, JsonNode data) throws IOException {
                throw new IOException("simulated unwritable policies");
            }
        };
        PolicyService policies = new PolicyService(broken);

        Path logFile = dataDir.resolve("logs/load-or-defaults-test.log");
        Logs.initialize(logFile);
        Policies loaded;
        try {
            loaded = policies.loadOrDefaults();
        } finally {
            Logs.close();
        }

        assertEquals(policies.defaults(), loaded,
                "Render paths must still get defaults when config IO fails.");
        String log = Files.readString(logFile);
        assertTrue(log.contains("Failed to load policies; using defaults"), log);
        assertTrue(log.contains("simulated unwritable policies"), log);
    }
}
