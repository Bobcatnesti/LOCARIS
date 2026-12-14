package com.locaris.tui;

import com.locaris.models.Employee;
import com.locaris.models.FolderRecord;
import com.locaris.models.FolderRequest;
import com.locaris.models.FolderStatus;
import com.locaris.models.LogEntry;
import com.locaris.models.Notification;
import com.locaris.models.Patient;
import com.locaris.models.Shelf;
import com.locaris.modules.NodeBackend;
import com.locaris.modules.Storage;
import com.locaris.services.CirculationService;
import com.locaris.services.MissingService;
import com.locaris.services.PolicyService;
import com.locaris.services.ShelfService;
import com.locaris.tui.screens.MissingScreen;
import com.locaris.tui.screens.RequestsScreen;
import com.williamcallahan.tui4j.compat.bubbles.table.Column;
import com.williamcallahan.tui4j.compat.bubbles.table.Row;
import com.williamcallahan.tui4j.compat.bubbles.table.Styles;
import com.williamcallahan.tui4j.compat.bubbles.table.Table;
import com.williamcallahan.tui4j.compat.lipgloss.Style;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Table building + stamp cache (extracted from LocarisTui, Problem 1
 * A7): row/column construction for every screen and overlay, the
 * stamp-validated cache, find/search filtering, patient-name lookups,
 * and post-layout status coloring. Presentation state (cursor, width,
 * query) is read from the shell through this same-package bridge;
 * record access goes through the node backend only.
 */
final class TableBuilder {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE;

    private final LocarisTui shell;
    private final ScreenContext ctx;
    private final NodeBackend backend;

    private Table table;
    private boolean tableBuiltThisPass;
    private Map<String, String> patientNamesCache;
    private List<FolderRecord> findFoldersCache;
    private String tableCacheKey;
    private List<Column> tableCacheColumns;
    private List<Row> tableCacheRows;
    private List<ShelfService.CapacityStatus> shelfStatuses;
    private List<ShelfService.CapacityStatus> tableCacheShelfStatuses;

    TableBuilder(LocarisTui shell, ScreenContext ctx) {
        this.shell = shell;
        this.ctx = ctx;
        this.backend = shell.backend();
    }

    Table table() {
        return table;
    }

    boolean tableBuiltThisPass() {
        return tableBuiltThisPass;
    }

    void beginPass() {
        tableBuiltThisPass = false;
    }

    List<?> currentRows() throws IOException {
        if (shell.overlay == LocarisTui.Overlay.MISSING) {
            return MissingScreen.rows(ctx);
        }
        if (shell.overlay == LocarisTui.Overlay.INBOX) {
            return backend.notifications().inbox(shell.user);
        }
        if (shell.overlay == LocarisTui.Overlay.REQUESTS) {
            return RequestsScreen.rows(ctx);
        }
        if (shell.overlay == LocarisTui.Overlay.CANDIDATES) {
            return backend.archive().candidates();
        }
        return switch (shell.currentScreenId()) {
            case FIND -> findFolders();
            case SHELVES -> backend.shelves().views();
            case ARCHIVE -> backend.archive().list().stream().filter(FolderRecord::archived).toList();
            case REQUESTS -> RequestsScreen.rows(ctx);
            case LOGS -> logEntries();
            case PATIENTS -> backend.patients().list();
            case EMPLOYEES -> backend.employees().list();
            case SYNC -> shell.syncProvider == null ? List.of() : shell.syncProvider.conflictedFiles();
            default -> List.of();
        };
    }

    void refreshTable() throws IOException {
        tableBuiltThisPass = true;
        // Row/column building dominates rendering at large data volumes and
        // the tall-terminal two-pass view builds the table twice per frame.
        // Cache the built rows keyed by shell.screen/shell.overlay/query plus every
        // record file's stamp; any service write changes a stamp and
        // invalidates. Table height/cursor are applied fresh per pass.
        String cacheKey = tableCacheKey();
        List<Column> columns = null;
        List<Row> rows = null;
        if (cacheKey != null && cacheKey.equals(tableCacheKey) && tableCacheRows != null) {
            columns = tableCacheColumns;
            rows = tableCacheRows;
            shelfStatuses = tableCacheShelfStatuses;
            table = makeTable(columns, rows);
            if (table != null) table.setCursor(Math.min(shell.tableCursor, Math.max(0, table.getRows().size() - 1)));
            return;
        }
        if (shell.overlay == LocarisTui.Overlay.MISSING) {
            List<MissingService.MissingView> viewList = MissingScreen.rows(ctx);
            List<Row> tableRows = viewList.stream().map(this::missingRow).toList();
            columns = fitColumns(List.of("FOLDER", " PATIENT", " SHELF", " HOLDER", " RUNNER", " DUE", " AGE", " CLAIM", " REMINDED"),
                    tableRows, new int[]{10, 11, 7, 10, 9, 9, 9, 10, 13});
            rows = tableRows;
        } else if (shell.overlay == LocarisTui.Overlay.INBOX) {
            List<Notification> notificationList = backend.notifications().inbox(shell.user);
            List<Row> tableRows = notificationList.stream().map(this::notificationRow).toList();
            columns = fitColumns(List.of("WHEN", " TYPE", " FOLDER", " MESSAGE", " STATE"),
                    tableRows, new int[]{16, 16, 9, 28, 7});
            rows = tableRows;
        } else if (shell.overlay == LocarisTui.Overlay.REQUESTS
                || (shell.currentScreenId() == ScreenId.REQUESTS && shell.overlay == LocarisTui.Overlay.NONE)) {
            List<FolderRequest> requestList = RequestsScreen.rows(ctx);
            List<Row> tableRows = requestList.stream().map(this::requestRow).toList();
            columns = fitColumns(List.of("PRIORITY", " FOLDER", " REQUESTER", " WARD", " STATUS", " HOLD", " CREATED"),
                    tableRows, new int[]{9, 10, 12, 10, 9, 13, 12});
            rows = tableRows;
        } else if (shell.overlay == LocarisTui.Overlay.CANDIDATES) {
            List<FolderRecord> folderList = backend.archive().candidates();
            List<Row> tableRows = folderList.stream().map(this::candidateRow).toList();
            columns = fitColumns(List.of("SELECT", " FOLDER", " PATIENT", " SHELF", " SLOT", " LAST ACTIVITY", " HOLDER", " REASON"),
                    tableRows, new int[]{6, 10, 12, 7, 6, 12, 10, 18});
            rows = tableRows;
        } else if (shell.currentScreenId() == ScreenId.FIND) {
            List<FolderRecord> folderList = findFolders();
            List<Row> tableRows = folderList.stream().map(this::folderRow).toList();
            columns = fitColumns(List.of("FOLDER", " PATIENT", " LOCATION", " STATUS", " HOLDER", " RUNNER"),
                    tableRows, new int[]{10, 13, 11, 9, 9, 9});
            rows = tableRows;
        } else if (shell.currentScreenId() == ScreenId.SHELVES) {
            List<ShelfService.ShelfView> views = backend.shelves().views();
            // Track each row's actual status so coloring follows the row,
            // not a status word appearing in the shelf code.
            shelfStatuses = views.stream().map(ShelfService.ShelfView::status).toList();
            columns = List.of(new Column("SHELF", 10), new Column("FOLDERS", 13), new Column("FILL", 26), new Column("STATUS", 16));
            rows = views.stream().map(this::shelfRow).toList();
        } else if (shell.currentScreenId() == ScreenId.ARCHIVE) {
            List<FolderRecord> folderList = backend.archive().list().stream().filter(FolderRecord::archived).toList();
            List<Row> tableRows = folderList.stream().map(this::archiveRow).toList();
            columns = fitColumns(List.of("FOLDER", " PATIENT", " BOX", " STATUS"),
                    tableRows, new int[]{10, 13, 9, 9});
            rows = tableRows;
        } else if (shell.currentScreenId() == ScreenId.PATIENTS) {
            List<Patient> patientList = backend.patients().list();
            List<FolderRecord> folders = backend.archive().list();
            Map<String, Long> folderCounts = new HashMap<>();
            for (FolderRecord folder : folders) folderCounts.merge(folder.patientId(), 1L, Long::sum);
            List<Row> tableRows = patientList.stream().map(patient -> new Row(
                    patient.patientNumber(), " " + patient.fullName(), " " + date(patient.dateOfBirth()),
                    " " + (patient.phone() == null || patient.phone().isBlank() ? "-" : patient.phone()),
                    " " + folderCounts.getOrDefault(patient.id(), 0L))).toList();
            columns = fitColumns(List.of("PATIENT NO", " FULL NAME", " DOB", " PHONE", " FOLDERS"),
                    tableRows, new int[]{12, 14, 8, 10, 9});
            rows = tableRows;
        } else if (shell.currentScreenId() == ScreenId.LOGS) {
            List<LogEntry> logEntries = logEntries();
            List<Row> tableRows = logEntries.stream().map(t -> new Row(
                    t.timestamp() == null ? "-" : t.timestamp().toString().replace('T', ' '),
                    " " + t.action(), " " + t.folderNumber(), " " + t.note())).toList();
            // Minimums sum to 48 (<= the 76 available at 80 columns) so
            // fitColumns can always shrink this table to fit narrow widths.
            columns = fitColumns(List.of("WHEN", " ACTION", " FOLDER", " DETAIL"),
                    tableRows, new int[]{12, 7, 8, 21});
            rows = tableRows;
        } else if (shell.currentScreenId() == ScreenId.EMPLOYEES) {
            List<Employee> employeeList = backend.employees().list();
            List<Row> tableRows = employeeList.stream().map(this::employeeRow).toList();
            columns = fitColumns(List.of("USERNAME", " FULL NAME", " ROLE", " HOSPITAL ID", " SCHEDULE", " STATUS"),
                    tableRows, new int[]{12, 16, 12, 12, 12, 10});
            rows = tableRows;
        }
        if (columns == null || rows == null) {
            // No table branch (folder-form screens): keep the previous table.
            return;
        }
        if (cacheKey != null) {
            tableCacheKey = cacheKey;
            tableCacheColumns = columns;
            tableCacheRows = rows;
            tableCacheShelfStatuses = shell.currentScreenId() == ScreenId.SHELVES && shell.overlay == LocarisTui.Overlay.NONE ? shelfStatuses : null;
            if (shell.currentScreenId() == ScreenId.SHELVES && shell.overlay == LocarisTui.Overlay.NONE) {
                // shelfStatuses already set by the shelf branch above.
            } else {
                shelfStatuses = null;
            }
        } else if (!(shell.currentScreenId() == ScreenId.SHELVES && shell.overlay == LocarisTui.Overlay.NONE)) {
            shelfStatuses = null;
        }
        table = makeTable(columns, rows);
        if (table != null) table.setCursor(Math.min(shell.tableCursor, Math.max(0, table.getRows().size() - 1)));
    }

    private String tableCacheKey() {
        StringBuilder stamps = new StringBuilder();
        for (String file : List.of(Storage.EMPLOYEES, Storage.PATIENTS, Storage.FOLDERS, Storage.SHELVES,
                Storage.LOGS, Storage.NOTIFICATIONS, Storage.REQUESTS)) {
            String stamp = backend.store().recordStamp(file);
            if (stamp == null) {
                return null;
            }
            stamps.append(stamp).append(';');
        }
        // Policy-derived rows (archive candidates, missing-stage labels)
        // must refresh when config/backend.policies().json changes (e.g. an Alt+P
        // edit), even though no record file changed. Stamp the config
        // file itself; adding "backend.policies().json" to the record list above
        // would wrongly stamp records/backend.policies().json.
        String policyStamp = policiesStamp();
        if (policyStamp == null) {
            return null;
        }
        stamps.append("policies:").append(policyStamp).append(';');
        // Minute precision so Reserved/claim labels refresh after an
        // intra-day hold expiry, not only at midnight.
        String minute = Instant.now(Clock.systemDefaultZone()).truncatedTo(ChronoUnit.MINUTES).toString();
        return shell.screen + "|" + shell.overlay + "|" + shell.missingTab + "|" + (shell.user == null ? "" : shell.user.id())
                + "|" + (shell.queryInput == null ? "" : shell.queryInput.value())
                + "|" + shell.candidateSelection.hashCode() + "|" + shell.width
                + "|" + LocalDate.now(Clock.systemDefaultZone()) + "|" + minute + "|" + stamps;
    }

    /**
     * mtime+size stamp of {@code config/backend.policies().json}, mirroring
     * {@code Storage.recordStamp} (which only stamps record files).
     * Empty string when the file does not exist yet; null when it cannot
     * be stamped (callers must not cache then).
     */
    private String policiesStamp() {
        if (!(backend.store() instanceof Storage concrete)) {
            // RecordStore exposes no config path; never cache blind.
            return null;
        }
        Path path = concrete.getPath("config", PolicyService.FILE);
        if (Files.notExists(path)) {
            return "";
        }
        try {
            return Files.getLastModifiedTime(path) + "|" + Files.size(path);
        } catch (IOException e) {
            return null;
        }
    }

    private Table makeTable(List<Column> columns, List<Row> rows) {
        Styles styles = Styles.defaultStyles()
                .header(TuiStyles.HEADING.copy())
                // Avoid a foreground ANSI reset inside each cell; it otherwise
                // masks the selected background between columns.
                .cell(Style.newStyle())
                .selected(TuiStyles.SELECTED.copy());
        return Table.create().columns(columns).rows(rows)
                .height(shell.tableHeight()).width(Math.max(1, shell.width - TuiStyles.panel(false).getHorizontalFrameSize()))
                .focused(shell.contentZone && shell.forms.kind() == LocarisTui.FormKind.NONE).styles(styles);
    }

    private List<Column> fitColumns(List<String> headers, List<Row> rows, int[] minimums) {
        int[] widths = new int[headers.size()];
        int total = 0;
        for (int i = 0; i < headers.size(); i++) {
            widths[i] = Math.max(headers.get(i).length(), minimums[i]);
            for (Row row : rows) widths[i] = Math.max(widths[i], row.at(i).length());
            total += widths[i];
        }

        // Keep content-sized columns on wide terminals. Only shrink when the
        // terminal cannot fit the natural widths, preserving a one-character
        // gap at the start of each column after the first.
        int available = Math.max(1, shell.width - TuiStyles.panel(false).getHorizontalFrameSize());
        List<Integer> shrinkOrder = new ArrayList<>();
        for (int i = 0; i < headers.size(); i++) shrinkOrder.add(i);
        shrinkOrder.sort(Comparator.comparingInt((Integer i) -> widths[i] - minimums[i]).reversed());
        for (int index : shrinkOrder) {
            int reduction = Math.min(Math.max(0, total - available), widths[index] - minimums[index]);
            widths[index] -= reduction;
            total -= reduction;
        }

        // Add at most two spare cells to each column when space is available,
        // so adjacent values get breathing room without spreading across wide screens.
        int spare = Math.max(0, available - total);
        for (int pass = 0; pass < 2 && spare > 0; pass++) {
            for (int i = 0; i < widths.length - 1 && spare > 0; i++) {
                widths[i]++;
                spare--;
            }
        }

        List<Column> columns = new ArrayList<>(headers.size());
        for (int i = 0; i < headers.size(); i++) columns.add(new Column(headers.get(i), widths[i]));
        return columns;
    }

    List<FolderRecord> findFolders() throws IOException {
        if (findFoldersCache != null) {
            return findFoldersCache;
        }
        String rawQuery = shell.queryInput == null ? "" : shell.queryInput.value();
        String q = rawQuery.trim().toLowerCase(Locale.ROOT);
        String scanned = backend.barcodes().normalizeScan(rawQuery);
        Map<String, String> names = patientNames();
        findFoldersCache = backend.archive().list().stream().filter(folder -> {
            if (q.isBlank()) {
                return true;
            }
            String haystack = folder.folderNumber() + " " + names.getOrDefault(folder.patientId(), "") + " "
                    + CirculationService.location(folder) + " " + folder.borrower() + " " + folder.runner() + " "
                    + folder.department() + " " + folder.status() + " " + plainStatusLabel(folder);
            if (haystack.toLowerCase(Locale.ROOT).contains(q)) {
                return true;
            }
            // Scanner input may differ in case or contain stray whitespace
            // (for example "f- 00001"); match it against the same fields
            // with whitespace removed and case folded, like typed search.
            return !scanned.isEmpty() && backend.barcodes().normalizeScan(haystack).contains(scanned);
        }).toList();
        return findFoldersCache;
    }

    /** Drops per-cycle render caches so the next read sees fresh records. */
    void clearRenderCaches() {
        patientNamesCache = null;
        findFoldersCache = null;
    }

    /**
     * Patient id → name map built from one {@code backend.patients().list()} read and
     * reused for every row in the current update/view cycle. Without this,
     * rendering a table re-reads backend.patients().json once per row.
     */
    private Map<String, String> patientNames() throws IOException {
        if (patientNamesCache == null) {
            Map<String, String> names = new HashMap<>();
            for (Patient patient : backend.patients().list()) names.put(patient.id(), patient.fullName());
            patientNamesCache = names;
        }
        return patientNamesCache;
    }

    private List<LogEntry> logEntries() throws IOException {
        return backend.circulation().logEntriesFor(shell.user);
    }

    private Row folderRow(FolderRecord folder) {
        return new Row(folder.folderNumber() + (folder.archived() ? " *" : ""), " " + patientName(folder),
                " " + CirculationService.location(folder), " " + plainStatusLabel(folder),
                " " + (folder.borrower().isBlank() ? "-" : folder.borrower()),
                " " + (folder.runner().isBlank() ? "-" : folder.runner()));
    }

    private Row employeeRow(Employee employee) {
        return new Row(employee.username(), " " + employee.displayName(), " " + employee.role(),
                " " + (employee.hospitalId().isBlank() ? "-" : employee.hospitalId()),
                " " + (employee.schedule().isBlank() ? "-" : employee.schedule()),
                " " + (employee.active() ? (employee.verified() ? "Verified" : "Pending") : "Inactive"));
    }

    private Row missingRow(MissingService.MissingView view) {
        FolderRecord folder = view.folder();
        String age = (folder.status() == FolderStatus.MISSING ? view.daysMissing() + "d missing"
                : view.daysOverdue() + "d late");
        String reminded = view.lastReminder() == null ? "-"
                : view.lastReminder().toString().replace('T', ' ').replace("Z", "");
        return new Row(folder.folderNumber(), " " + patientName(folder), " " + folder.shelfCode(),
                " " + (folder.borrower().isBlank() ? "-" : folder.borrower()),
                " " + (folder.runner().isBlank() ? "-" : folder.runner()),
                " " + date(folder.dueDate()), " " + age,
                " " + (view.claimant().isBlank() ? "-" : view.claimant()),
                " " + reminded);
    }

    private Row notificationRow(Notification notification) {
        String when = notification.createdAt() == null ? "-"
                : notification.createdAt().toString().replace('T', ' ').replace("Z", "");
        return new Row(when, " " + notification.type().replace('_', ' '), " " + notification.folderNumber(),
                " " + notification.message(), " " + (notification.unread() ? "Unread" : "Read"));
    }

    private Row requestRow(FolderRequest request) {
        String hold = request.reservedUntil() == null ? "-"
                : request.reservedUntil().toString().replace('T', ' ').replace("Z", "");
        String created = request.createdAt() == null ? "-"
                : request.createdAt().toString().replace('T', ' ').replace("Z", "");
        return new Row(request.priority().name(), " " + request.folderNumber(), " " + request.requesterName(),
                " " + request.department(), " " + request.status().name(), " " + hold, " " + created);
    }

    private Row candidateRow(FolderRecord folder) {
        String selected = shell.candidateSelection.contains(folder.id()) ? "[x]" : "[ ]";
        String holder = folder.borrower().isBlank() ? "-" : folder.borrower();
        return new Row(selected, " " + folder.folderNumber(), " " + patientName(folder),
                " " + folder.shelfCode(), " " + (folder.slotLabel().isBlank() ? "-" : folder.slotLabel()),
                " " + date(folder.lastActivity()), " " + holder, " " + backend.archive().candidateReason(folder));
    }

    private Row shelfRow(ShelfService.ShelfView view) {
        Shelf shelf = view.shelf();
        int barWidth = 20;
        int fill = shelf.fullAt() <= 0 ? 0
                : Math.max(0, Math.min(shell.width, (int) Math.round((double) view.occupied() / shelf.fullAt() * barWidth)));
        String bar = "█".repeat(fill) + "░".repeat(Math.max(0, barWidth - fill));
        return new Row(shelf.code(), view.occupied() + " / " + shelf.fullAt(), bar, capacityLabel(view.status()));
    }

    private static String capacityLabel(ShelfService.CapacityStatus status) {
        return status == ShelfService.CapacityStatus.CROWDED ? "CRAMPED" : status.name().replace('_', ' ');
    }

    private Row archiveRow(FolderRecord folder) {
        return new Row(folder.folderNumber() + " *", " " + patientName(folder), " " + folder.archiveBox(),
                " " + plainStatusLabel(folder));
    }

    private String plainStatusLabel(FolderRecord folder) {
        if (folder.archived() && folder.status() == FolderStatus.ON_SHELF) return "Archived *";
        if (folder.hasActiveReservation(Instant.now(Clock.systemDefaultZone()))) return "Reserved";
        return switch (folder.status()) {
            case ON_SHELF -> "On shelf";
            case BORROWED -> "Borrowed";
            case MISSING -> "Missing";
        };
    }

    /** Colors statuses after layout, so escape codes never affect column widths. */
    String tableView() {
        String selected = TuiStyles.openingCode(TuiStyles.SELECTED);
        String[] lines = table.view().split("\n", -1);
        // Shelf rows: the first line carrying the fill bar ends the header,
        // and the table viewport shows only rows from its scrolled start
        // (tui4j updateViewport: clamp(cursor-visibleRows+1, 0, cursor)).
        // Mirror that start instead of assuming row 0 is visible, and count
        // data rows positionally after the header (up to the visible count,
        // skipping blank padding) rather than by bar characters on each
        // line, so a shelf code containing a bar character cannot miscount.
        // In the ultra header-only case there is no bar line: headerLines
        // is all lines and no data rows are counted.
        int shelfHeaderLines = lines.length;
        int shelfVisibleRows = 0;
        int shelfRowIndex = 0;
        if (shell.currentScreenId() == ScreenId.SHELVES) {
            for (int i = 0; i < lines.length; i++) {
                if (lines[i].contains("█") || lines[i].contains("░")) {
                    shelfHeaderLines = i;
                    break;
                }
            }
            if (table != null) {
                shelfVisibleRows = Math.max(1, table.height() - shelfHeaderLines);
                int rowCount = shelfStatuses != null ? shelfStatuses.size()
                        : table.getRows() == null ? 0 : table.getRows().size();
                if (rowCount > 0) {
                    int effectiveCursor = Math.max(0, Math.min(shell.tableCursor, rowCount - 1));
                    shelfRowIndex = Math.max(0,
                            Math.min(effectiveCursor, effectiveCursor - shelfVisibleRows + 1));
                }
            }
        }
        int shelfRowsSeen = 0;
        for (int i = 0; i < lines.length; i++) {
            // Count shelf data rows in order (before any continue below) so
            // each row is colored by its own tracked status, not by a status
            // word appearing in the shelf code of an earlier/later row.
            ShelfService.CapacityStatus shelfStatus = null;
            if (shell.currentScreenId() == ScreenId.SHELVES && i >= shelfHeaderLines && shelfRowsSeen < shelfVisibleRows
                    && !lines[i].replaceAll("\\u001B\\[[;?0-9]*[ -/]*[@-~]", "").isBlank()) {
                shelfStatus = shelfStatuses != null && shelfRowIndex < shelfStatuses.size()
                        ? shelfStatuses.get(shelfRowIndex) : null;
                shelfRowIndex++;
                shelfRowsSeen++;
            }
            if (!selected.isEmpty() && lines[i].contains(selected)) {
                if (shell.tableFocused) {
                    // The selected row keeps one solid highlight.
                    continue;
                }
                // The table styles its cursor row even when unfocused; drop
                // the selection style so only a focused table highlights a row.
                lines[i] = lines[i].replace(selected, "");
            }
            final ShelfService.CapacityStatus rowShelfStatus = shelfStatus;
            lines[i] = switch (shell.currentScreenId()) {
                case FIND, ARCHIVE -> colorFolderStatus(lines[i]);
                case SHELVES -> colorShelfStatus(lines[i], rowShelfStatus);
                default -> lines[i];
            };
        }
        return String.join("\n", lines);
    }

    private static String colorFolderStatus(String line) {
        return line.replace(" On shelf", " " + TuiStyles.OK_STYLE.render("On shelf"))
                .replace(" Borrowed", " " + TuiStyles.WARN_STYLE.render("Borrowed"))
                .replace(" Missing", " " + TuiStyles.CRIT_STYLE.render("Missing"))
                .replace(" Archived *", " " + TuiStyles.ARCHIVE_STYLE.render("Archived *"));
    }

    private static Style shelfStyle(ShelfService.CapacityStatus status) {
        return switch (status) {
            case AVAILABLE -> TuiStyles.OK_STYLE;
            case CROWDED -> TuiStyles.WARN_STYLE;
            case FULL, OVER_CAPACITY -> TuiStyles.CRIT_STYLE;
        };
    }

    /**
     * Colors the fill bar and the trailing status-cell label for one row.
     * The label replaced is only the last occurrence (the status column),
     * so a shelf code such as "AVAILABLE-1" is never colored as a status.
     * When the row's tracked status is unknown, only a label at the very
     * end of the (trimmed) line counts as the status.
     */
    private static String colorShelfStatus(String line, ShelfService.CapacityStatus status) {
        if (status != null) {
            String label = capacityLabel(status);
            Style style = shelfStyle(status);
            String colored = line.replaceAll("[█░]+", style.render("$0"));
            int index = colored.lastIndexOf(label);
            if (index < 0) {
                return colored;
            }
            return colored.substring(0, index) + style.render(label)
                    + colored.substring(index + label.length());
        }
        // Fallback: trailing status-column occurrence only (longest first).
        for (ShelfService.CapacityStatus candidate : List.of(
                ShelfService.CapacityStatus.OVER_CAPACITY, ShelfService.CapacityStatus.AVAILABLE,
                ShelfService.CapacityStatus.CROWDED, ShelfService.CapacityStatus.FULL)) {
            String label = capacityLabel(candidate);
            Style style = shelfStyle(candidate);
            String colored = line.replaceAll("[█░]+", style.render("$0"));
            int end = colored.length();
            while (end > 0 && colored.charAt(end - 1) == ' ') {
                end--;
            }
            if (colored.substring(0, end).endsWith(label)) {
                int index = end - label.length();
                return colored.substring(0, index) + style.render(label) + colored.substring(end);
            }
        }
        return line;
    }

    String folderDetails(FolderRecord folder) throws IOException {
        String detail = folder.folderNumber() + " · " + patientName(folder) + " · " + CirculationService.location(folder)
                + " · " + statusLabel(folder);
        if (folder.status() == FolderStatus.BORROWED) {
            detail += " · " + folder.borrower() + " / " + folder.department() + " · due " + date(folder.dueDate());
        }
        return detail;
    }

    private String patientName(FolderRecord folder) {
        try {
            return patientNames().getOrDefault(folder.patientId(), "Unknown patient");
        } catch (IOException e) {
            return "Unknown patient";
        }
    }

    private String statusLabel(FolderRecord folder) {
        // Mirror plainStatusLabel's precedence (incl. the Reserved hold the
        // table shows) so the detail line never disagrees with the row.
        if (folder.archived() && folder.status() == FolderStatus.ON_SHELF) return TuiStyles.ARCHIVE_STYLE.render("Archived *");
        if (folder.hasActiveReservation(Instant.now(Clock.systemDefaultZone()))) return TuiStyles.TITLE.render("Reserved");
        if (folder.status() == FolderStatus.BORROWED) return TuiStyles.WARN_STYLE.render("Borrowed");
        if (folder.status() == FolderStatus.MISSING) return TuiStyles.CRIT_STYLE.render("Missing");
        return TuiStyles.OK_STYLE.render("On shelf");
    }

    private static String date(LocalDate date) {
        return date == null ? "-" : date.format(DATE);
    }

}
