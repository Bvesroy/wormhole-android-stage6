package com.wormhole.android.ui.theme

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Stage 7 icon vocabulary — the single map screens should use for semantic icons.
 *
 * Rule: if a control already has a visible text label, its icon is decorative
 * (`contentDescription = null`). If an icon stands alone, callers MUST provide a
 * content description. Icons never replace transfer status text or any other
 * information that must be announced by screen readers.
 */
object WormholeIcons {
    val Home: ImageVector = Icons.Filled.Home
    val Send: ImageVector = Icons.Filled.Send
    val Receive: ImageVector = Icons.Filled.Download
    val Transfers: ImageVector = Icons.Filled.SwapVert
    val History: ImageVector = Icons.Filled.History
    val Settings: ImageVector = Icons.Filled.Settings

    val Add: ImageVector = Icons.Filled.Add
    val Close: ImageVector = Icons.Filled.Close
    val Back: ImageVector = Icons.Filled.ArrowBack
    val More: ImageVector = Icons.Filled.MoreVert

    val File: ImageVector = Icons.Filled.Description
    val Folder: ImageVector = Icons.Filled.Folder
    val Attach: ImageVector = Icons.Filled.AttachFile
    val Text: ImageVector = Icons.Filled.Description

    val Copy: ImageVector = Icons.Filled.ContentCopy
    val Share: ImageVector = Icons.Filled.Share
    val Paste: ImageVector = Icons.Filled.ContentPaste
    val Qr: ImageVector = Icons.Filled.QrCode
    val Link: ImageVector = Icons.Filled.Link
    val View: ImageVector = Icons.Filled.Visibility

    val Search: ImageVector = Icons.Filled.Search
    val Delete: ImageVector = Icons.Filled.DeleteOutline
    val Save: ImageVector = Icons.Filled.SaveAlt
    val Open: ImageVector = Icons.Filled.OpenInNew
    val Refresh: ImageVector = Icons.Filled.Refresh
    val Info: ImageVector = Icons.Filled.Info
    val Error: ImageVector = Icons.Filled.ErrorOutline
    val Completed: ImageVector = Icons.Filled.CheckCircle
    val Cancelled: ImageVector = Icons.Filled.Cancel
}
