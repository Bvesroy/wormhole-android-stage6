@file:OptIn(ExperimentalMaterial3Api::class)

package com.wormhole.android.ui.send

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.wormhole.android.ui.components.EmptyState
import com.wormhole.android.ui.components.IconButton
import com.wormhole.android.ui.components.formatBytes
import com.wormhole.android.ui.model.UiSelectedItem
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme

/*
 * Integration contract for Team C (send workflow owner / C4 SendViewModel):
 *
 * interface FileSelectionActions {
 *     // Activity Result: ACTION_OPEN_DOCUMENT (single or multiple via the
 *     // platform's multiple flag); launcher registration lives in C4/owner,
 *     // NOT in this composable.
 *     fun onPickFiles()
 *     // Activity Result: ACTION_OPEN_DOCUMENT_TREE.
 *     fun onPickDirectory()
 *     // Inbound ACTION_SEND / ACTION_SEND_MULTIPLE text payload intake.
 *     fun onShareText()
 *     // Remove exactly one validated item by its stable key.
 *     fun onRemoveItem(key: String)
 *     // Discard the entire validated selection (cancel the selection step).
 *     fun onClearAll()
 *     // Proceed from selection to connection/code step with validated items only.
 *     fun onContinue()
 *     // Leave the send flow (back/cancel).
 *     fun onCancel()
 * }
 *
 * Signature implemented below:
 *
 * @Composable
 * fun FileSelectionScreen(
 *     items: List<UiSelectedItem>,          // already validated by C4/SAF adapter
 *     warnings: List<String> = emptyList(), // e.g. unsupported type, size cap, revoked grant
 *     totalBytes: Long = 0L,                // supplied by owner; never computed from URIs
 *     isPicking: Boolean = false,           // launcher pending; disables picker buttons
 *     canContinue: Boolean = items.isNotEmpty(),
 *     actions: FileSelectionActions,
 *     modifier: Modifier = Modifier,
 * )
 *
 * Boundary notes (UI/STAGE7_CONTRACT.md §0, §4; API_SURFACE.md §4.3):
 *  - No ContentResolver, Uri parsing, stream I/O, or filesystem path in this file.
 *  - SAF URI -> safe display label mapping is owned by platform/storage (C/SAF),
 *    arrives here as UiSelectedItem.displayName. UI never sees a raw URI.
 *  - The owner registers Activity Result launchers and hands results to the
 *    SAF adapter for validation; only validated selections are rendered.
 *  - No mock data in production; previews below are explicitly fake.
 */

/** Mirrors the C4 callback seam; implemented by the ViewModel owner. */
interface FileSelectionActions {
    /** Launch ACTION_OPEN_DOCUMENT (single/multiple per owner's launcher). */
    fun onPickFiles()
    /** Launch ACTION_OPEN_DOCUMENT_TREE. */
    fun onPickDirectory()
    /** Intake validated inbound share-sheet text. */
    fun onShareText()
    /** Remove one validated item. */
    fun onRemoveItem(key: String)
    /** Discard all validated items (cancel selection). */
    fun onClearAll()
    /** Continue to connection/code step. */
    fun onContinue()
    /** Leave the send flow. */
    fun onCancel()
}

/**
 * File-selection step of the send flow. Renders only validated selections and
 * truthful totals supplied by the owner. No I/O, no URI handling, no fabricated
 * success: the engine is BLOCKED in this build, which the owner surfaces via
 * [warnings]/effects, not via invented content here.
 */
@Composable
fun FileSelectionScreen(
    items: List<UiSelectedItem>,
    actions: FileSelectionActions,
    modifier: Modifier = Modifier,
    warnings: List<String> = emptyList(),
    totalBytes: Long = 0L,
    isPicking: Boolean = false,
    canContinue: Boolean = items.isNotEmpty(),
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val spacing = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation
    val typography = WormholeTheme.typography

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = extended.surfaceDeep,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Send files",
                        style = typography.titleLarge,
                        color = colors.onSurface,
                    )
                },
                navigationIcon = {
                    IconButton(
                        imageVector = WormholeIcons.Back,
                        contentDescription = "Leave send flow",
                        onClick = actions::onCancel,
                        tint = colors.onSurface,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = extended.surfaceDeep,
                    titleContentColor = colors.onSurface,
                    navigationIconContentColor = colors.onSurface,
                ),
            )
        },
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .padding(horizontal = spacing.lg),
            verticalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            Text(
                text = "Choose what to send",
                style = typography.headlineSmall,
                color = colors.onSurface,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                Button(
                    onClick = actions::onPickFiles,
                    enabled = !isPicking,
                    modifier = Modifier.weight(1f),
                    shape = shapes.medium,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = extended.accent,
                        contentColor = extended.onAccent,
                    ),
                ) {
                    Icon(
                        imageVector = WormholeIcons.Attach,
                        contentDescription = null, // decorative: the "Files" label names the action
                        modifier = Modifier.size(spacing.md),
                    )
                    Spacer(Modifier.width(spacing.sm))
                    Text(text = "Files", style = typography.labelLarge, maxLines = 1)
                }
                OutlinedButton(
                    onClick = actions::onPickDirectory,
                    enabled = !isPicking,
                    modifier = Modifier.weight(1f),
                    shape = shapes.medium,
                ) {
                    Icon(
                        imageVector = WormholeIcons.Folder,
                        contentDescription = null, // decorative: the "Folder" label names the action
                        modifier = Modifier.size(spacing.md),
                    )
                    Spacer(Modifier.width(spacing.sm))
                    Text(text = "Folder", style = typography.labelLarge, maxLines = 1)
                }
            }

            OutlinedButton(
                onClick = actions::onShareText,
                enabled = !isPicking,
                modifier = Modifier.fillMaxWidth(),
                shape = shapes.medium,
            ) {
                Icon(
                    imageVector = WormholeIcons.Text,
                    contentDescription = null, // decorative: the "Share text" label names the action
                    modifier = Modifier.size(spacing.md),
                )
                Spacer(Modifier.width(spacing.sm))
                Text(text = "Share text", style = typography.labelLarge)
            }

            if (warnings.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = shapes.medium,
                    colors = CardDefaults.cardColors(
                        containerColor = extended.surfaceRaised,
                        contentColor = colors.onSurface,
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
                ) {
                    Column(
                        modifier = Modifier.padding(spacing.md),
                        verticalArrangement = Arrangement.spacedBy(spacing.sm),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                        ) {
                            Icon(
                                imageVector = WormholeIcons.Error,
                                contentDescription = null, // decorative: the warning title carries the meaning
                                tint = extended.warning,
                                modifier = Modifier.size(spacing.md),
                            )
                            Text(
                                text = "Some items could not be added",
                                style = typography.titleSmall,
                                color = extended.warning,
                            )
                        }
                        warnings.forEach { warning ->
                            Text(
                                text = warning,
                                style = typography.bodySmall,
                                color = extended.onSurfaceMuted,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Selected (${items.size})",
                    style = typography.titleMedium,
                    color = colors.onSurface,
                )
                if (items.isNotEmpty()) {
                    OutlinedButton(
                        onClick = actions::onClearAll,
                        shape = shapes.pill,
                        contentPadding = PaddingValues(horizontal = spacing.md, vertical = spacing.xs),
                    ) {
                        Text(text = "Clear all", style = typography.labelMedium)
                    }
                }
            }

            if (items.isEmpty()) {
                // Clear primary path: the empty state offers the single first step.
                // Picker buttons above remain available for the folder/text alternatives.
                EmptyState(
                    title = "No files selected yet",
                    message = "Add files, a folder, or shared text to continue. Nothing is sent until you confirm.",
                    illustration = {
                        Icon(
                            imageVector = WormholeIcons.Attach,
                            contentDescription = null, // decorative illustration
                            modifier = Modifier.size(spacing.xxl),
                            tint = extended.onSurfaceMuted,
                        )
                    },
                    actionLabel = "Add files",
                    onAction = actions::onPickFiles,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(spacing.sm),
                ) {
                    items(items = items, key = { it.key }) { item ->
                        SelectedItemRow(
                            item = item,
                            onRemove = { actions.onRemoveItem(item.key) },
                        )
                    }
                }
            }

            Text(
                text = "Total: ${formatBytes(totalBytes)} · ${items.size} item${if (items.size == 1) "" else "s"}",
                style = typography.titleSmall,
                color = colors.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "Total transfer size ${formatBytes(totalBytes)} across ${items.size} items" },
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                OutlinedButton(
                    onClick = actions::onCancel,
                    modifier = Modifier.weight(1f),
                    shape = shapes.medium,
                ) {
                    Text(text = "Cancel", style = typography.labelLarge)
                }
                Button(
                    onClick = actions::onContinue,
                    enabled = canContinue,
                    modifier = Modifier.weight(1f),
                    shape = shapes.medium,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = extended.accent,
                        contentColor = extended.onAccent,
                    ),
                ) {
                    Text(text = "Continue", style = typography.labelLarge)
                }
            }
            Spacer(Modifier.height(spacing.sm))
        }
    }
}

/** One validated item. Name is a safe label supplied by the owner (no URI/path). */
@Composable
private fun SelectedItemRow(
    item: UiSelectedItem,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val spacing = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation
    val typography = WormholeTheme.typography
    val icon: ImageVector = when {
        item.isDirectory -> WormholeIcons.Folder
        else -> WormholeIcons.File
    }
    val typeLabel = when {
        item.isDirectory -> "Folder"
        item.mimeType.isNullOrBlank() -> "File"
        else -> item.mimeType.substringAfter('/', item.mimeType).replace('_', ' ')
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = extended.surfaceRaised,
            contentColor = colors.onSurface,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.md, vertical = spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = extended.accent,
                modifier = Modifier
                    .size(spacing.lg)
                    .clearAndSetSemantics { },
            )
            Spacer(Modifier.width(spacing.sm))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.displayName,
                    style = typography.bodyLarge,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "$typeLabel · ${formatBytes(item.sizeBytes)}",
                    style = typography.bodySmall,
                    color = extended.onSurfaceMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                imageVector = WormholeIcons.Close,
                contentDescription = "Remove ${item.displayName}",
                onClick = onRemove,
                tint = extended.danger,
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun FileSelectionEmptyPreview() {
    WormholeTheme(darkTheme = false) {
        FileSelectionScreen(
            items = emptyList(),
            actions = FakeActions,
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun FileSelectionContentPreview() {
    WormholeTheme(darkTheme = true) {
        FileSelectionScreen(
            items = listOf(
                UiSelectedItem(
                    key = "1",
                    displayName = "holiday-photos.zip",
                    mimeType = "application/zip",
                    sizeBytes = 84L * 1024L * 1024L,
                ),
                UiSelectedItem(
                    key = "2",
                    displayName = "Meeting notes",
                    mimeType = "text/plain",
                    sizeBytes = 4096L,
                ),
                UiSelectedItem(
                    key = "3",
                    displayName = "Camera",
                    mimeType = null,
                    sizeBytes = 0L,
                    isDirectory = true,
                ),
            ),
            warnings = listOf("Skipped: unsupported type (sample.tmp)"),
            totalBytes = 84L * 1024L * 1024L + 4096L,
            actions = FakeActions,
        )
    }
}

/** Preview-only fake; never used in production. */
private object FakeActions : FileSelectionActions {
    override fun onPickFiles() = Unit
    override fun onPickDirectory() = Unit
    override fun onShareText() = Unit
    override fun onRemoveItem(key: String) = Unit
    override fun onClearAll() = Unit
    override fun onContinue() = Unit
    override fun onCancel() = Unit
}
