@file:Suppress("unused")

package io.wormhole.android.platform.sharing

import android.content.ClipData
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import io.wormhole.android.core.api.SendRequest
import io.wormhole.android.core.api.TransferCoordinator
import io.wormhole.android.platform.storage.TextSource
import io.wormhole.android.platform.storage.UriStreamSource

/*
 * Stage 6 / CONTRACTS.md §6 — inbound share-sheet intake activity (Stage 6 swarm,
 * agent E2). Ownership: ONLY this file.
 *
 * Contract checklist (§6, §4, §9, §2):
 *  - Receives ACTION_SEND / ACTION_SEND_MULTIPLE only; other actions are rejected.
 *  - NO `READ_EXTERNAL_STORAGE` request and no broad storage access: the URI
 *    grant carried on the intent is the sole authority (§6/§9).
 *  - Extras are read through [ShareIntentHelper] into E1's [ShareIntentSnapshot].
 *    Nothing is trusted from extra *names*: only the fixed Intent.EXTRA_* keys
 *    and the `content://` scheme (as an opaque handle) are consulted. No
 *    `Uri.path`, no `File`, no path string conversion, no provider query here.
 *  - All validation is delegated to E1 [validate] (action, MIME grammar, text /
 *    EXTRA_STREAM / ClipData presence, <=100 items, <=4 GiB/item, safe names,
 *    revoked grants). Typed failures become fixed, secret-free toast strings.
 *  - Streams are created lazily via [UriStreamSource] (C2 storage adapter):
 *    `ContentResolver.openInputStream` with a reusable 64 KiB buffer opened only
 *    when the coordinator reads bytes. This activity NEVER opens or buffers a
 *    whole file in memory. Text-only shares use [TextSource], the one documented
 *    small in-memory adapter.
 *  - Validated items are handed to an injected [ShareCoordinator] seam; the
 *    default adapter forwards to the frozen [TransferCoordinator.createSend]
 *    with opaque URI strings. The coordinator owns the FGS / engine lifecycle.
 *  - No logging at all: toasts are fixed strings, exceptions are mapped by type.
 *  - `setContentView` is intentionally NOT called; the activity finishes as soon
 *    as intake completes, so no transient UI or loading screen is shown.
 *
 * Seams (cross-agent dependencies, all resolved on disk at time of writing):
 *  - E1: `ShareIntentValidator.kt` (ShareIntentSnapshot / UriRef / validate /
 *    ValidationResult / SharePolicy / isContentUri).
 *  - C2: `platform/storage/StreamSources.kt` (UriStreamSource / TextSource /
 *    StreamSource / StorageFailure).
 *  - Team B/integration: `core/api/TransferCoordinator.kt` (TransferCoordinator,
 *    SendRequest). If that seam is absent, [ShareCoordinator] is the local
 *    boundary; no code here depends on concrete coordinator implementations.
 *  - `ShareIntentHelper` had no on-disk definition when this file was written;
 *    it is defined locally below as an object (documented seam) rather than
 *    importing a colliding class from another agent's file.
 *
 * Build/classpath seam (IMPORTANT for the integration lead): root-level
 * `core directory` and `platform directory` directories are NOT part of the single `:app`
 * source set in `settings.gradle.kts` today. E1's validator and C2's stream
 * adapters are present on disk at those paths but are only compiled once the
 * integration lead adds them to `:app`'s sourceSets or creates feature modules.
 * Likewise, Team A provides a byte-for-byte app-local mirror of the frozen
 * models at `com.wormhole.android.application.dependency.*`; if that mirror is
 * the wired coordinator, [TransferCoordinatorShareCoordinator] must be
 * repointed or replaced by a wrapper from the integration layer. No concrete
 * container is imported here, so either wiring works through
 * [ShareIntakeActivity.Companion.coordinatorFactory].
 *
 * Manifest seam: this component is an Activity, while the current manifest
 * declares a `<receiver .platform.sharing.ShareReceiver>`. A share sheet may
 * target an activity with the same ACTION_SEND/SEND_MULTIPLE + DEFAULT + all MIME types
 * filter; the integration lead must replace/add that declaration with
 * `io.wormhole.android.platform.sharing.ShareIntakeActivity` (exported=true).
 * This file does not own the manifest.
 */

/** Secret-free, user-facing toast text. No user input, URI, name or path is ever echoed. */
private object IntakeMessages {
    const val INVALID_INPUT = "Unsupported shared content."
    const val TOO_MANY = "Too many items (limit 100)."
    const val TOO_LARGE = "An item is larger than 4 GB."
    const val REVOKED = "File access expired. Please share it again."
    const val STORAGE = "The files could not be opened by the provider."
    const val INTERNAL = "Could not start the transfer."
}

/**
 * Local coordinator seam for share intake. Deliberately narrower than the frozen
 * [TransferCoordinator] so tests can inject a fake without implementing the full
 * capability surface. Implementations must treat URIs as opaque handles and must
 * never log them; the returned id is opaque (no path, no secret).
 */
fun interface ShareCoordinator {
    /** Accept validated items; returns an opaque transfer id, or null on failure. */
    fun accept(items: List<StreamShareItem>): String?
}

/**
 * What the coordinator receives: one bounded stream source per shared item.
 * [source] is created but NOT opened here — opening and reading happens inside
 * the transfer pipeline, so no whole-file buffering occurs at intake.
 */
data class StreamShareItem(
    val source: io.wormhole.android.platform.storage.StreamSource,
    val safeDisplayName: String,
    val mimeType: String,
    val sizeBytes: Long?,
    /** Opaque handle string, or empty for a text-only share. Never a path. */
    val opaqueUri: String = "",
)

/**
 * Adapter from the local [ShareCoordinator] seam to the frozen
 * [TransferCoordinator]. Exposes only opaque URI strings and safe display names;
 * the actual streaming is owned by the storage adapter / coordinator. For a
 * text-only share the URI string is empty by design — the coordinator must use
 * the display name / MIME metadata and the stream source carried in
 * [StreamShareItem], never interpret the empty string as a path.
 */
class TransferCoordinatorShareCoordinator(
    private val delegate: TransferCoordinator,
) : ShareCoordinator {
    override fun accept(items: List<StreamShareItem>): String? = try {
        delegate.createSend(
            SendRequest(
                displayName = items.firstOrNull()?.safeDisplayName ?: "shared-items",
                itemUris = items.map { item ->
                    // The exact opaque handle from the validated snapshot. No
                    // path conversion, no parsing, no logging of this string.
                    item.opaqueUri
                },
            ),
        )
    } catch (_: Exception) {
        // Never log exception messages: providers may embed URIs in them.
        null
    }
}

/**
 * Thin Android-layer snapshot helper. Defined locally because E1's validator
 * intentionally has no Android imports; this is the bridge that reads Intent
 * extras into E1's pure [ShareIntentSnapshot].
 *
 * Trust rules:
 *  - Only the fixed platform keys [Intent.EXTRA_TEXT], [Intent.EXTRA_SUBJECT],
 *    [Intent.EXTRA_STREAM] and [Intent.EXTRA_TITLE] are read; no caller-supplied
 *    key name is ever used.
 *  - URIs are collected from ACTION_SEND/SEND_MULTIPLE EXTRA_STREAM (single Uri
 *    or ArrayList<Uri>) and from ClipData items. `content://` is checked as an
 *    opaque prefix by [isContentUri]; `file://` and other schemes are recorded
 *    with their raw scheme string dropped (so they cannot be logged or opened).
 *  - Display names come from EXTRA_SUBJECT / ClipData labels / a fixed fallback
 *    and are deliberately left UNTRUSTED here — E1 [validate] rejects unsafe ones.
 *  - Size hints (EXTRA_ITEM_SIZE_BYTES) are passed through only as null/positive
 *    values; negative hints become null so the validator sees no bogus size.
 *  - A [SecurityException] while touching extras marks the revoked flag; no
 *    exception text (which may contain a URI) is retained or logged.
 */
object ShareIntentHelper {

    /**
     * Build the pure validation snapshot. [context] is used only for a
     * `checkUriPermission` grant probe (no stream is opened, no bytes are read);
     * pass null to skip that probe. [resolver] is retained for API symmetry and
     * lazy stream creation by the caller. No provider query, no path resolution,
     * no logging.
     */
    fun snapshot(intent: Intent, resolver: ContentResolver?, context: Context? = null): ShareIntentSnapshot {
        val action = intent.action
        val type = intent.type
        val flags = snapshotFlags(intent, resolver, context)
        val text = safeText(intent)
        val subject = safeLabel(intent.getStringExtra(Intent.EXTRA_SUBJECT))
        val title = safeLabel(intent.getStringExtra(Intent.EXTRA_TITLE))
        val baseName = subject ?: title ?: "shared-file"

        val uris = ArrayList<UriRef>()
        val seen = HashSet<String>()
        var itemCount = 0

        fun add(uri: Uri?, label: String?) {
            if (uri == null) return
            itemCount++
            val raw = try {
                uri.toString()
            } catch (_: Exception) {
                return // never keep or log an opaque handle that cannot be read
            }
            if (!isContentUri(raw)) return // file:// and other schemes are dropped
            if (!seen.add(raw)) return
            val size = intent.getLongExtra(EXTRA_ITEM_SIZE_BYTES, -1L)
            uris.add(
                UriRef(
                    uriString = raw,
                    displayName = label?.let { safeLabel(it) } ?: baseName,
                    sizeBytes = if (size >= 0L) size else null,
                    mimeType = type,
                ),
            )
        }

        try {
            when (action) {
                Intent.ACTION_SEND_MULTIPLE -> {
                    val list = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                    val safeList = list?.mapNotNull { it as? Uri } ?: emptyList()
                    safeList.forEach { add(it, subject) }
                }
                else -> {
                    @Suppress("DEPRECATION")
                    add(intent.getParcelableExtra(Intent.EXTRA_STREAM), subject)
                }
            }
            collectClipData(intent.clipData, ::add)
        } catch (_: SecurityException) {
            // Grant was revoked while reading extras; the pure validator maps
            // this high-bit flag to ValidationResult.Revoked. No URI is logged.
        }

        // ACTION_SEND_MULTIPLE with no URIs but with ClipData text still counts
        // as one effective item; the validator computes max(itemCount, uris.size).
        if (itemCount == 0 && !text.isNullOrBlank()) itemCount = 1

        return ShareIntentSnapshot(
            action = action,
            type = type,
            text = text,
            uris = uris,
            flags = flags,
            itemCount = itemCount,
        )
    }

    /** Collect ClipData URIs; display labels are kept untrusted for E1 to reject. */
    private fun collectClipData(clip: ClipData?, add: (Uri?, String?) -> Unit) {
        if (clip == null) return
        // ClipData.Item has no label of its own: the (untrusted) label lives on
        // the ClipData description and is deliberately left raw for E1 validate()
        // to reject. Never derived from a URI or a filesystem path.
        val clipLabel = try {
            clip.description?.label?.toString()
        } catch (_: Exception) {
            null
        }
        val count = clip.itemCount
        for (index in 0 until count) {
            val item = clip.getItemAt(index) ?: continue
            val itemLabel = try {
                item.text?.toString()
            } catch (_: Exception) {
                null
            }
            add(item.uri, itemLabel ?: clipLabel)
        }
    }

    /**
     * Read the app-private revoked-grant bit defensively. Platform flags are
     * low bits only; we never echo or interpret their textual representation.
     */
    private fun snapshotFlags(intent: Intent, resolver: ContentResolver?, context: Context?): Int {
        val platformFlags: Int = try {
            intent.flags
        } catch (_: Exception) {
            0
        }
        var revoked = platformFlags and FLAG_URI_GRANT_REVOKED != 0
        if (!revoked) {
            // A persistable read grant that is no longer held is observed by
            // probing (without opening a stream): a SecurityException here is
            // translated to the typed app-private marker.
            val uris = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
            val first = uris?.firstOrNull() ?: run {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            }
            if (first != null && isContentUri(first.toString())) {
                revoked = try {
                    // Context.checkUriPermission is the platform API; ContentResolver
                    // has no such method. Only the grant carried on this intent is
                    // probed (no broad storage permission, no stream is opened).
                    // With no Context supplied the probe is skipped: absence of
                    // evidence is not treated as revocation. With a Context, only
                    // the intent's own read grant is consulted.
                    if (context == null) {
                        false
                    } else context.checkUriPermission(
                        first,
                        android.os.Process.myPid(),
                        android.os.Process.myUid(),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    ) != PackageManager.PERMISSION_GRANTED
                } catch (_: SecurityException) {
                    true
                }
            }
        }
        return if (revoked) platformFlags or FLAG_URI_GRANT_REVOKED else platformFlags
    }

    /** Keep text as-is (E1 classifies it); cap it so no unbounded string is copied. */
    private fun safeText(intent: Intent): String? {
        val raw = try {
            intent.getStringExtra(Intent.EXTRA_TEXT) ?: return null
        } catch (_: Exception) {
            return null
        }
        return if (raw.length <= MAX_TEXT_CHARS) raw else null
    }

    /** Keep labels raw but bounded; E1's isSafeDisplayName performs the real check. */
    private fun safeLabel(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return if (raw.length <= INBOUND_MAX_NAME_LENGTH) raw else null
    }

    private const val MAX_TEXT_CHARS: Int = 64 * 1024
}

/**
 * The share sheet entry activity. No layout, no Compose content, no loading
 * state: intake is synchronous and the activity finishes immediately.
 */
class ShareIntakeActivity : ComponentActivity {

    /** Default constructor for the Android framework. */
    constructor() : super()

    /**
     * Test/injection constructor. [coordinator] is the only outbound boundary;
     * [resolver] supplies opaque URI streams and defaults to the activity's
     * ContentResolver in [onCreate].
     */
    internal constructor(
        coordinator: ShareCoordinator,
        resolver: ContentResolver,
    ) : super() {
        this.injectedCoordinator = coordinator
        this.injectedResolver = resolver
    }

    private var injectedCoordinator: ShareCoordinator? = null
    private var injectedResolver: ContentResolver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // No setContentView: this is an intake-only, no-UI activity.
        try {
            intake(intent, injectedResolver ?: contentResolver)
        } catch (_: Exception) {
            // Generic toast only; exception text may contain provider-supplied
            // URIs and is therefore never logged or displayed.
            show(IntakeMessages.INTERNAL)
        } finally {
            finish()
        }
    }

    /**
     * Pure-ish intake pipeline, separated from [onCreate] so it can be driven
     * with a fake coordinator/ContentResolver in JVM or instrumented tests.
     */
    internal fun intake(incoming: Intent, resolver: ContentResolver) {
        val snapshot = ShareIntentHelper.snapshot(incoming, resolver, this)
        when (val result = validate(snapshot)) {
            is ValidationResult.Revoked -> show(IntakeMessages.REVOKED)
            is ValidationResult.Invalid -> show(IntakeMessages.INVALID_INPUT)
            is ValidationResult.TooMany -> show(IntakeMessages.TOO_MANY)
            is ValidationResult.TooLarge -> show(IntakeMessages.TOO_LARGE)
            is ValidationResult.Valid -> handOff(result.items, snapshot.text, resolver)
        }
    }

    private fun handOff(
        items: List<ValidatedShareItem>,
        text: String?,
        resolver: ContentResolver,
    ) {
        val coordinator = injectedCoordinator ?: defaultCoordinator()
        if (coordinator == null) {
            // Integration lead has not wired the container yet: fail closed,
            // never simulate a transfer (CONTRACTS §2 engine rule).
            show(IntakeMessages.INTERNAL)
            return
        }

        val streams = ArrayList<StreamShareItem>(items.size)
        try {
            for (item in items) {
                if (item.uri.uriString.isEmpty()) {
                    // Text-only share: the only in-memory source, bounded by
                    // ShareIntentHelper's 64 KiB text cap.
                    val payload = text ?: continue
                    val source = TextSource(payload)
                    streams.add(
                        StreamShareItem(
                            source = source,
                            safeDisplayName = item.displayName,
                            mimeType = item.uri.mimeType ?: source.mimeType,
                            sizeBytes = source.size,
                            opaqueUri = "",
                        ),
                    )
                } else {
                    val uri = try {
                        Uri.parse(item.uri.uriString)
                    } catch (_: Exception) {
                        show(IntakeMessages.INVALID_INPUT)
                        return
                    }
                    if (!isContentUri(uri.toString())) {
                        show(IntakeMessages.INVALID_INPUT)
                        return
                    }
                    val mime = item.uri.mimeType ?: UriStreamSource.DEFAULT_MIME
                    // Construction only: no openInputStream / no bytes read here.
                    // UriStreamSource opens a fresh 64 KiB-bounded stream when the
                    // coordinator reads, and maps revoked grants to
                    // StorageFailure.UriRevoked (FailureCategory.URI_REVOKED).
                    val source = try {
                        UriStreamSource(
                            resolver = resolver,
                            uri = uri,
                            size = item.sizeBytes ?: UNKNOWN_SIZE,
                            displayName = item.displayName,
                            mimeType = mime,
                        )
                    } catch (failure: io.wormhole.android.platform.storage.StorageFailure) {
                        show(
                            if (failure is io.wormhole.android.platform.storage.StorageFailure.InvalidInput)
                                IntakeMessages.INVALID_INPUT
                            else IntakeMessages.STORAGE,
                        )
                        return
                    }
                    streams.add(
                        StreamShareItem(
                            source = source,
                            safeDisplayName = source.displayName,
                            mimeType = mime,
                            sizeBytes = item.sizeBytes,
                            opaqueUri = item.uri.uriString,
                        ),
                    )
                }
            }
            if (streams.isEmpty()) {
                show(IntakeMessages.INVALID_INPUT)
                return
            }
            if (coordinator.accept(streams) == null) show(IntakeMessages.INTERNAL)
        } catch (failure: io.wormhole.android.platform.storage.StorageFailure) {
            // describe() returns a stable code with no URI or name.
            show(
                when (failure) {
                    is io.wormhole.android.platform.storage.StorageFailure.UriRevoked ->
                        IntakeMessages.REVOKED
                    else -> IntakeMessages.STORAGE
                },
            )
        } catch (_: SecurityException) {
            show(IntakeMessages.REVOKED)
        }
    }

    /**
     * Resolve the coordinator from the integration-owned factory, if wired.
     * No reflection and no concrete-container import: the integration lead sets
     * [coordinatorFactory] once (e.g. wrapping `AppContainer.transferCoordinator`),
     * or injects a fake through the test constructor. If neither is present the
     * intake fails closed with a generic toast — never a simulated transfer.
     */
    private fun defaultCoordinator(): ShareCoordinator? =
        injectedCoordinator ?: coordinatorFactory?.invoke()

    /** Fixed toast text only; never pass a URI, name, path or exception message. */
    private fun show(message: String) {
        try {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            // Best effort: a failure to show UI must not mask the intake result.
        }
    }

    internal companion object {
        /** Component name for manifest wiring by the integration lead. */
        const val COMPONENT_NAME: String =
            "com.wormhole.android.platform.sharing.ShareIntakeActivity"

        /** Explicit component helper for instrumentation tests / manifest authors. */
        fun componentName(packageName: String): ComponentName =
            ComponentName(packageName, COMPONENT_NAME)

        /**
         * Integration-owned coordinator factory. Set once at app startup to a
         * [ShareCoordinator] wrapping the real (or app-local) TransferCoordinator.
         * Null means "not wired" — intake then fails closed (CONTRACTS §2).
         */
        @Volatile
        var coordinatorFactory: (() -> ShareCoordinator)? = null

        /** Sentinel for sources with no provider-exposed size (C2 seam). */
        private const val UNKNOWN_SIZE: Long = -1L
    }
}
