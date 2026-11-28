package tests.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Pure JVM policy tests for the Stage 6 persistence contract
 * (ANDROID/CONTRACTS.md §7, lines 97-101; ANDROID/ANDROID_ARCHITECTURE.md ADR-003,
 * lines 160-162; .agents/skills/android-persistence-engineering/SKILL.md).
 *
 * <p>NO Android framework, NO Room, NO coroutines, NO device. JUnit Jupiter + JDK only.
 *
 * <h2>Seam declaration (read before trusting these tests)</h2>
 * The real Room entity is {@code io.wormhole.android.data.database.TransferRecordEntity}
 * (file: data/database/TransferRecordEntity.kt). It is annotated with
 * {@code androidx.room.Entity/@PrimaryKey/@ColumnInfo/@Index} and imports Room
 * annotation classes, so it is NOT compilable on a plain javac JVM classpath here;
 * the frozen enums in {@code core/api/ContractModels.kt} are Kotlin sources and
 * likewise are not on this javac classpath. The canonical enum names, record fields
 * and query shape are therefore mirrored as small local fixtures below (exactly as
 * tests/foreground-service/ForegroundServicePolicyTest.java mirrors the FGS policy).
 * These tests validate the CONTRACT AS DATA: they prove the policy is internally
 * consistent and JVM-testable; they do NOT compile or execute the Room entity, DAO,
 * type converters, or a real SQLite database. When the Room/Kotlin sources are wired
 * into a JVM/Kotlin test source set, a static cross-check must verify the fixtures
 * below still equal the canonical declarations — that reconciliation is a separate
 * gate and is NOT claimed here. No runtime or device result is asserted.
 */
class PersistencePolicyTest {

    // =========================================================================
    // Local fixtures — mirrors of the frozen contract (JVM-compilable subset)
    // =========================================================================

    /** Mirror of core/api/ContractModels.kt TransferDirection (§1, line 22). */
    enum Direction { SEND, RECEIVE }

    /** Mirror of the frozen TransferStatus (§1, lines 32-43). Order is significant. */
    enum Status {
        QUEUED, CONNECTING, NEGOTIATING, WAITING_FOR_ACCEPT, ACTIVE,
        COMPLETED, FAILED, CANCELLED, INTERRUPTED, BLOCKED_ENGINE_UNAVAILABLE
    }

    /** Mirror of the frozen FailureCategory (§1, lines 53-64). */
    enum Failure {
        NONE, NETWORK, STORAGE, PERMISSION, PROTOCOL, PEER_REJECTED,
        INSUFFICIENT_SPACE, URI_REVOKED, ENGINE_UNAVAILABLE, INTERNAL
    }

    /**
     * The 12 frozen columns of CONTRACTS §7 (line 100), in declared order.
     * NO column is named secret/key/plaintext/token/password/code/path/content/uri.
     */
    static final List<String> CONTRACT_COLUMNS = Collections.unmodifiableList(Arrays.asList(
            "id", "direction", "displayName", "itemCount", "bytesTotal", "startedAt",
            "completedAt", "status", "failureCategory", "transport",
            "destinationLabel", "verification"));

    /** Indexed columns required by CONTRACTS §7 (line 101). */
    static final Set<String> REQUIRED_INDEXES =
            Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList("status", "startedAt", "direction")));

    /** Database file name from CONTRACTS §7 (line 99). */
    static final String DATABASE_NAME = "wormhole_history.db";

    /** Terminal statuses per core/api/ContractModels.kt (lines 27-31) and ADR-003. */
    static final Set<Status> TERMINAL_STATUSES = Collections.unmodifiableSet(EnumSet.of(
            Status.COMPLETED, Status.FAILED, Status.CANCELLED,
            Status.INTERRUPTED, Status.BLOCKED_ENGINE_UNAVAILABLE));

    /**
     * Minimal JVM record with the exact §7 field set. This plays the role of both
     * the frozen TransferRecord (core models) and the Room TransferRecordEntity row.
     */
    static final class Record {
        final String id;
        final Direction direction;
        final String displayName;
        final int itemCount;
        final long bytesTotal;
        final long startedAt;
        final Long completedAt;
        final Status status;
        final Failure failureCategory;
        final String transport;
        final String destinationLabel;
        final String verification;

        Record(String id, Direction direction, String displayName, int itemCount,
               long bytesTotal, long startedAt, Long completedAt, Status status,
               Failure failureCategory, String transport, String destinationLabel,
               String verification) {
            this.id = id;
            this.direction = direction;
            this.displayName = displayName;
            this.itemCount = itemCount;
            this.bytesTotal = bytesTotal;
            this.startedAt = startedAt;
            this.completedAt = completedAt;
            this.status = status;
            this.failureCategory = failureCategory;
            this.transport = transport;
            this.destinationLabel = destinationLabel;
            this.verification = verification;
        }

        /** Serialize to an ordered field map — the "row as stored" view. */
        Map<String, Object> toFieldMap() {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("direction", direction == null ? null : direction.name());
            out.put("displayName", displayName);
            out.put("itemCount", itemCount);
            out.put("bytesTotal", bytesTotal);
            out.put("startedAt", startedAt);
            out.put("completedAt", completedAt);
            out.put("status", status == null ? null : status.name());
            out.put("failureCategory", failureCategory == null ? null : failureCategory.name());
            out.put("transport", transport);
            out.put("destinationLabel", destinationLabel);
            out.put("verification", verification);
            return out;
        }

        Record withStatus(Status newStatus, Failure newFailure, Long newCompletedAt) {
            return new Record(id, direction, displayName, itemCount, bytesTotal,
                    startedAt, newCompletedAt, newStatus, newFailure, transport,
                    destinationLabel, verification);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Record)) return false;
            Record r = (Record) o;
            return itemCount == r.itemCount && bytesTotal == r.bytesTotal
                    && startedAt == r.startedAt && Objects.equals(completedAt, r.completedAt)
                    && Objects.equals(id, r.id) && direction == r.direction
                    && Objects.equals(displayName, r.displayName) && status == r.status
                    && failureCategory == r.failureCategory && Objects.equals(transport, r.transport)
                    && Objects.equals(destinationLabel, r.destinationLabel)
                    && Objects.equals(verification, r.verification);
        }

        @Override
        public int hashCode() {
            return Objects.hash(id, direction, displayName, itemCount, bytesTotal,
                    startedAt, completedAt, status, failureCategory, transport,
                    destinationLabel, verification);
        }
    }

    /** Mirror of HistoryQuery (TransferCoordinatorImpl.kt lines 111-115) + DAO search (§7). */
    static final class HistoryQuery {
        final Direction direction;
        final Status status;
        final String search;
        final int limit;

        HistoryQuery(Direction direction, Status status, String search, int limit) {
            if (limit <= 0) throw new IllegalArgumentException("limit must be positive");
            this.direction = direction;
            this.status = status;
            this.search = search;
            this.limit = limit;
        }

        HistoryQuery(Direction direction, Status status) { this(direction, status, null, 100); }
    }

    /** Mirror of TransferConverters (data/database/TransferDatabase.kt, lines 20-46). */
    static final class Converters {
        static String statusToString(Status value) { return value.name(); }
        static Status stringToStatus(String value) { return Status.valueOf(value); }
        static String failureToString(Failure value) { return value.name(); }
        static Failure stringToFailure(String value) { return Failure.valueOf(value); }
        static String directionToString(Direction value) { return value.name(); }
        static Direction stringToDirection(String value) { return Direction.valueOf(value); }
    }

    // =========================================================================
    // Pure policy functions under test — no Android/Room imports, deterministic
    // =========================================================================

    /** Entity <-> model mapping: identical field sets in identical order. */
    static List<String> entityFieldOrder() {
        return new ArrayList<String>(CONTRACT_COLUMNS);
    }

    static List<String> modelFieldOrder() {
        // The frozen TransferRecord / TransferProgress metadata fields map 1:1 to
        // the 12 §7 columns; no column is added or dropped by the mapping.
        return new ArrayList<String>(CONTRACT_COLUMNS);
    }

    /** Round-trip one record through the serialized field map (entity <-> model seam). */
    static Record roundTrip(Record record) {
        Map<String, Object> fields = record.toFieldMap();
        return new Record(
                (String) fields.get("id"),
                Direction.valueOf((String) fields.get("direction")),
                (String) fields.get("displayName"),
                (Integer) fields.get("itemCount"),
                (Long) fields.get("bytesTotal"),
                (Long) fields.get("startedAt"),
                (Long) fields.get("completedAt"),
                Status.valueOf((String) fields.get("status")),
                Failure.valueOf((String) fields.get("failureCategory")),
                (String) fields.get("transport"),
                (String) fields.get("destinationLabel"),
                (String) fields.get("verification"));
    }

    /** Column names that must never appear in a persisted record (§7, line 100). */
    static final Set<String> FORBIDDEN_FIELD_NAMES = Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(
            "secret", "key", "plaintext", "password", "passphrase", "token",
            "code", "mailboxCode", "rawBytes", "fileContent", "contents",
            "path", "filePath", "uri", "contentUri", "privateKey", "sessionKey")));

    /**
     * Field-name half of the no-secret invariant: reject forbidden column names.
     * Matching is case-insensitive and ignores underscores so "secret_key" is caught.
     */
    static List<String> forbiddenFieldNames(Map<String, Object> serialized) {
        List<String> hits = new ArrayList<String>();
        for (String name : serialized.keySet()) {
            String normalized = name.toLowerCase(Locale.ROOT).replace("_", "");
            for (String forbidden : FORBIDDEN_FIELD_NAMES) {
                if (normalized.contains(forbidden.toLowerCase(Locale.ROOT))) {
                    hits.add(name);
                    break;
                }
            }
        }
        return hits;
    }

    /** Content-like values that must never appear in a persisted metadata field. */
    static final List<String> SECRET_VALUE_MARKERS = Collections.unmodifiableList(Arrays.asList(
            "-----BEGIN", "PRIVATE KEY", "content://", "file:///", "/sdcard/",
            "/data/data/", "/Users/", "C:\\Users\\", "password=", "token=",
            "passphrase=", "mailbox code"));

    /** Value half of the no-secret invariant: inspect every string in the row. */
    static List<String> secretLikeValues(Map<String, Object> serialized) {
        List<String> hits = new ArrayList<String>();
        for (Map.Entry<String, Object> entry : serialized.entrySet()) {
            Object value = entry.getValue();
            if (!(value instanceof String)) continue;
            String text = ((String) value).toUpperCase(Locale.ROOT);
            for (String marker : SECRET_VALUE_MARKERS) {
                if (text.contains(marker.toUpperCase(Locale.ROOT))) {
                    hits.add(entry.getKey());
                }
            }
        }
        return hits;
    }

    /**
     * Terminal-state immutability: a terminal row may only be re-applied with its
     * exact existing (status, failure) pair; any change is rejected.
     */
    static boolean transitionAllowed(Status from, Status to, Failure currentFailure, Failure newFailure) {
        if (from == null || to == null || currentFailure == null || newFailure == null) return false;
        if (TERMINAL_STATUSES.contains(from)) {
            return from == to && currentFailure == newFailure;
        }
        return true;
    }

    static Record applyTransition(Record current, Status to, Failure failure, Long completedAt) {
        if (!transitionAllowed(current.status, to, current.failureCategory, failure)) return current;
        boolean fromWasNotTerminal = !TERMINAL_STATUSES.contains(current.status);
        // An idempotent re-apply of a terminal row never rewrites its timestamp;
        // only a NEW transition into a terminal state stamps completedAt.
        Long effectiveCompleted = TERMINAL_STATUSES.contains(to) && fromWasNotTerminal
                ? (completedAt != null ? completedAt : current.completedAt)
                : current.completedAt;
        return current.withStatus(to, failure, effectiveCompleted);
    }

    /** Query filter construction: pure predicate matching the DAO's SQL WHERE clause. */
    static boolean matches(Record r, HistoryQuery q) {
        if (q == null) return false;
        if (q.direction != null && r.direction != q.direction) return false;
        if (q.status != null && r.status != q.status) return false;
        if (q.search != null && !q.search.isEmpty()) {
            String needle = q.search.toLowerCase(Locale.ROOT);
            String name = r.displayName == null ? "" : r.displayName.toLowerCase(Locale.ROOT);
            String label = r.destinationLabel == null ? "" : r.destinationLabel.toLowerCase(Locale.ROOT);
            if (!name.contains(needle) && !label.contains(needle)) return false;
        }
        return true;
    }

    static List<Record> filter(Collection<Record> rows, HistoryQuery q) {
        List<Record> out = new ArrayList<Record>();
        for (Record r : rows) {
            if (out.size() >= q.limit) break;
            if (matches(r, q)) out.add(r);
        }
        return out;
    }

    /** Throttled progress: at most 5 Hz (>= 200 ms between emissions), only on change. */
    static final long MIN_PROGRESS_INTERVAL_MILLIS = 200L; // CONTRACTS §5, line 85

    static final class ThrottledProgress {
        private boolean hasEmitted = false;
        private long lastEmittedAtMillis = 0L;
        private long lastBytes = 0L;

        /** Returns the emitted snapshot, or null if throttled/unchanged. */
        Long onProgress(long nowMillis, long bytesTransferred) {
            if (bytesTransferred < 0L || (hasEmitted && bytesTransferred < lastBytes)) {
                throw new IllegalArgumentException("progress must be monotonic");
            }
            if (hasEmitted && bytesTransferred == lastBytes) return null; // only on change
            if (hasEmitted && nowMillis - lastEmittedAtMillis < MIN_PROGRESS_INTERVAL_MILLIS) {
                return null;
            }
            hasEmitted = true;
            lastEmittedAtMillis = nowMillis;
            lastBytes = bytesTransferred;
            return Long.valueOf(bytesTransferred);
        }
    }

    /** Id format: canonical UUID (RFC 4122 variant/version bits), lowercase canonical form. */
    static boolean isValidId(String id) {
        if (id == null || id.length() != 36) return false;
        if (!id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")) {
            return false;
        }
        return id.equals(id.toLowerCase(Locale.ROOT));
    }

    /** Delete-history policy: delete affects ONLY the row; user files are untouched. */
    static final class FileSystemState {
        final Set<String> existingUserFiles = new LinkedHashSet<String>();
        boolean contains(String path) { return existingUserFiles.contains(path); }
    }

    static final class DeleteResult {
        final boolean rowDeleted;
        final FileSystemState files;
        DeleteResult(boolean rowDeleted, FileSystemState files) {
            this.rowDeleted = rowDeleted;
            this.files = files;
        }
    }

    /** Simulates Coordinator.deleteHistory(id): row removal never enumerates user files. */
    static DeleteResult deleteHistory(Collection<Record> rows, String id, FileSystemState files) {
        boolean removed = false;
        for (Record r : new ArrayList<Record>(rows)) {
            if (r.id.equals(id)) { removed = rows.remove(r); break; }
        }
        // Invariant: no file API is invoked; files are passed through untouched.
        return new DeleteResult(removed, files);
    }

    static Record sampleRecord(Status status, Failure failure) {
        return new Record("3f2c9a10-7b4e-4d21-9f33-0a1b2c3d4e5f", Direction.SEND,
                "report.pdf", 1, 1024L, 1_700_000_000_000L,
                TERMINAL_STATUSES.contains(status) ? 1_700_000_005_000L : null,
                status, failure, "wifi-direct", "Downloads", "verified");
    }

    // =========================================================================
    // 1. Entity <-> model mapping
    // =========================================================================

    @Test
    @DisplayName("entity and model field sets are identical (12 columns, no extras)")
    void entityModelFieldSetsMatch() {
        assertEquals(CONTRACT_COLUMNS, entityFieldOrder());
        assertEquals(entityFieldOrder(), modelFieldOrder());
        assertEquals(12, CONTRACT_COLUMNS.size());
    }

    @Test
    @DisplayName("entity <-> model round-trip preserves every field")
    void entityModelRoundTripPreservesAllFields() {
        Record original = sampleRecord(Status.QUEUED, Failure.NONE);
        assertEquals(original, roundTrip(original));
        assertEquals(original.toFieldMap(), roundTrip(original).toFieldMap());
    }

    @Test
    @DisplayName("round-trip preserves optional null fields (completedAt/transport/label/verification)")
    void roundTripPreservesNulls() {
        Record original = new Record("a", Direction.RECEIVE, "incoming", 2, 0L, 1L, null,
                Status.WAITING_FOR_ACCEPT, Failure.NONE, null, null, null);
        Record result = roundTrip(original);
        assertNull(result.completedAt);
        assertNull(result.transport);
        assertNull(result.destinationLabel);
        assertNull(result.verification);
        assertEquals(original, result);
    }

    // =========================================================================
    // 2. Status/failure round-trip for ALL enum values
    // =========================================================================

    @Test
    @DisplayName("every one of the 10 TransferStatus values round-trips through text")
    void allStatusesRoundTrip() {
        assertEquals(10, Status.values().length);
        for (Status s : Status.values()) {
            assertEquals(s, Converters.stringToStatus(Converters.statusToString(s)), "status=" + s);
        }
    }

    @Test
    @DisplayName("every one of the 10 FailureCategory values round-trips through text")
    void allFailuresRoundTrip() {
        assertEquals(10, Failure.values().length);
        for (Failure f : Failure.values()) {
            assertEquals(f, Converters.stringToFailure(Converters.failureToString(f)), "failure=" + f);
        }
    }

    @Test
    @DisplayName("every direction value round-trips and status/failure pairs survive row round-trip")
    void allDirectionsAndPairsRoundTrip() {
        for (Direction d : Direction.values()) {
            assertEquals(d, Converters.stringToDirection(Converters.directionToString(d)));
        }
        for (Status s : Status.values()) {
            for (Failure f : Failure.values()) {
                Record row = sampleRecord(s, f);
                Record restored = roundTrip(row);
                assertEquals(s, restored.status);
                assertEquals(f, restored.failureCategory);
            }
        }
    }

    @Test
    @DisplayName("BLOCKED_ENGINE_UNAVAILABLE / ENGINE_UNAVAILABLE pair never collapses to INTERNAL")
    void engineUnavailablePairIsDistinct() {
        Record blocked = sampleRecord(Status.BLOCKED_ENGINE_UNAVAILABLE, Failure.ENGINE_UNAVAILABLE);
        assertEquals(Failure.ENGINE_UNAVAILABLE, roundTrip(blocked).failureCategory);
        assertNotEquals(Failure.INTERNAL, blocked.failureCategory);
        assertEquals(Failure.ENGINE_UNAVAILABLE,
                Converters.stringToFailure(Converters.failureToString(Failure.ENGINE_UNAVAILABLE)));
    }

    @Test
    @DisplayName("unknown enum text fails closed with IllegalArgumentException (no permissive default)")
    void unknownEnumTextFailsClosed() {
        assertThrows(IllegalArgumentException.class, () -> Converters.stringToStatus("ACTIVE_BUT_FAKE"));
        assertThrows(IllegalArgumentException.class, () -> Converters.stringToFailure("UNKNOWN_FAILURE"));
        assertThrows(IllegalArgumentException.class, () -> Converters.stringToDirection("SIDEWAYS"));
    }

    // =========================================================================
    // 3. No-secret invariant over serialized record
    // =========================================================================

    @Test
    @DisplayName("no contract column name resembles secret/key/plaintext/path/uri")
    void noForbiddenFieldNamesInContractColumns() {
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        for (String column : CONTRACT_COLUMNS) row.put(column, "value");
        assertEquals(Collections.emptyList(), forbiddenFieldNames(row));
    }

    @Test
    @DisplayName("serialized record contains no secret-like content value")
    void noSecretLikeValuesInSerializedRecord() {
        Record row = sampleRecord(Status.COMPLETED, Failure.NONE);
        assertEquals(Collections.emptyList(), secretLikeValues(row.toFieldMap()));
    }

    @Test
    @DisplayName("no-secret scan detects a forbidden field name when injected")
    void forbiddenFieldNameDetectionWorks() {
        Map<String, Object> tampered = sampleRecord(Status.COMPLETED, Failure.NONE).toFieldMap();
        tampered.put("secret_key", "x");
        assertEquals(Collections.singletonList("secret_key"), forbiddenFieldNames(tampered));
    }

    @Test
    @DisplayName("no-secret scan detects a content-like value when injected")
    void secretLikeValueDetectionWorks() {
        Map<String, Object> tampered = sampleRecord(Status.COMPLETED, Failure.NONE).toFieldMap();
        tampered.put("verification", "content://com.example/file");
        assertEquals(Collections.singletonList("verification"), secretLikeValues(tampered));
    }

    // =========================================================================
    // 4. Terminal-state immutability
    // =========================================================================

    @Test
    @DisplayName("exactly 5 status values are terminal")
    void terminalSetIsExact() {
        assertEquals(5, TERMINAL_STATUSES.size());
        for (Status s : Status.values()) {
            boolean expected = s == Status.COMPLETED || s == Status.FAILED || s == Status.CANCELLED
                    || s == Status.INTERRUPTED || s == Status.BLOCKED_ENGINE_UNAVAILABLE;
            assertEquals(expected, TERMINAL_STATUSES.contains(s), "status=" + s);
        }
    }

    @Test
    @DisplayName("a COMPLETED row cannot transition away from COMPLETED")
    void completedRowIsImmutable() {
        Record terminal = sampleRecord(Status.COMPLETED, Failure.NONE);
        for (Status to : Status.values()) {
            if (to == Status.COMPLETED) continue;
            assertEquals(terminal, applyTransition(terminal, to, Failure.INTERNAL, 999L),
                    "illegal transition to " + to);
        }
    }

    @Test
    @DisplayName("every terminal status rejects every change, including failure-category changes")
    void allTerminalRowsRejectChanges() {
        for (Status terminal : TERMINAL_STATUSES) {
            Record row = sampleRecord(terminal, Failure.NONE);
            for (Failure f : Failure.values()) {
                if (f == Failure.NONE) continue;
                assertEquals(row, applyTransition(row, terminal, f, 1L),
                        "terminal=" + terminal + " failure=" + f);
            }
            for (Status to : Status.values()) {
                if (to == terminal) continue;
                assertEquals(row, applyTransition(row, to, Failure.NONE, 1L),
                        "terminal=" + terminal + " -> " + to);
            }
        }
    }

    @Test
    @DisplayName("idempotent terminal re-apply is accepted; completedAt is never moved backwards")
    void terminalReapplyIsIdempotent() {
        Record terminal = sampleRecord(Status.FAILED, Failure.NETWORK);
        assertEquals(terminal, applyTransition(terminal, Status.FAILED, Failure.NETWORK, 1L));
        assertEquals(terminal.completedAt,
                applyTransition(terminal, Status.FAILED, Failure.NETWORK, 1L).completedAt);
        assertTrue(transitionAllowed(Status.FAILED, Status.FAILED, Failure.NETWORK, Failure.NETWORK));
        assertFalse(transitionAllowed(Status.FAILED, Status.FAILED, Failure.NETWORK, Failure.INTERNAL));
    }

    @Test
    @DisplayName("non-terminal rows may transition; terminal transition stamps completedAt atomically")
    void nonTerminalTransitionStampsCompletion() {
        Record active = sampleRecord(Status.ACTIVE, Failure.NONE);
        Record done = applyTransition(active, Status.COMPLETED, Failure.NONE, 1_700_000_009_000L);
        assertEquals(Status.COMPLETED, done.status);
        assertEquals(Long.valueOf(1_700_000_009_000L), done.completedAt);
        assertNull(active.completedAt); // original immutable
    }

    // =========================================================================
    // 5. Query filter construction
    // =========================================================================

    @Test
    @DisplayName("null filters match all rows; limit caps results")
    void nullFiltersMatchAll() {
        List<Record> rows = Arrays.asList(
                sampleRecord(Status.COMPLETED, Failure.NONE),
                sampleRecord(Status.QUEUED, Failure.NONE));
        HistoryQuery all = new HistoryQuery(null, null, null, 100);
        assertEquals(2, filter(rows, all).size());
        assertEquals(1, filter(rows, new HistoryQuery(null, null, null, 1)).size());
    }

    @Test
    @DisplayName("direction and status filters combine with AND")
    void directionAndStatusFiltersCombine() {
        Record send = sampleRecord(Status.COMPLETED, Failure.NONE);
        Record receive = new Record("b", Direction.RECEIVE, "incoming", 1, 0L, 2L, null,
                Status.COMPLETED, Failure.NONE, null, "Downloads", null);
        Record queued = sampleRecord(Status.QUEUED, Failure.NONE);
        List<Record> rows = Arrays.asList(send, receive, queued);

        assertEquals(Collections.singletonList(send),
                filter(rows, new HistoryQuery(Direction.SEND, Status.COMPLETED, null, 100)));
        assertEquals(Collections.singletonList(receive),
                filter(rows, new HistoryQuery(Direction.RECEIVE, Status.COMPLETED, null, 100)));
        assertEquals(Collections.singletonList(queued),
                filter(rows, new HistoryQuery(Direction.SEND, Status.QUEUED, null, 100)));
    }

    @Test
    @DisplayName("search matches displayName and destinationLabel case-insensitively, never status text")
    void searchMatchesOnlySafeDisplayFields() {
        Record row = sampleRecord(Status.COMPLETED, Failure.NONE); // displayName "report.pdf", label "Downloads"
        assertTrue(matches(row, new HistoryQuery(null, null, "REPORT", 100)));
        assertTrue(matches(row, new HistoryQuery(null, null, "downloads", 100)));
        assertFalse(matches(row, new HistoryQuery(null, null, "completed", 100)));
        assertFalse(matches(row, new HistoryQuery(null, null, "failure", 100)));
    }

    @Test
    @DisplayName("invalid limit fails fast; empty query never matches")
    void invalidQueryInputsFailFast() {
        assertThrows(IllegalArgumentException.class, () -> new HistoryQuery(null, null, null, 0));
        assertThrows(IllegalArgumentException.class, () -> new HistoryQuery(null, null, null, -5));
        assertFalse(matches(sampleRecord(Status.QUEUED, Failure.NONE), null));
    }

    // =========================================================================
    // 6. Throttled progress monotonicity
    // =========================================================================

    @Test
    @DisplayName("throttle emits only on change")
    void throttleOnlyOnChange() {
        ThrottledProgress t = new ThrottledProgress();
        assertEquals(Long.valueOf(100L), t.onProgress(0L, 100L));
        assertNull(t.onProgress(1_000L, 100L));
    }

    @Test
    @DisplayName("throttle enforces <=5 Hz: sub-200ms changes are dropped")
    void throttleEnforcesFiveHz() {
        ThrottledProgress t = new ThrottledProgress();
        assertEquals(Long.valueOf(0L), t.onProgress(0L, 0L));
        assertNull(t.onProgress(199L, 1L));
        assertEquals(Long.valueOf(2L), t.onProgress(200L, 2L));
        assertNull(t.onProgress(399L, 3L));
        assertEquals(Long.valueOf(4L), t.onProgress(400L, 4L));
    }

    @Test
    @DisplayName("throttled bytes are monotonically non-decreasing; regression throws")
    void throttledProgressIsMonotonic() {
        ThrottledProgress t = new ThrottledProgress();
        t.onProgress(0L, 10L);
        t.onProgress(200L, 20L);
        assertEquals(Long.valueOf(30L), t.onProgress(400L, 30L));
        assertThrows(IllegalArgumentException.class, () -> t.onProgress(600L, 25L));
    }

    @Test
    @DisplayName("emitted values never go backwards across many throttled samples")
    void emittedProgressSequenceIsMonotone() {
        ThrottledProgress t = new ThrottledProgress();
        long last = -1L;
        for (int i = 0; i < 50; i++) {
            Long emitted = t.onProgress(i * 200L, i * 7L);
            if (emitted != null) {
                assertTrue(emitted.longValue() >= last, "emitted=" + emitted + " last=" + last);
                last = emitted.longValue();
            }
        }
        assertTrue(last > -1L);
    }

    // =========================================================================
    // 7. Id format validation
    // =========================================================================

    @Test
    @DisplayName("canonical UUID ids are valid")
    void canonicalIdsAreValid() {
        assertTrue(isValidId("3f2c9a10-7b4e-4d21-9f33-0a1b2c3d4e5f"));
        String generated = UUID.randomUUID().toString();
        assertTrue(isValidId(generated), "generated=" + generated);
    }

    @Test
    @DisplayName("malformed ids are rejected (length, hex, variant, version, case, null)")
    void malformedIdsAreRejected() {
        assertFalse(isValidId(null));
        assertFalse(isValidId(""));
        assertFalse(isValidId("3f2c9a10-7b4e-4d21-9f33-0a1b2c3d4e5"));   // short
        assertFalse(isValidId("3f2c9a10-7b4e-4d21-9f33-0a1b2c3d4e5fff")); // long
        assertFalse(isValidId("3f2c9a10-7b4e-4d21-9f33-0a1b2c3d4e5g"));   // non-hex
        assertFalse(isValidId("3F2C9A10-7B4E-4D21-9F33-0A1B2C3D4E5F"));   // uppercase
        assertFalse(isValidId("3f2c9a10-7b4e-0d21-9f33-0a1b2c3d4e5f"));   // version 0
        assertFalse(isValidId("3f2c9a10-7b4e-4d21-0f33-0a1b2c3d4e5f"));   // bad variant
        assertFalse(isValidId("/sdcard/Download/report.pdf"));             // path, not id
    }

    // =========================================================================
    // 8. Delete-history-does-not-delete-file policy check
    // =========================================================================

    @Test
    @DisplayName("deleteHistory removes exactly one row and no user files")
    void deleteHistoryRemovesOnlyTheRow() {
        FileSystemState files = new FileSystemState();
        files.existingUserFiles.add("/sdcard/Download/report.pdf");
        files.existingUserFiles.add("content://com.android.providers.downloads/42");

        Record target = sampleRecord(Status.COMPLETED, Failure.NONE);
        List<Record> rows = new ArrayList<Record>(Arrays.asList(target,
                sampleRecord(Status.QUEUED, Failure.NONE)));
        DeleteResult result = deleteHistory(rows, target.id, files);

        assertTrue(result.rowDeleted);
        assertEquals(1, rows.size());
        assertEquals(2, result.files.existingUserFiles.size());
        assertTrue(result.files.contains("/sdcard/Download/report.pdf"));
        assertTrue(result.files.contains("content://com.android.providers.downloads/42"));
    }

    @Test
    @DisplayName("deleteHistory is a no-op for unknown ids and never touches files")
    void deleteHistoryUnknownIdIsNoOp() {
        FileSystemState files = new FileSystemState();
        files.existingUserFiles.add("/safe/file.txt");
        List<Record> rows = new ArrayList<Record>(Arrays.asList(sampleRecord(Status.COMPLETED, Failure.NONE)));
        DeleteResult result = deleteHistory(rows, "missing-id", files);
        assertFalse(result.rowDeleted);
        assertEquals(1, rows.size());
        assertTrue(result.files.contains("/safe/file.txt"));
    }

    @Test
    @DisplayName("no persisted field carries a filesystem path or content URI")
    void persistedRowsNeverCarryPathsOrUris() {
        Record row = sampleRecord(Status.COMPLETED, Failure.NONE);
        for (Map.Entry<String, Object> entry : row.toFieldMap().entrySet()) {
            Object v = entry.getValue();
            if (v instanceof String) {
                String s = (String) v;
                assertFalse(s.startsWith("/"), entry.getKey() + " starts with path separator");
                assertFalse(s.contains("://"), entry.getKey() + " contains a URI scheme");
                assertFalse(s.contains("file/"), entry.getKey() + " looks like a path");
            }
        }
    }

    // =========================================================================
    // 9. Schema name / index policy (supporting §7 evidence)
    // =========================================================================

    @Test
    @DisplayName("database name is wormhole_history.db and all required indexes are declared")
    void schemaNameAndIndexes() {
        assertEquals("wormhole_history.db", DATABASE_NAME);
        assertEquals(3, REQUIRED_INDEXES.size());
        assertTrue(REQUIRED_INDEXES.containsAll(Arrays.asList("status", "startedAt", "direction")));
        for (String index : REQUIRED_INDEXES) {
            assertTrue(CONTRACT_COLUMNS.contains(index), "indexed column must exist: " + index);
        }
        assertNotNull(CONTRACT_COLUMNS);
    }
}
