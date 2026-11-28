package com.wormhole.android.ui.integration

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wormhole.android.ui.model.ConnectionPhase
import com.wormhole.android.ui.model.UiEffect
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiSelectedItem
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.model.UiWormholeCode
import com.wormhole.android.ui.send.ConfirmationConnectionState
import com.wormhole.android.ui.send.ConfirmationScreen
import com.wormhole.android.ui.send.ConnectionScreen
import com.wormhole.android.ui.send.FileSelectionActions
import com.wormhole.android.ui.send.FileSelectionScreen
import com.wormhole.android.ui.send.SendUiState
import com.wormhole.android.ui.send.SendViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Production host for the send workflow (Team UI-1, Stage 7).
 *
 * Owns the two platform-facing pieces the stateless screens deliberately do not:
 *  - SAF Activity Result launchers ([ActivityResultContracts.OpenMultipleDocuments]
 *    for files, [ActivityResultContracts.OpenDocumentTree] for a folder), and the
 *    `OpenableColumns` metadata read that turns a picked `Uri` into a safe
 *    [UiSelectedItem] (opaque key + display label, never a path).
 *  - Rendering `SendViewModel.state` onto the existing selection, confirmation and
 *    connection screens, plus one host-level snackbar for [SendViewModel.effects].
 *
 * Boundaries (UI/STAGE7_CONTRACT.md §0/§5):
 *  - No networking, no engine access, no file/stream I/O. URIs are only queried for
 *    DISPLAY_NAME/SIZE; their string form stays the ViewModel's opaque item ref.
 *  - No log calls anywhere in this file: a picked URI is treated as sensitive.
 *  - The wormhole code is rendered only when the coordinator supplied one; it is
 *    parsed structurally, never generated. Copy writes the clipboard and confirms
 *    via snackbar; the code is never logged or placed in analytics.
 */
@Composable
fun SendFlowHost(
    viewModel: SendViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher

    // Warnings for the latest pick batch; rendered by FileSelectionScreen.
    var warnings by remember { mutableStateOf<List<String>>(emptyList()) }

    // Last real transfer id observed in Starting/Connecting. Blocked/Error carry no
    // id, so this is the only way to offer an honest resume on those screens.
    var lastTransferId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is UiEffect.Message -> snackbarHostState.showSnackbar(effect.text)
                UiEffect.Copied -> snackbarHostState.showSnackbar("Code copied.")
                else -> Unit // Navigate/Haptic are owned elsewhere; nothing to show here.
            }
        }
    }

    LaunchedEffect(state) {
        when (val current = state) {
            is SendUiState.Starting -> lastTransferId = current.id
            is SendUiState.Connecting -> lastTransferId = current.id
            is SendUiState.Selecting, is SendUiState.Confirming -> lastTransferId = null
            else -> Unit
        }
    }

    val pickFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            // Metadata reads touch the provider; keep them off the main thread.
            val outcomes = withContext(Dispatchers.IO) {
                uris.map { uri -> readFileMetadata(context.contentResolver, uri) }
            }
            val items = outcomes.filterIsInstance<FileMetadata.Read>().map { it.item }
            val failures = outcomes.count { it is FileMetadata.Unreadable }

            warnings = if (failures > 0) {
                listOf(
                    "$failures item${if (failures == 1) "" else "s"} could not be read and were skipped.",
                )
            } else {
                emptyList()
            }
            if (items.isNotEmpty()) viewModel.addItems(items)
            if (failures > 0) snackbarHostState.showSnackbar("Could not read selection")
        }
    }

    val pickDirectoryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        warnings = emptyList()
        viewModel.addItems(
            listOf(
                UiSelectedItem(
                    key = uri.toString(),
                    displayName = safeDirectoryLabel(uri),
                    mimeType = null,
                    sizeBytes = 0L,
                    isDirectory = true,
                ),
            ),
        )
    }

    val actions = object : FileSelectionActions {
        override fun onPickFiles() {
            // OpenMultipleDocuments takes an array of MIME types; all types allowed.
            pickFilesLauncher.launch(arrayOf("*/*"))
        }

        override fun onPickDirectory() {
            pickDirectoryLauncher.launch(null)
        }

        override fun onShareText() {
            // SendViewModel/SendRequest have no text path: itemRefs are SAF URI
            // references only, so claiming text support here would be fake. Say so.
            scope.launch {
                snackbarHostState.showSnackbar("Sharing text isn't available in this build.")
            }
        }

        override fun onRemoveItem(key: String) = viewModel.removeItem(key)

        override fun onClearAll() {
            warnings = emptyList()
            viewModel.setSelection(emptyList())
        }

        override fun onContinue() = viewModel.confirmSelection()

        override fun onCancel() {
            viewModel.cancel()
            // FileSelectionActions documents this as "leave the send flow".
            backDispatcher?.onBackPressed()
        }
    }

    // Blocked/Error carry no transfer id. Resume when a real id was observed;
    // otherwise return to selection rather than calling begin("") (old bug).
    val retry: () -> Unit = {
        val id = lastTransferId
        if (id != null) viewModel.resume(id) else viewModel.acknowledgeError()
    }

    val copyCode: (UiWormholeCode) -> Unit = { code ->
        copyToClipboard(clipboard, snackbarHostState, scope, code)
    }
    val shareCode: (UiWormholeCode) -> Unit = { code ->
        shareWormholeCode(context, snackbarHostState, scope, code)
    }

    Box(modifier = modifier.fillMaxSize()) {
        when (val current = state) {
            SendUiState.Loading -> SelectionStep(
                items = emptyList(),
                actions = actions,
                warnings = warnings,
            )

            is SendUiState.Selecting -> SelectionStep(
                items = current.items,
                actions = actions,
                warnings = warnings,
            )

            is SendUiState.Confirming -> ConfirmationScreen(
                items = current.items,
                displayName = current.displayName,
                totalBytes = current.totalBytes,
                modifier = Modifier.fillMaxSize(),
                destinationLabel = null, // No destination concept for sends in this build.
                connectionState = ConfirmationConnectionState.NOT_STARTED,
                engineAvailable = true, // begin() tells the truth; Starting follows.
                failure = UiFailure.NONE,
                detail = null,
                onStartTransfer = { viewModel.confirmAndStart() },
                onBack = { viewModel.backToSelection() },
            )

            is SendUiState.Starting -> ConnectionScreen(
                phase = ConnectionPhase.GENERATING_CODE,
                code = null, // No code exists until the coordinator supplies one.
                status = UiTransferStatus.PREPARING,
                failure = UiFailure.NONE,
                detail = null,
                transport = null,
                modifier = Modifier.fillMaxSize(),
                onCancel = { viewModel.cancel() },
                onRetry = { viewModel.resume(current.id) },
                onCopyCode = copyCode,
                onShareCode = shareCode,
            )

            is SendUiState.Connecting -> ConnectionScreen(
                phase = current.phase,
                code = parseWormholeCode(current.code),
                status = if (current.phase == ConnectionPhase.CONNECTED) {
                    UiTransferStatus.TRANSFERRING
                } else {
                    UiTransferStatus.PREPARING
                },
                failure = UiFailure.NONE,
                detail = null,
                transport = null, // The send mirror carries no transport label.
                modifier = Modifier.fillMaxSize(),
                onCancel = { viewModel.cancel() },
                onRetry = { viewModel.resume(current.id) },
                onCopyCode = copyCode,
                onShareCode = shareCode,
            )

            is SendUiState.Transferring -> ConnectionScreen(
                phase = ConnectionPhase.TRANSFERRING,
                code = null,
                status = UiTransferStatus.TRANSFERRING,
                failure = UiFailure.NONE,
                detail = null,
                transport = null,
                transfer = current.transfer,
                modifier = Modifier.fillMaxSize(),
                onCancel = { viewModel.cancel() },
            )

            is SendUiState.Succeeded -> ConnectionScreen(
                phase = ConnectionPhase.COMPLETED,
                code = null,
                status = UiTransferStatus.COMPLETED,
                failure = UiFailure.NONE,
                detail = null,
                transport = null,
                transfer = current.transfer,
                modifier = Modifier.fillMaxSize(),
                onCancel = { viewModel.finish() },
                onDone = { viewModel.finish() },
            )

            is SendUiState.Blocked -> ConnectionScreen(
                phase = ConnectionPhase.BLOCKED,
                code = null,
                status = UiTransferStatus.BLOCKED,
                failure = current.failure,
                detail = current.reason,
                transport = null,
                modifier = Modifier.fillMaxSize(),
                onCancel = { viewModel.cancel() },
                onRetry = retry,
            )

            is SendUiState.Error -> ConnectionScreen(
                phase = ConnectionPhase.ERROR,
                code = null,
                status = UiTransferStatus.FAILED,
                failure = current.failure,
                detail = current.message,
                transport = null,
                modifier = Modifier.fillMaxSize(),
                onCancel = { viewModel.cancel() },
                onRetry = retry,
            )
        }

        // One host-level snackbar for ViewModel effects across every step.
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

/** Selection step shared by Loading and Selecting; totals are computed from safe sizes. */
@Composable
private fun SelectionStep(
    items: List<UiSelectedItem>,
    actions: FileSelectionActions,
    warnings: List<String>,
) {
    FileSelectionScreen(
        items = items,
        actions = actions,
        modifier = Modifier.fillMaxSize(),
        warnings = warnings,
        totalBytes = items.sumOf { it.sizeBytes.coerceAtLeast(0L) },
        isPicking = false,
        canContinue = items.isNotEmpty(),
    )
}

// ---------------------------------------------------------------------------
// Non-composable helpers. No logging; picked URIs are sensitive.
// ---------------------------------------------------------------------------

private const val MAX_DISPLAY_NAME_LENGTH = 120

private sealed interface FileMetadata {
    data class Read(val item: UiSelectedItem) : FileMetadata
    data object Unreadable : FileMetadata
}

/**
 * Reads only the safe display fields of a picked document. A null cursor, a
 * missing DISPLAY_NAME, or a provider failure yields [FileMetadata.Unreadable]
 * so the caller can skip the item and tell the user. The URI string becomes the
 * opaque item key; it is never logged or rendered.
 */
private fun readFileMetadata(resolver: ContentResolver, uri: Uri): FileMetadata {
    return try {
        val projection = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = resolver.query(uri, projection, null, null, null)
            ?: return FileMetadata.Unreadable
        cursor.use { c ->
            if (!c.moveToFirst()) return FileMetadata.Unreadable
            val nameIndex = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = c.getColumnIndex(OpenableColumns.SIZE)
            val rawName = if (nameIndex >= 0 && !c.isNull(nameIndex)) {
                c.getString(nameIndex)
            } else {
                null
            }
            val displayName = safeDisplayName(rawName) ?: return FileMetadata.Unreadable
            val sizeBytes = if (sizeIndex >= 0 && !c.isNull(sizeIndex)) {
                c.getLong(sizeIndex).coerceAtLeast(0L)
            } else {
                0L
            }
            val mimeType = try {
                resolver.getType(uri)
            } catch (t: Exception) {
                null
            }
            FileMetadata.Read(
                UiSelectedItem(
                    key = uri.toString(),
                    displayName = displayName,
                    mimeType = mimeType,
                    sizeBytes = sizeBytes,
                ),
            )
        }
    } catch (t: SecurityException) {
        FileMetadata.Unreadable
    } catch (t: Exception) {
        FileMetadata.Unreadable
    }
}

/**
 * Strips path separators and control characters from an untrusted provider label
 * and caps its length. Returns null when nothing printable remains.
 */
private fun safeDisplayName(raw: String?): String? {
    val cleaned = raw
        ?.replace('/', ' ')
        ?.replace('\\', ' ')
        ?.filter { it.code >= 0x20 && it.code != 0x7F }
        ?.trim()
        ?.take(MAX_DISPLAY_NAME_LENGTH)
        ?.trim()
    return cleaned?.takeIf { it.isNotEmpty() }
}

/**
 * Derives a display label for a SAF tree without a query or a path: the document
 * id after the last ':' is an untrusted hint, sanitized like a file name.
 */
private fun safeDirectoryLabel(uri: Uri): String {
    val segment = uri.lastPathSegment
        ?.replace("%2F", "", ignoreCase = true)
        ?.replace("%5C", "", ignoreCase = true)
        ?.substringAfterLast(':')
    return safeDisplayName(segment) ?: "Selected folder"
}

/**
 * Structural parse of a coordinator-supplied code: `<nameplate>-<rest>` split at
 * the first '-'. A malformed/blank value returns null so the UI shows "No code
 * available" instead of inventing one. Never logs the value.
 */
private fun parseWormholeCode(raw: String?): UiWormholeCode? {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty()) return null
    val separator = value.indexOf('-')
    if (separator <= 0) return null
    val nameplate = value.substring(0, separator)
    val rest = value.substring(separator + 1)
    if (nameplate.isBlank() || rest.isBlank()) return null
    return UiWormholeCode(raw = value, nameplate = nameplate, rest = rest)
}

private fun copyToClipboard(
    clipboard: ClipboardManager,
    snackbarHostState: SnackbarHostState,
    scope: CoroutineScope,
    code: UiWormholeCode,
) {
    clipboard.setText(AnnotatedString(code.raw))
    // Confirmation only; the code itself never enters the snackbar or a log.
    scope.launch { snackbarHostState.showSnackbar("Code copied to clipboard.") }
}

private fun shareWormholeCode(
    context: Context,
    snackbarHostState: SnackbarHostState,
    scope: CoroutineScope,
    code: UiWormholeCode,
) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, code.raw)
    }
    val chooser = Intent.createChooser(send, "Share wormhole code")
    if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(chooser)
    } catch (t: ActivityNotFoundException) {
        scope.launch { snackbarHostState.showSnackbar("No app is available to share the code.") }
    } catch (t: SecurityException) {
        scope.launch { snackbarHostState.showSnackbar("Sharing the code is unavailable.") }
    }
}
