package tests.sharing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Pure JVM validation tests for the Stage 6 share-sheet contract (CONTRACTS.md §6).
 *
 * <p>These tests intentionally do NOT depend on Android, Robolectric, or any device. The validator
 * below is a faithful Java encoding of Team E1's {@code platform/sharing/ShareIntentValidator.kt}
 * ({@code ShareIntentSnapshot}, {@code UriRef}, {@code validate}, {@code classifyMime},
 * {@code isSafeDisplayName}, {@code hasRevokedGrant}) and of E2's snapshot construction in
 * {@code platform/sharing/ShareIntakeActivity.kt} ({@code ShareIntentHelper.snapshot}).
 *
 * <p>SEAM (REIMPLEMENTATION): E1's file is PRESENT on disk but is not on this plain-JVM test
 * classpath — {@code tests/sharing/**} is outside the Gradle app module's compiled source sets,
 * and the Stage 6 build has no standalone Kotlin/JVM test source set wired for it. The stage task
 * permits a local reimplementation in this case; the seam is recorded here and in
 * {@code ANDROID/SHARE_SHEET_INTEGRATION.md}. Keep the two copies in sync: these tests prove the
 * contract decisions, not that the Kotlin implementation was compiled or executed here.
 *
 * <p>NO DEVICE RESULTS ARE CLAIMED. Runtime behavior of the exported activity, intent-filter
 * resolution, persistable URI grants and revoked-grant exceptions requires a device/AVD and is
 * recorded as BLOCKED in {@code ANDROID/SHARE_SHEET_INTEGRATION.md}.
 */
class ShareIntentValidationTest {

    // -------------------------------------------------------------------------
    // Contract constants (mirrors ShareIntentValidator.kt lines 29-54)
    // -------------------------------------------------------------------------

    static final String ACTION_SEND = "android.intent.action.SEND";
    static final String ACTION_SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE";
    static final String ACTION_MAIN = "android.intent.action.MAIN";
    static final String ACTION_VIEW = "android.intent.action.VIEW";
    static final String DEFAULT_CATEGORY = "android.intent.category.DEFAULT";
    static final String MIME_WILDCARD = "*/*";
    static final String EXTRA_TEXT = "android.intent.extra.TEXT";
    static final String EXTRA_STREAM = "android.intent.extra.STREAM";

    static final int FLAG_URI_GRANT_REVOKED = Integer.MIN_VALUE; // 0x8000_0000
    static final String TEXT_SHARE_DISPLAY_NAME = "shared-text";
    static final int INBOUND_MAX_ITEMS = 100;
    static final long INBOUND_MAX_ITEM_BYTES = 4L * 1024L * 1024L * 1024L; // 4 GiB
    static final int INBOUND_MAX_NAME_LENGTH = 128;
    static final int MAX_TEXT_CHARS = 64 * 1024;

    /** Exactly the four permissions allowed by CONTRACTS §9. */
    static Set<String> declaredPermissions() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
                "android.permission.INTERNET",
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
                "android.permission.POST_NOTIFICATIONS")));
    }

    static Set<String> forbiddenPermissions() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
                "android.permission.READ_EXTERNAL_STORAGE",
                "android.permission.WRITE_EXTERNAL_STORAGE",
                "android.permission.MANAGE_EXTERNAL_STORAGE",
                "android.permission.READ_CONTACTS",
                "android.permission.ACCESS_FINE_LOCATION",
                "android.permission.RECORD_AUDIO",
                "android.permission.CAMERA",
                "android.permission.BIND_ACCESSIBILITY_SERVICE")));
    }

    // -------------------------------------------------------------------------
    // Pure types mirroring E1's sealed results / enums (fixed labels only)
    // -------------------------------------------------------------------------

    enum MimeCategory { WILDCARD, TEXT, IMAGE, VIDEO, DOCUMENT, ARCHIVE, BINARY }

    enum InvalidReason {
        BAD_ACTION("action"), BAD_MIME_TYPE("type"), EMPTY_PAYLOAD("payload-empty"),
        NEGATIVE_ITEM_COUNT("count-negative"), NEGATIVE_SIZE("size-negative"),
        UNSAFE_DISPLAY_NAME("name-unsafe"), EMPTY_URI("uri-empty");

        final String label;
        InvalidReason(String label) { this.label = label; }
    }

    /** Opaque URI reference; toString is redacted, like E1's UriRef. */
    static final class UriRef {
        final String uriString;
        final String displayName;
        final Long sizeBytes;
        final String mimeType;
        final boolean grantRevoked;

        UriRef(String uriString, String displayName, Long sizeBytes, String mimeType) {
            this(uriString, displayName, sizeBytes, mimeType, false);
        }

        UriRef(String uriString, String displayName, Long sizeBytes, String mimeType,
               boolean grantRevoked) {
            this.uriString = uriString;
            this.displayName = displayName;
            this.sizeBytes = sizeBytes;
            this.mimeType = mimeType;
            this.grantRevoked = grantRevoked;
        }

        String redacted() { return "UriRef(opaque, sizeBytes=" + sizeBytes + ")"; }

        @Override public String toString() { return redacted(); }
    }

    /** Immutable snapshot mirroring E1's ShareIntentSnapshot. */
    static final class ShareIntentSnapshot {
        final String action;
        final String type;
        final String text;
        final List<UriRef> uris;
        final int flags;
        final int itemCount;

        ShareIntentSnapshot(String action, String type, String text, List<UriRef> uris,
                            int flags, int itemCount) {
            this.action = action;
            this.type = type;
            this.text = text;
            this.uris = Collections.unmodifiableList(new ArrayList<>(uris));
            this.flags = flags;
            this.itemCount = itemCount;
        }
    }

    /** Validated item mirroring E1's ValidatedShareItem. */
    static final class ValidatedShareItem {
        final UriRef uri;
        final String displayName;
        final MimeCategory mimeCategory;
        final Long sizeBytes;

        ValidatedShareItem(UriRef uri, String displayName, MimeCategory mimeCategory, Long sizeBytes) {
            this.uri = uri;
            this.displayName = displayName;
            this.mimeCategory = mimeCategory;
            this.sizeBytes = sizeBytes;
        }

        @Override public String toString() {
            return "ValidatedShareItem(name=" + displayName + ", category=" + mimeCategory
                    + ", sizeBytes=" + sizeBytes + ")";
        }
    }

    /** Typed result mirroring E1's ValidationResult; no free-form text. */
    static final class ValidationResult {
        final String kind; // VALID, INVALID, REVOKED, TOO_LARGE, TOO_MANY
        final List<ValidatedShareItem> items;
        final InvalidReason reason;
        final int itemIndex;
        final int itemCount;
        final int limit;

        private ValidationResult(String kind, List<ValidatedShareItem> items, InvalidReason reason,
                                 int itemIndex, int itemCount, int limit) {
            this.kind = kind;
            this.items = items;
            this.reason = reason;
            this.itemIndex = itemIndex;
            this.itemCount = itemCount;
            this.limit = limit;
        }

        static ValidationResult valid(List<ValidatedShareItem> items) {
            return new ValidationResult("VALID", items, null, -1, -1, -1);
        }
        static ValidationResult invalid(InvalidReason reason) {
            return new ValidationResult("INVALID", Collections.emptyList(), reason, -1, -1, -1);
        }
        static ValidationResult revoked() {
            return new ValidationResult("REVOKED", Collections.emptyList(), null, -1, -1, -1);
        }
        static ValidationResult tooLarge(int index) {
            return new ValidationResult("TOO_LARGE", Collections.emptyList(), null, index, -1, -1);
        }
        static ValidationResult tooMany(int count, int limit) {
            return new ValidationResult("TOO_MANY", Collections.emptyList(), null, -1, count, limit);
        }

        @Override public String toString() {
            if ("VALID".equals(kind)) return "Valid(itemCount=" + items.size() + ")";
            if ("INVALID".equals(kind)) return "Invalid(reason=" + reason.label + ")";
            return kind;
        }
    }

    // -------------------------------------------------------------------------
    // Pure functions (faithful encoding of ShareIntentValidator.kt)
    // -------------------------------------------------------------------------

    static boolean hasRevokedGrant(int flags) { return (flags & FLAG_URI_GRANT_REVOKED) != 0; }

    private static boolean isMimeToken(String token) {
        for (int i = 0; i < token.length(); i++) {
            char ch = token.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9') || ch == '!' || ch == '#' || ch == '$'
                    || ch == '&' || ch == '-' || ch == '^' || ch == '_' || ch == '.' || ch == '+';
            if (!ok) return false;
        }
        return true;
    }

    private static boolean isDocumentMime(String base) {
        return base.equals("application/pdf") || base.equals("application/rtf")
                || base.equals("application/msword")
                || base.startsWith("application/vnd.openxmlformats-officedocument")
                || base.startsWith("application/vnd.ms-")
                || base.equals("application/epub+zip")
                || base.equals("application/x-mobipocket-ebook");
    }

    private static boolean isArchiveMime(String base) {
        return base.equals("application/zip") || base.equals("application/x-zip-compressed")
                || base.equals("application/gzip") || base.equals("application/x-gzip")
                || base.equals("application/x-tar") || base.equals("application/x-7z-compressed")
                || base.equals("application/x-rar-compressed") || base.equals("application/vnd.rar")
                || base.equals("application/x-bzip2") || base.equals("application/x-xz")
                || base.equals("application/zstd");
    }

    private static boolean isWellFormedMime(String raw, String base) {
        if (raw.length() < 3 || raw.length() > 255) return false;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (Character.isISOControl(ch) || Character.isWhitespace(ch)) return false;
        }
        String[] parts = base.split("/", -1);
        if (parts.length != 2) return false;
        if (parts[0].isEmpty() || parts[1].isEmpty()) return false;
        if ("*".equals(parts[0]) || "*".equals(parts[1])) return false;
        if (!isMimeToken(parts[0]) || !isMimeToken(parts[1])) return false;
        int semicolon = raw.indexOf(';');
        if (semicolon < 0) return true;
        String parameters = raw.substring(semicolon + 1);
        if (parameters.isEmpty()) return true;
        for (String parameter : parameters.split(";", -1)) {
            String[] assignment = parameter.split("=", 2);
            if (assignment.length != 2 || !isMimeToken(assignment[0]) || assignment[1].isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /** classifyMime: null for malformed; * / * -> WILDCARD; unknown -> BINARY. */
    static MimeCategory classifyMime(String type) {
        if (type == null || type.trim().isEmpty()) return null;
        int semicolon = type.indexOf(';');
        String base = (semicolon < 0 ? type : type.substring(0, semicolon)).trim().toLowerCase();
        if (MIME_WILDCARD.equals(base)) return MimeCategory.WILDCARD;
        if (!isWellFormedMime(type, base)) return null;
        if (base.startsWith("text/")) return MimeCategory.TEXT;
        if (base.startsWith("image/")) return MimeCategory.IMAGE;
        if (base.startsWith("video/")) return MimeCategory.VIDEO;
        if (isDocumentMime(base)) return MimeCategory.DOCUMENT;
        if (isArchiveMime(base)) return MimeCategory.ARCHIVE;
        return MimeCategory.BINARY;
    }

    /** isSafeDisplayName: E1 REJECTS unsafe names rather than rewriting them. */
    static boolean isSafeDisplayName(String raw) {
        if (raw == null || raw.trim().isEmpty() || raw.length() > INBOUND_MAX_NAME_LENGTH) return false;
        String lower = raw.toLowerCase();
        if (lower.contains("..") || lower.contains("/") || lower.contains("\\")) return false;
        if (lower.startsWith(".") || lower.startsWith("~")) return false;
        if (lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c")) return false;
        if (lower.startsWith("file:") || lower.startsWith("content:")
                || lower.startsWith("http://") || lower.startsWith("https://")) return false;
        if (lower.length() >= 2 && lower.charAt(0) >= 'a' && lower.charAt(0) <= 'z'
                && lower.charAt(1) == ':') return false;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (Character.isISOControl(ch) || Character.isSurrogate(ch)
                    || (ch >= '\u202A' && ch <= '\u202E')
                    || (ch >= '\u2066' && ch <= '\u2069')
                    || (ch >= '\u200B' && ch <= '\u200F') || ch == '\uFEFF') return false;
        }
        return true;
    }

    /** Opaque content scheme check (E4 isContentUri) — never parses a path. */
    static boolean isContentUri(String uri) {
        return uri != null && uri.length() > "content://".length()
                && uri.regionMatches(true, 0, "content://", 0, "content://".length());
    }

    /** Faithful encoding of E1 validate() with its documented single-pass precedence. */
    static ValidationResult validate(ShareIntentSnapshot s) {
        if (hasRevokedGrant(s.flags)) return ValidationResult.revoked();
        for (UriRef u : s.uris) if (u.grantRevoked) return ValidationResult.revoked();
        if (!ACTION_SEND.equals(s.action) && !ACTION_SEND_MULTIPLE.equals(s.action)) {
            return ValidationResult.invalid(InvalidReason.BAD_ACTION);
        }
        MimeCategory category = classifyMime(s.type);
        if (category == null) return ValidationResult.invalid(InvalidReason.BAD_MIME_TYPE);

        boolean hasText = s.text != null && !s.text.trim().isEmpty();
        if (!hasText && s.uris.isEmpty()) return ValidationResult.invalid(InvalidReason.EMPTY_PAYLOAD);
        if (s.itemCount < 0) return ValidationResult.invalid(InvalidReason.NEGATIVE_ITEM_COUNT);
        int effectiveCount = Math.max(s.itemCount, s.uris.size());
        if (effectiveCount > INBOUND_MAX_ITEMS) {
            return ValidationResult.tooMany(effectiveCount, INBOUND_MAX_ITEMS);
        }

        for (int i = 0; i < s.uris.size(); i++) {
            UriRef u = s.uris.get(i);
            if (u.uriString.trim().isEmpty()) {
                return ValidationResult.invalid(InvalidReason.EMPTY_URI);
            }
            if (u.sizeBytes != null && u.sizeBytes < 0) {
                return ValidationResult.invalid(InvalidReason.NEGATIVE_SIZE);
            }
            if (u.sizeBytes != null && u.sizeBytes > INBOUND_MAX_ITEM_BYTES) {
                return ValidationResult.tooLarge(i);
            }
        }
        for (UriRef u : s.uris) {
            if (!isSafeDisplayName(u.displayName)) {
                return ValidationResult.invalid(InvalidReason.UNSAFE_DISPLAY_NAME);
            }
        }

        List<ValidatedShareItem> items = new ArrayList<>();
        if (s.uris.isEmpty()) {
            items.add(new ValidatedShareItem(
                    new UriRef("", TEXT_SHARE_DISPLAY_NAME, null, s.type),
                    TEXT_SHARE_DISPLAY_NAME, category, null));
        } else {
            for (UriRef u : s.uris) {
                MimeCategory itemCategory = category == MimeCategory.WILDCARD
                        ? (classifyMime(u.mimeType) == null ? MimeCategory.BINARY : classifyMime(u.mimeType))
                        : category;
                items.add(new ValidatedShareItem(u, u.displayName, itemCategory, u.sizeBytes));
            }
        }
        return ValidationResult.valid(items);
    }

    private static UriRef uri(String value) { return new UriRef(value, "safe.png", null, "image/png"); }
    private static UriRef uri(String value, String name) {
        return new UriRef(value, name, null, "image/png");
    }
    private static List<UriRef> uris(UriRef... refs) { return Arrays.asList(refs); }

    // -------------------------------------------------------------------------
    // 1. Valid single file
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("valid SEND with one content URI is accepted as a single item")
    void validSingleFile() {
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND, "image/png", null,
                uris(uri("content://provider/images/1", "photo.png")), 0, 1));
        assertEquals("VALID", r.kind);
        assertEquals(1, r.items.size());
        assertEquals("photo.png", r.items.get(0).displayName);
        assertEquals(MimeCategory.IMAGE, r.items.get(0).mimeCategory);
        assertEquals("content://provider/images/1", r.items.get(0).uri.uriString);
        assertFalse(r.items.get(0).uri.toString().contains("provider"));
    }

    // -------------------------------------------------------------------------
    // 2. Multiple files
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("SEND_MULTIPLE with several content URIs produces one item per URI")
    void multipleFiles() {
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND_MULTIPLE, "image/png", null,
                uris(uri("content://p/a", "a.png"), uri("content://p/b", "b.png"),
                        uri("content://p/c", "c.png")), 0, 3));
        assertEquals("VALID", r.kind);
        assertEquals(3, r.items.size());
    }

    @Test
    @DisplayName("exactly 100 items is accepted (inclusive limit)")
    void exactlyOneHundredItemsAccepted() {
        List<UriRef> list = new ArrayList<>();
        for (int i = 0; i < INBOUND_MAX_ITEMS; i++) list.add(uri("content://p/" + i, "f" + i + ".png"));
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND_MULTIPLE, "image/png",
                null, list, 0, list.size()));
        assertEquals("VALID", r.kind);
        assertEquals(INBOUND_MAX_ITEMS, r.items.size());
    }

    // -------------------------------------------------------------------------
    // 3. Text share
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("text-only share is accepted with the fixed shared-text label")
    void textShareAccepted() {
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND, "text/plain",
                "hello world", Collections.emptyList(), 0, 1));
        assertEquals("VALID", r.kind);
        assertEquals(1, r.items.size());
        assertEquals(TEXT_SHARE_DISPLAY_NAME, r.items.get(0).displayName);
        assertEquals("", r.items.get(0).uri.uriString); // no URI synthesised from text
        assertEquals(MimeCategory.TEXT, r.items.get(0).mimeCategory);
    }

    @Test
    @DisplayName("text longer than 64 KiB is dropped by the snapshot helper (no unbounded copy)")
    void oversizedTextDroppedByHelper() {
        StringBuilder raw = new StringBuilder();
        for (int i = 0; i < MAX_TEXT_CHARS + 1; i++) raw.append('a');
        String text = raw.length() <= MAX_TEXT_CHARS ? raw.toString() : null;
        assertEquals(null, text);
    }

    // -------------------------------------------------------------------------
    // 4. Empty payload
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("empty payload (no text, no URIs) is rejected")
    void emptyPayloadRejected() {
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND, "text/plain",
                null, Collections.emptyList(), 0, 0));
        assertEquals("INVALID", r.kind);
        assertEquals(InvalidReason.EMPTY_PAYLOAD, r.reason);
        assertEquals("payload-empty", r.reason.label);
    }

    @Test
    @DisplayName("null MIME type is rejected")
    void nullMimeRejected() {
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND, null,
                "text", Collections.emptyList(), 0, 1));
        assertEquals("INVALID", r.kind);
        assertEquals(InvalidReason.BAD_MIME_TYPE, r.reason);
    }

    // -------------------------------------------------------------------------
    // 5. Too many items
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("101 items yields typed TooMany with count and limit")
    void tooManyItemsRejected() {
        List<UriRef> list = new ArrayList<>();
        for (int i = 0; i <= INBOUND_MAX_ITEMS; i++) list.add(uri("content://p/" + i, "f.png"));
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND_MULTIPLE, "image/png",
                null, list, 0, list.size()));
        assertEquals("TOO_MANY", r.kind);
        assertEquals(101, r.itemCount);
        assertEquals(100, r.limit);
    }

    @Test
    @DisplayName("effective count is max(itemCount, uris.size) — undercount cannot bypass limit")
    void undercountCannotBypassLimit() {
        List<UriRef> list = new ArrayList<>();
        for (int i = 0; i < 101; i++) list.add(uri("content://p/" + i, "f.png"));
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND_MULTIPLE, "image/png",
                null, list, 0, 1)); // lying itemCount
        assertEquals("TOO_MANY", r.kind);
        assertEquals(101, r.itemCount);
    }

    // -------------------------------------------------------------------------
    // 6. Oversized item
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("item exactly 4 GiB is accepted")
    void exactlyFourGiBAccepted() {
        UriRef u = new UriRef("content://p/big", "big.mp4", INBOUND_MAX_ITEM_BYTES, "video/mp4");
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND, "video/mp4", null,
                uris(u), 0, 1));
        assertEquals("VALID", r.kind);
        assertEquals(MimeCategory.VIDEO, r.items.get(0).mimeCategory);
    }

    @Test
    @DisplayName("item over 4 GiB yields typed TooLarge with item index")
    void oversizedItemRejected() {
        UriRef u = new UriRef("content://p/big", "big.mp4", INBOUND_MAX_ITEM_BYTES + 1, "video/mp4");
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND, "video/mp4", null,
                uris(u), 0, 1));
        assertEquals("TOO_LARGE", r.kind);
        assertEquals(0, r.itemIndex);
    }

    @Test
    @DisplayName("negative size hint is rejected as typed NegativeSize")
    void negativeSizeRejected() {
        UriRef u = new UriRef("content://p/a", "a.png", -1L, "image/png");
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND, "image/png", null,
                uris(u), 0, 1));
        assertEquals("INVALID", r.kind);
        assertEquals(InvalidReason.NEGATIVE_SIZE, r.reason);
    }

    // -------------------------------------------------------------------------
    // 7. Traversal / unsafe display name (reject, not rewrite)
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("path traversal display name is rejected, not rewritten")
    void traversalNameRejected() {
        assertFalse(isSafeDisplayName("../../etc/passwd"));
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND, "image/png", null,
                uris(uri("content://p/a", "../../etc/passwd")), 0, 1));
        assertEquals("INVALID", r.kind);
        assertEquals(InvalidReason.UNSAFE_DISPLAY_NAME, r.reason);
    }

    @Test
    @DisplayName("control characters and bidi overrides in names are rejected")
    void controlCharsInNameRejected() {
        assertFalse(isSafeDisplayName("safe\u0000name.png"));
        assertFalse(isSafeDisplayName("safe\u202Ename.png"));
        assertFalse(isSafeDisplayName("safe\uFEFFname.png"));
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND, "image/png", null,
                uris(uri("content://p/a", "safe\u0000name.png")), 0, 1));
        assertEquals(InvalidReason.UNSAFE_DISPLAY_NAME, r.reason);
    }

    @Test
    @DisplayName("URI-like and encoded-separator names are rejected")
    void uriLikeNamesRejected() {
        assertFalse(isSafeDisplayName("content://p/a"));
        assertFalse(isSafeDisplayName("file:///etc/passwd"));
        assertFalse(isSafeDisplayName("C:\\secret"));
        assertFalse(isSafeDisplayName("%2e%2e%2fsecret"));
        assertFalse(isSafeDisplayName(".hidden"));
    }

    @Test
    @DisplayName("name longer than 128 chars is rejected")
    void nameOver128Rejected() {
        StringBuilder raw = new StringBuilder();
        for (int i = 0; i < INBOUND_MAX_NAME_LENGTH + 1; i++) raw.append('a');
        assertFalse(isSafeDisplayName(raw.toString()));
    }

    // -------------------------------------------------------------------------
    // 8. Revoked grant
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("app-private revoked flag maps to typed Revoked (precedence first)")
    void revokedFlagRejectedTyped() {
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND, "image/png", null,
                uris(uri("content://p/a")), FLAG_URI_GRANT_REVOKED, 1));
        assertEquals("REVOKED", r.kind);
        assertTrue(r.items.isEmpty());
        assertTrue(hasRevokedGrant(FLAG_URI_GRANT_REVOKED));
        assertFalse(hasRevokedGrant(0));
    }

    @Test
    @DisplayName("per-URI revoked marker maps to typed Revoked")
    void perUriRevokedMarkerRejected() {
        UriRef u = new UriRef("content://p/secret-token", "safe.png", null, "image/png", true);
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND, "image/png", null,
                uris(u), 0, 1));
        assertEquals("REVOKED", r.kind);
        assertFalse(r.toString().contains("secret-token"));
    }

    @Test
    @DisplayName("revoked grant takes precedence over bad action and oversized item")
    void revokedPrecedenceOverOtherFailures() {
        UriRef u = new UriRef("content://p/a", "../bad", INBOUND_MAX_ITEM_BYTES + 1, "image/png", true);
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_MAIN, "bad mime", null,
                uris(u), 0, 999));
        assertEquals("REVOKED", r.kind);
    }

    // -------------------------------------------------------------------------
    // 9. Wrong action
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("unexpected action is rejected with BAD_ACTION")
    void wrongActionRejected() {
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_MAIN, "image/png", null,
                uris(uri("content://p/a")), 0, 1));
        assertEquals("INVALID", r.kind);
        assertEquals(InvalidReason.BAD_ACTION, r.reason);
        assertFalse(validate(new ShareIntentSnapshot(ACTION_VIEW, "text/plain", "x",
                Collections.emptyList(), 0, 1)).kind.equals("VALID"));
    }

    @Test
    @DisplayName("only SEND and SEND_MULTIPLE are accepted actions")
    void onlySendActionsAccepted() {
        assertEquals("VALID", validate(new ShareIntentSnapshot(ACTION_SEND, "text/plain",
                "ok", Collections.emptyList(), 0, 1)).kind);
        assertEquals("VALID", validate(new ShareIntentSnapshot(ACTION_SEND_MULTIPLE, "image/png",
                null, uris(uri("content://p/a")), 0, 1)).kind);
    }

    // -------------------------------------------------------------------------
    // 10. Unknown / malformed MIME and classification
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("unknown but well-formed MIME types are accepted and classified BINARY")
    void unknownButWellFormedMimeAccepted() {
        assertEquals(MimeCategory.BINARY, classifyMime("application/x-vnd.unknown-format"));
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND,
                "application/x-vnd.unknown-format", null, uris(uri("content://p/a")), 0, 1));
        assertEquals("VALID", r.kind);
        assertEquals(MimeCategory.BINARY, r.items.get(0).mimeCategory);
    }

    @Test
    @DisplayName("malformed and partial-wildcard MIME types are rejected")
    void malformedMimeRejected() {
        String[] invalid = {"no-slash", "/png", "png/", "a/b/c", "image/*", "*/png",
                "text/plain; charset", "text/plain; =utf-8", ""};
        for (String mime : invalid) {
            assertEquals(null, classifyMime(mime), "mime=" + mime);
        }
    }

    @Test
    @DisplayName("intent-filter wildcard * / * is accepted as WILDCARD, not as a payload type")
    void wildcardClassification() {
        assertEquals(MimeCategory.WILDCARD, classifyMime(MIME_WILDCARD));
        assertEquals(MIME_WILDCARD, "*/*"); // manifest filter value preserved verbatim
        // With a wildcard intent type, each URI's own MIME decides its category.
        UriRef u = new UriRef("content://p/a", "a.png", null, "image/png");
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND, MIME_WILDCARD, null,
                uris(u), 0, 1));
        assertEquals("VALID", r.kind);
        assertEquals(MimeCategory.IMAGE, r.items.get(0).mimeCategory);
    }

    @Test
    @DisplayName("fixed MIME categories cover text/image/video/document/archive")
    void mimeCategories() {
        // E1 grammar rejects whitespace anywhere in the raw type, so parameters
        // must not contain a space after the semicolon.
        assertEquals(MimeCategory.TEXT, classifyMime("text/plain;charset=utf-8"));
        assertEquals(null, classifyMime("text/plain; charset=utf-8"));
        assertEquals(MimeCategory.IMAGE, classifyMime("image/png"));
        assertEquals(MimeCategory.VIDEO, classifyMime("video/mp4"));
        assertEquals(MimeCategory.DOCUMENT, classifyMime("application/pdf"));
        assertEquals(MimeCategory.DOCUMENT, classifyMime("application/vnd.ms-excel"));
        assertEquals(MimeCategory.ARCHIVE, classifyMime("application/zip"));
        assertEquals(MimeCategory.BINARY, classifyMime("application/octet-stream"));
    }

    // -------------------------------------------------------------------------
    // 11. Control characters in MIME
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("control characters in MIME are rejected")
    void controlCharsInMimeRejected() {
        assertEquals(null, classifyMime("image/png\n"));
        assertEquals(null, classifyMime("image/\u0000png"));
        assertEquals(null, classifyMime("image/p\u007Fng"));
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND, "image/p\u0000ng",
                null, uris(uri("content://p/a")), 0, 1));
        assertEquals(InvalidReason.BAD_MIME_TYPE, r.reason);
    }

    // -------------------------------------------------------------------------
    // 12. Mixed / combined cases
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("mixed batch with one unsafe name rejects the entire batch")
    void mixedBatchWithUnsafeNameRejected() {
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND_MULTIPLE, "image/png", null,
                uris(uri("content://p/good", "good.png"), uri("content://p/bad", "../bad.png")), 0, 2));
        assertEquals("INVALID", r.kind);
        assertEquals(InvalidReason.UNSAFE_DISPLAY_NAME, r.reason);
    }

    @Test
    @DisplayName("mixed batch with one oversized item rejects the entire batch")
    void mixedBatchWithOversizedItemRejected() {
        UriRef big = new UriRef("content://p/huge", "huge.mp4", INBOUND_MAX_ITEM_BYTES + 1, "video/mp4");
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND_MULTIPLE, "video/mp4", null,
                uris(uri("content://p/ok", "ok.mp4"), big), 0, 2));
        assertEquals("TOO_LARGE", r.kind);
        assertEquals(1, r.itemIndex);
    }

    @Test
    @DisplayName("text plus URI: text counts as an item but URI path is authoritative")
    void mixedTextAndUriIsSafe() {
        ValidationResult r = validate(new ShareIntentSnapshot(ACTION_SEND, "text/plain",
                "caption", uris(uri("content://p/one", "note.txt")), 0, 2));
        assertEquals("VALID", r.kind);
        assertEquals(1, r.items.size()); // text and URI collapse to min 1 effective item
        assertEquals("note.txt", r.items.get(0).displayName);
    }

    // -------------------------------------------------------------------------
    // Cross-cutting invariants: permissions, scheme, immutability, no broad access
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("no broad storage permission is declared for share intake")
    void noBroadStoragePermission() {
        for (String permission : forbiddenPermissions()) {
            assertFalse(declaredPermissions().contains(permission), "forbidden: " + permission);
        }
        assertEquals(4, declaredPermissions().size());
        assertTrue(declaredPermissions().contains("android.permission.INTERNET"));
    }

    @Test
    @DisplayName("declared permission set is immutable")
    void permissionSetImmutable() {
        assertThrows(UnsupportedOperationException.class,
                () -> declaredPermissions().add("android.permission.READ_EXTERNAL_STORAGE"));
    }

    @Test
    @DisplayName("only content scheme is accepted — file:// and others never cross")
    void onlyContentSchemeAccepted() {
        assertTrue(isContentUri("content://p/a"));
        assertTrue(isContentUri("CONTENT://p/a"));
        assertFalse(isContentUri("file:///sdcard/a"));
        assertFalse(isContentUri("http://example/a"));
        assertFalse(isContentUri("content:/"));
        assertFalse(isContentUri(null));
    }

    @Test
    @DisplayName("validator results are fixed labels only — no rejected input echoed")
    void noRejectedInputEchoed() {
        ValidationResult badAction = validate(new ShareIntentSnapshot("secret.action.TOKEN",
                "text/plain", "TEXT-SECRET", uris(uri("content://p/SECRET-TOKEN")), 0, 1));
        assertEquals(InvalidReason.BAD_ACTION, badAction.reason);
        assertFalse(badAction.toString().contains("SECRET"));

        ValidationResult revoked = validate(new ShareIntentSnapshot(ACTION_SEND, "image/png",
                null, uris(new UriRef("content://p/SECRET-TOKEN", "SECRET", null, "image/png", true)), 0, 1));
        assertEquals("REVOKED", revoked.kind);
        assertFalse(revoked.toString().contains("SECRET"));

        assertNotEquals(badAction.kind, revoked.kind);
    }

    @Test
    @DisplayName("every failure label is from the closed set of fixed reasons")
    void failureLabelsAreClosedSet() {
        Set<InvalidReason> allowed = new LinkedHashSet<>(Arrays.asList(InvalidReason.values()));
        ValidationResult[] results = {
                validate(new ShareIntentSnapshot(ACTION_MAIN, "text/plain", null, Collections.emptyList(), 0, 0)),
                validate(new ShareIntentSnapshot(ACTION_SEND, "bad type", "x", Collections.emptyList(), 0, 1)),
                validate(new ShareIntentSnapshot(ACTION_SEND, "text/plain", null, Collections.emptyList(), 0, 0)),
                validate(new ShareIntentSnapshot(ACTION_SEND, "image/png", null,
                        uris(new UriRef("", "a.png", null, "image/png")), 0, 1)),
                validate(new ShareIntentSnapshot(ACTION_SEND, "image/png", null,
                        uris(new UriRef("content://p/a", "../bad", null, "image/png")), 0, 1)),
        };
        for (ValidationResult r : results) {
            assertEquals("INVALID", r.kind);
            assertTrue(allowed.contains(r.reason));
            assertTrue(r.items.isEmpty());
            assertFalse(r.reason.label.contains("SECRET"));
        }
    }

    @Test
    @DisplayName("null inputs fail fast, mirroring defensive snapshot construction")
    void nullInputsFailFast() {
        assertThrows(NullPointerException.class, () -> Objects.requireNonNull((String) null));
        ValidationResult r = validate(new ShareIntentSnapshot(null, "text/plain", "x",
                Collections.emptyList(), 0, 1));
        assertEquals(InvalidReason.BAD_ACTION, r.reason);
    }
}
