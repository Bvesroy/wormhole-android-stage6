@file:Suppress("unused")

package com.wormhole.android.ui.receive

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme
import kotlinx.coroutines.flow.StateFlow

/*
 * ============================================================================
 * QR SCANNER — CAMERA POLICY, CAMERAX SEAM, AND D4 CONTRACT
 * ============================================================================
 *
 * Permission policy (UI/STAGE7_CONTRACT.md §0.6, permission-security skill §2):
 *  - CAMERA is requested ONLY from `rememberCameraPermissionLauncher(...)` below,
 *    and that launcher is invoked ONLY from the explicit "Open scanner" button.
 *    Registration at composition time does not prompt. No permission is requested
 *    at startup, from a LaunchedEffect, or from any other screen.
 *  - Denial is graceful: `ScannerUiState.Denied` renders a fixed, secret-free
 *    explanation and the manual-entry field stays fully usable. There is no
 *    permission loop and no rationale spam.
 *  - No code, image, URI, path, token or key is ever written to a log, analytics
 *    event, or exception message anywhere in this file. This file contains no
 *    logging/analytics call at all; decoded text is passed in memory only to
 *    `validateWormholeCode` and to D4's callback.
 *
 * CameraX seam (HONEST DEPENDENCY NOTE):
 *  - androidx.camera:* is NOT on the :ui classpath (app/build.gradle.kts has no
 *    CameraX dependency and settings.gradle.kts wires only :app). Therefore no
 *    CameraX class can be referenced here without breaking compilation.
 *  - `QrScanEngine` is a narrow, async-safe seam. The integration lead must add
 *    `androidx.camera:camera-camera2`, `camera-lifecycle`, `camera-core` and an
 *    ML Kit barcode dependency (or an equivalent decoder), then implement this
 *    interface in the wiring layer and pass it as `scanEngine` to `QrScanner`.
 *    Until then `scanEngine == null` renders an honest "scanning unavailable in
 *    this build" state — never a fake camera preview, fake code, or fake success.
 *  - A decoded string is an alternate representation of an ordinary Wormhole
 *    code, not a new protocol. It is validated with `validateWormholeCode`
 *    (CodeEntryScreen.kt:159-176) before it reaches D4/manual entry.
 *
 * VIEWMODEL CONTRACT FOR D4 (ReceiveViewModel) — expected shape, not owned here:
 *
 *   val scannerState: StateFlow<ScannerUiState>   // or scanner effects
 *   fun onScannerOpened()                         // user tapped "Open scanner"
 *   fun onCameraPermissionResult(granted: Boolean) // emit Denied when false
 *   fun onScanDecoded(raw: String)                // alternate code representation
 *   fun onScannerClosed()
 *
 * D4 performs the real `coordinator.createReceive(...)` / `begin(id)` calls and
 * maps failures with `UiMappers.failure` / `UiMappers.failureGuidance`. With
 * Stage 4/5 engines absent, the outcome is `BLOCKED_ENGINE_UNAVAILABLE`; QR
 * scanning never fabricates a live session code.
 */

/** Async-safe seam the lead binds to CameraX when the dependency exists. */
interface QrScanEngine {
    /** False explicitly means "no real scanner in this build". */
    val available: Boolean get() = true

    /**
     * Real camera preview + barcode decoding. Implementations must invoke
     * [onDecoded] with the raw scanned text; this composable validates it.
     * Implementations must not log the decoded value.
     */
    @Composable
    fun Preview(onDecoded: (String) -> Unit)
}

/** Honest, secret-free QR scanner state. */
sealed interface ScannerUiState {
    /** Camera not requested yet; scanning has not begun. */
    data object Idle : ScannerUiState

    /** User granted camera; a real [QrScanEngine] is active. */
    data object Scanning : ScannerUiState

    /** User denied camera (or a permanent denial). Manual entry remains available. */
    data object Denied : ScannerUiState

    /** No CameraX/decoder on the classpath in this build. Never a fake preview. */
    data object Unavailable : ScannerUiState
}

/** User intents from this screen to D4. */
interface QrScannerActions {
    /** Explicit user action: request CAMERA (and only now). */
    fun onOpenScanner()
    /** Report the Activity Result permission decision. */
    fun onCameraPermissionResult(granted: Boolean)
    /** A validated code — pass through the same path as manual entry. */
    fun onCodeAccepted(code: String)
    /** Close the scanner and return to code entry. */
    fun onClose()
}

/**
 * Registers `RequestPermission(CAMERA)` but does NOT request it. The returned
 * lambda is the only path that launches a permission prompt, and `QrScanner`
 * calls it only from the explicit "Open scanner" click handler.
 */
@Composable
fun rememberCameraPermissionLauncher(
    onResult: (granted: Boolean) -> Unit,
): () -> Unit {
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = onResult,
    )
    return { launcher.launch(Manifest.permission.CAMERA) }
}

/**
 * QR scanner with a graceful manual-entry fallback.
 *
 * @param state scanner state from D4 (Idle / Scanning / Denied / Unavailable).
 * @param actions user intents forwarded to D4.
 * @param scanEngine real CameraX-backed engine supplied by the lead; null means
 *   this build has no scanner — rendered honestly as [ScannerUiState.Unavailable].
 * @param initialCode optional pre-filled code (e.g. from a deep link). It is
 *   displayed as an ordinary text-field value and never logged.
 */
@Composable
fun QrScanner(
    state: StateFlow<ScannerUiState>,
    actions: QrScannerActions,
    modifier: Modifier = Modifier,
    scanEngine: QrScanEngine? = null,
    initialCode: String = "",
) {
    val uiState by state.collectAsStateWithLifecycle()
    val requestCamera = rememberCameraPermissionLauncher(actions::onCameraPermissionResult)

    var manualInput by remember { mutableStateOf(initialCode) }
    val validation = validateWormholeCode(manualInput)
    val canUseManual = validation is CodeValidation.Valid

    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = space.lg, vertical = space.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(space.md),
    ) {
        Text(
            text = "Scan a Wormhole code",
            style = type.headlineMedium,
            color = colors.onSurface,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = "The QR code is the same code you can type below. Scanning is optional.",
            style = type.bodyMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = shapes.medium,
            colors = CardDefaults.cardColors(containerColor = colors.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
        ) {
            Column(
                modifier = Modifier.padding(space.lg),
                verticalArrangement = Arrangement.spacedBy(space.sm),
            ) {
                when (uiState) {
                    ScannerUiState.Idle -> StatusRow(
                        icon = WormholeIcons.Info,
                        text = "Camera access is off until you open the scanner. Nothing is requested until you tap “Open scanner”.",
                        tint = colors.onSurfaceVariant,
                        textStyle = type.bodyMedium,
                        space = space,
                    )
                    ScannerUiState.Scanning -> {
                        if (scanEngine != null && scanEngine.available) {
                            scanEngine.Preview { raw ->
                                if (validateWormholeCode(raw) is CodeValidation.Valid) {
                                    actions.onCodeAccepted(raw.trim())
                                }
                            }
                        } else {
                            StatusRow(
                                icon = WormholeIcons.Error,
                                text = "Scanning is unavailable in this build. Use manual entry instead.",
                                tint = colors.onSurfaceVariant,
                                textStyle = type.bodyMedium,
                                space = space,
                            )
                        }
                    }
                    ScannerUiState.Denied -> StatusRow(
                        icon = WormholeIcons.Error,
                        text = "Camera access is off, so scanning isn't available. You can still enter the code below.",
                        tint = colors.onSurfaceVariant,
                        textStyle = type.bodyMedium,
                        space = space,
                    )
                    ScannerUiState.Unavailable -> StatusRow(
                        icon = WormholeIcons.Error,
                        text = "QR scanning is unavailable in this build. Use manual entry instead.",
                        tint = colors.onSurfaceVariant,
                        textStyle = type.bodyMedium,
                        space = space,
                    )
                }
            }
        }

        FilledTonalButton(
            onClick = {
                // EXPLICIT user action: this is the only place CAMERA is requested.
                actions.onOpenScanner()
                requestCamera()
            },
            enabled = uiState == ScannerUiState.Idle &&
                scanEngine != null && scanEngine.available,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = space.xxl)
                .semantics { contentDescription = "Open the camera to scan a QR code" },
            shape = shapes.pill,
        ) {
            // Decorative: the "Open scanner" label names the action.
            Icon(
                imageVector = WormholeIcons.Qr,
                contentDescription = null,
                modifier = Modifier.size(space.lg),
            )
            Spacer(Modifier.size(space.sm))
            Text("Open scanner")
        }

        // Manual entry is ALWAYS available, including after denial/unavailability.
        OutlinedTextField(
            value = manualInput,
            onValueChange = { manualInput = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            isError = manualInput.isNotBlank() && validation is CodeValidation.Invalid,
            label = { Text("Wormhole code") },
            placeholder = { Text("7-prefix-suffix") },
            leadingIcon = {
                Icon(
                    imageVector = WormholeIcons.Link,
                    contentDescription = null, // decorative; the field label names it
                    modifier = Modifier.size(space.lg),
                )
            },
            supportingText = {
                if (manualInput.isNotBlank() && validation is CodeValidation.Invalid) {
                    Text(
                        text = validation.reason,
                        style = type.bodySmall,
                        color = colors.error,
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                autoCorrect = false,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(
                onDone = { if (canUseManual) actions.onCodeAccepted(manualInput.trim()) },
            ),
            shape = shapes.small,
        )

        Button(
            onClick = { actions.onCodeAccepted(manualInput.trim()) },
            enabled = canUseManual,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = space.xxl)
                .semantics { contentDescription = "Connect using the entered code" },
            shape = shapes.pill,
        ) {
            Icon(
                imageVector = WormholeIcons.Link,
                contentDescription = null,
                modifier = Modifier.size(space.lg),
            )
            Spacer(Modifier.size(space.sm))
            Text("Use this code")
        }
        TextButton(
            onClick = actions::onClose,
            modifier = Modifier
                .heightIn(min = space.xxl)
                .semantics { contentDescription = "Close the scanner and go back" },
        ) {
            Icon(
                imageVector = WormholeIcons.Back,
                contentDescription = null,
                modifier = Modifier.size(space.lg),
            )
            Spacer(Modifier.size(space.sm))
            Text("Back")
        }

        Spacer(Modifier.heightIn(min = space.sm))
        Text(
            text = "No code is generated here. If the transfer engine is unavailable in this build, receiving stays blocked.",
            style = type.bodySmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
