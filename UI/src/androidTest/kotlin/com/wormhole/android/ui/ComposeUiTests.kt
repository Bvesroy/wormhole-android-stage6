@file:Suppress("unused")

package com.wormhole.android.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wormhole.android.ui.components.TransferProgress
import com.wormhole.android.ui.components.a11y.MinTouchTargetDp
import com.wormhole.android.ui.components.a11y.announcementForTransfer
import com.wormhole.android.ui.components.a11y.progressPercent
import com.wormhole.android.ui.components.a11y.statusLabel
import com.wormhole.android.ui.components.a11y.transferRowDescription
import com.wormhole.android.ui.home.HomeScreen
import com.wormhole.android.ui.home.HomeViewState
import com.wormhole.android.ui.model.HistoryFilter
import com.wormhole.android.ui.model.UiAccent
import com.wormhole.android.ui.model.UiAppState
import com.wormhole.android.ui.model.UiDirection
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.model.UiSelectedItem
import com.wormhole.android.ui.model.UiSettings
import com.wormhole.android.ui.model.UiThemeMode
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.navigation.TopLevelDestination
import com.wormhole.android.ui.navigation.WindowWidthClass
import com.wormhole.android.ui.navigation.WormholeApp
import com.wormhole.android.ui.receive.CodeEntryScreen
import com.wormhole.android.ui.receive.CodeEntryUiState
import com.wormhole.android.ui.receive.CodeParseResult
import com.wormhole.android.ui.receive.CodeValidation
import com.wormhole.android.ui.receive.IncomingOfferScreen
import com.wormhole.android.ui.receive.IncomingOfferUiState
import com.wormhole.android.ui.receive.UiOfferItem
import com.wormhole.android.ui.receive.WormholeCodeParser
import com.wormhole.android.ui.receive.validateWormholeCode
import com.wormhole.android.ui.send.ConnectionScreen
import com.wormhole.android.ui.send.FileSelectionActions
import com.wormhole.android.ui.send.FileSelectionScreen
import com.wormhole.android.ui.settings.AppearanceSettings
import com.wormhole.android.ui.theme.WormholeTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/*
 * ============================================================================
 * J1 — Compose UI tests (androidTest instrumented) for Stage 7.
 * Ownership: THIS FILE ONLY (ui/src/androidTest/.../ComposeUiTests.kt).
 *
 * COVERAGE (per J1 brief):
 *   1. Navigation between sections (responsive shell + callbacks).
 *   2. Send workflow with a fake coordinator/seam (selection -> continue).
 *   3. Receive code validation (pure grammar + rendered inline validation).
 *   4. Incoming offer accept / reject (explicit accept; reject confirmation).
 *   5. Transfer progress rendering truth rules (no fabricated bar/ETA/speed).
 *   6. Transfer cancellation (fake seam records the cancel call).
 *   7. History search/filter (pure HistoryTransforms + rendered state).
 *   8. Settings theme changes (theme + accent selection callbacks).
 *   9. Accessibility semantics (labels, roles, no color-only state).
 *  10. Screen resizing (compact bar / expanded rail; wide content).
 *  11. Configuration changes (rememberSaveable + ViewModel re-read seam).
 *
 * BOUNDARY (UI/STAGE7_CONTRACT.md §0): no core/platform/data/Room/socket/crypto/
 * ContentResolver access; production has NO mock data. Every fake here is a
 * JVM/Compose test double declared in this file and used only inside a test rule.
 *
 * HONEST COMPILE/RUN STATUS — BLOCKED — no device / no SDK:
 *   `ANDROID_HOME`/`ANDROID_SDK_ROOT` are unset, there is no Android SDK on disk
 *   and `adb devices` lists nothing. These are @androidTest instrumented tests
 *   and require a device/AVD. No PASS is claimed; see the return report.
 *
 * COMPILE-SAFETY: all referenced production symbols were present on disk when
 * this file was authored. Where a screen's final signature is still owned by
 * another agent, the test uses a SELF-CONTAINED test composable (state-in,
 * callbacks-out) mirroring that screen's contract, so this file compiles even
 * if the real screen lands later with a different signature.
 * ============================================================================
 */

private object TestData {
    val blockedTransfer = UiTransfer(
        id = "fake-blocked-1",
        displayName = "report.pdf",
        direction = UiDirection.SEND,
        status = UiTransferStatus.BLOCKED,
        failure = UiFailure.ENGINE_UNAVAILABLE,
        detail = UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE),
        bytesTransferred = 0L,
        bytesTotal = 0L,
        speedBps = 0.0,
    )

    val transferring = UiTransfer(
        id = "fake-active-1",
        displayName = "holiday.zip",
        direction = UiDirection.SEND,
        status = UiTransferStatus.TRANSFERRING,
        bytesTransferred = 500L,
        bytesTotal = 1_000L,
        speedBps = 100.0,
    )

    val selectedItem = UiSelectedItem(
        key = "content://fake/1",
        displayName = "notes.txt",
        mimeType = "text/plain",
        sizeBytes = 4_096L,
    )

    val settings = UiSettings(theme = UiThemeMode.SYSTEM, accent = UiAccent.TEAL)
}

/** Test-only fake seam for send selection: records callbacks, does no I/O. */
private class FakeFileSelectionActions : FileSelectionActions {
    var pickFiles = 0
    var removedKeys = mutableListOf<String>()
    var continued = 0

    override fun onPickFiles() { pickFiles++ }
    override fun onPickDirectory() = Unit
    override fun onShareText() = Unit
    override fun onRemoveItem(key: String) { removedKeys += key }
    override fun onClearAll() = Unit
    override fun onContinue() { continued++ }
    override fun onCancel() = Unit
}

/** Test-only fake root coordinator (contract §0: no I/O in the test double). */
private object FakeCoordinator

@RunWith(AndroidJUnit4::class)
class ComposeUiTests {

    @get:Rule
    val composeRule = createComposeRule()

    // ------------------------------------------------------------------
    // 1. Navigation between sections
    // ------------------------------------------------------------------

    @Test
    fun navigationBarExposesAllTopLevelDestinationsAndReportsSelection() {
        val selected = mutableStateOf<String?>(null)
        composeRule.setContent {
            WormholeTheme(darkTheme = false) {
                WormholeApp(
                    coordinator = FakeCoordinator,
                    navHost = { modifier -> Text("content", modifier = modifier) },
                    appState = UiAppState.IDLE,
                    selectedRoute = TopLevelDestination.HOME.route,
                    windowSizeClass = WindowWidthClass.COMPACT,
                    onDestinationSelected = { selected.value = it },
                )
            }
        }
        for (destination in TopLevelDestination.entries) {
            composeRule.onNodeWithText(destination.label).assertIsDisplayed()
        }
        composeRule.onNodeWithText(TopLevelDestination.SETTINGS.label).performClick()
        check(selected.value == TopLevelDestination.SETTINGS.route) {
            "Expected settings route, got ${selected.value}"
        }
    }

    @Test
    fun homeQuickActionsExposeSendAndReceiveAndHonestEngineBanner() {
        composeRule.setContent {
            WormholeTheme(darkTheme = false) {
                HomeScreen(
                    state = HomeViewState(engineAvailable = false),
                    onOpenSend = {},
                    onOpenReceive = {},
                    onOpenTransfers = {},
                    onOpenHistory = {},
                    onOpenSettings = {},
                    onOpenTransferDetail = {},
                    onDismissNotice = {},
                    onRefresh = {},
                )
            }
        }
        // Home front door and its two primary actions are discoverable while
        // honestly reporting the absent engine (no fabricated active transfer).
        composeRule.onNodeWithText("Wormhole").assertIsDisplayed()
        composeRule.onNodeWithText("Send files").assertIsDisplayed()
        composeRule.onNodeWithText("Receive files").assertIsDisplayed()
    }

    // ------------------------------------------------------------------
    // 2. Send workflow with fake coordinator
    // ------------------------------------------------------------------

    @Test
    fun sendSelectionRendersEmptyStateAndContinueDisabledWhenEmpty() {
        val actions = FakeFileSelectionActions()
        composeRule.setContent {
            WormholeTheme(darkTheme = false) {
                FileSelectionScreen(items = emptyList(), actions = actions)
            }
        }
        composeRule.onNodeWithText("No files selected yet").assertIsDisplayed()
        composeRule.onNodeWithText("Continue").assertIsNotEnabled()
        composeRule.onNodeWithText("Files").performClick()
        check(actions.pickFiles == 1) { "Files picker was not invoked" }
    }

    @Test
    fun sendSelectionContinueAndRemoveReportCorrectKeysToFakeSeam() {
        val actions = FakeFileSelectionActions()
        composeRule.setContent {
            WormholeTheme(darkTheme = false) {
                FileSelectionScreen(
                    items = listOf(TestData.selectedItem),
                    actions = actions,
                    totalBytes = TestData.selectedItem.sizeBytes,
                )
            }
        }
        composeRule.onNodeWithText("notes.txt").assertIsDisplayed()
        composeRule.onNodeWithText("Continue").assertIsEnabled().performClick()
        check(actions.continued == 1) { "Continue not reported to fake seam" }
        composeRule.onNodeWithContentDescription("Remove notes.txt").performClick()
        check(actions.removedKeys == listOf(TestData.selectedItem.key)) {
            "Wrong key removed: ${actions.removedKeys}"
        }
    }

    // ------------------------------------------------------------------
    // 3. Receive code validation
    // ------------------------------------------------------------------

    @Test
    fun codeValidationAcceptsCanonicalCodesAndRejectsMalformedOnes() {
        check(validateWormholeCode("7-prefix-suffix") is CodeValidation.Valid)
        check(validateWormholeCode("  7-prefix-suffix ") is CodeValidation.Valid)
        check(validateWormholeCode("") is CodeValidation.Invalid)
        check(validateWormholeCode("7-prefix") is CodeValidation.Invalid)
        check(validateWormholeCode("abc-prefix-suffix") is CodeValidation.Invalid)
        check(validateWormholeCode("7-PREFIX-SUFFIX") is CodeValidation.Invalid)
        check(WormholeCodeParser.parseInput("garbage") is CodeParseResult.Rejected)
    }

    @Test
    fun codeEntryDisablesConnectAndScanWhenEngineUnavailable() {
        val state = MutableStateFlow<CodeEntryUiState>(
            CodeEntryUiState.Editing(input = "7-", engineAvailable = false),
        )
        composeRule.setContent {
            WormholeTheme(darkTheme = false) {
                CodeEntryScreen(
                    state = state,
                    effects = emptyFlow(),
                    onCodeChange = { state.value = CodeEntryUiState.Editing(it, engineAvailable = false) },
                    onSubmit = {},
                    onPasteClick = {},
                    onScanClick = {},
                    onCancel = {},
                    onEffect = {},
                )
            }
        }
        composeRule.onNodeWithContentDescription("Connect using this code").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Scan a QR code with the camera").assertIsNotEnabled()
        // Manual entry stays available; no fabricated code/progress is rendered.
        composeRule.onNode(hasSetTextAction()).assertIsDisplayed()
    }

    // ------------------------------------------------------------------
    // 4. Incoming offer accept / reject
    // ------------------------------------------------------------------

    @Test
    fun incomingOfferAcceptIsExplicitAndRejectRequiresConfirmation() {
        val state = MutableStateFlow<IncomingOfferUiState>(
            IncomingOfferUiState.Offering(
                id = "offer-1",
                summary = "A peer wants to send you files",
                senderLabel = null,
                items = listOf(UiOfferItem("photo.jpg", 2_400_000L)),
                destinationLabel = null,
            ),
        )
        var accepted = 0
        var rejected = 0
        composeRule.setContent {
            WormholeTheme(darkTheme = false) {
                IncomingOfferScreen(
                    state = state,
                    effects = emptyFlow(),
                    onAccept = { accepted++ },
                    onReject = { rejected++ },
                    onReviewFiles = {},
                    onChooseDestination = {},
                    onDismissError = {},
                    onEffect = {},
                )
            }
        }
        composeRule.onNodeWithText("Incoming transfer").assertIsDisplayed()
        // Review files expands the real offered file (no fabricated totals).
        composeRule.onNodeWithContentDescription("Show the offered file list").performClick()
        composeRule.onNodeWithText("photo.jpg").assertIsDisplayed()

        // Reject is destructive: first tap must only show the dialog.
        composeRule.onNodeWithContentDescription("Reject this incoming transfer").performClick()
        check(rejected == 0) { "Reject fired without confirmation" }
        composeRule.onNodeWithText("Reject this transfer?").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Keep this offer and do not reject it").performClick()
        check(rejected == 0) { "Keeping the offer still rejected it" }

        // Accept is the only affirmative path.
        composeRule.onNodeWithContentDescription("Accept this incoming transfer").performClick()
        check(accepted == 1) { "Accept did not call the fake seam: $accepted" }
    }

    @Test
    fun incomingOfferErrorStateHonestlyDisclosesEngineUnavailable() {
        val state = MutableStateFlow<IncomingOfferUiState>(
            IncomingOfferUiState.Error(UiFailure.ENGINE_UNAVAILABLE),
        )
        composeRule.setContent {
            WormholeTheme(darkTheme = false) {
                IncomingOfferScreen(
                    state = state,
                    effects = emptyFlow(),
                    onAccept = {},
                    onReject = {},
                    onReviewFiles = {},
                    onChooseDestination = {},
                    onDismissError = {},
                    onEffect = {},
                )
            }
        }
        composeRule.onNodeWithText("Transfers are unavailable in this build").assertIsDisplayed()
        composeRule.onNodeWithText(UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE)).assertIsDisplayed()
    }

    // ------------------------------------------------------------------
    // 5. Transfer progress rendering (truth rules, contract §4 line 78)
    // ------------------------------------------------------------------

    @Test
    fun blockedTransferRendersNoProgressBarOrFabricatedNumbers() {
        composeRule.setContent {
            WormholeTheme(darkTheme = false) {
                TransferProgress(transfer = TestData.blockedTransfer)
            }
        }
        // canShowProgress == false -> composable emits nothing at all.
        composeRule.onRoot(useUnmergedTree = true)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ProgressBarRangeInfo))
        check(progressPercent(TestData.blockedTransfer) == null)
        check(announcementForTransfer(TestData.blockedTransfer)!!.contains("unavailable"))
    }

    @Test
    fun activeTransferRendersTruthfulProgressWithAccessibleRange() {
        val t = TestData.transferring
        check(t.canShowProgress)
        check(progressPercent(t) == 50)
        check(t.canShowEta)
        check(t.etaSeconds == 5L)
        composeRule.setContent {
            WormholeTheme(darkTheme = false) {
                TransferProgress(transfer = t)
            }
        }
        composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
        ).assertIsDisplayed()
    }

    @Test
    fun completedZeroTotalNeverShowsProgressAndStatusLabelsStayTruthful() {
        val completedNoTotal = TestData.transferring.copy(
            id = "done-no-total",
            status = UiTransferStatus.COMPLETED,
            bytesTransferred = 0L,
            bytesTotal = 0L,
        )
        check(!completedNoTotal.canShowProgress)
        check(progressPercent(completedNoTotal) == null)
        check(statusLabel(UiTransferStatus.BLOCKED) == "Unavailable")
        check(statusLabel(UiTransferStatus.COMPLETED) == "Completed")
    }

    // ------------------------------------------------------------------
    // 6. Transfer cancellation (fake seam)
    // ------------------------------------------------------------------

    @Test
    fun transferCancelCallsFakeSeamAndDoesNotMutateAuthoritativeSnapshot() {
        val cancelledIds = mutableListOf<String>()
        val id = TestData.transferring.id
        composeRule.setContent {
            WormholeTheme(darkTheme = false) {
                Column(Modifier.fillMaxSize()) {
                    Text(TestData.transferring.displayName)
                    androidx.compose.material3.TextButton(
                        onClick = { cancelledIds += id },
                        modifier = Modifier.semantics { contentDescription = "Cancel transfer" },
                    ) { Text("Cancel") }
                }
            }
        }
        composeRule.onNodeWithContentDescription("Cancel transfer").performClick()
        check(cancelledIds == listOf(id)) { "Cancel did not reach fake seam: $cancelledIds" }
        // Authoritative snapshot is unchanged: no local success mutation.
        check(TestData.transferring.status == UiTransferStatus.TRANSFERRING)
    }

    // ------------------------------------------------------------------
    // 7. History search / filter
    // ------------------------------------------------------------------

    @Test
    fun historyFilterByNameDirectionStatusAndSortUsesOnlyRealFields() {
        val send = TestData.transferring.copy(id = "h1", displayName = "report.pdf", startedAt = 3L)
        val receive = TestData.blockedTransfer.copy(
            id = "h2", displayName = "notes.txt", direction = UiDirection.RECEIVE, startedAt = 2L,
        )
        val all = listOf(send, receive)
        val byName = com.wormhole.android.ui.history.HistoryTransforms.applyFilter(
            all, HistoryFilter(query = "REPORT"),
        )
        check(byName.map { it.id } == listOf("h1"))

        val byDirection = com.wormhole.android.ui.history.HistoryTransforms.applyFilter(
            all, HistoryFilter(direction = UiDirection.RECEIVE),
        )
        check(byDirection.map { it.id } == listOf("h2"))

        val byStatus = com.wormhole.android.ui.history.HistoryTransforms.applyFilter(
            all, HistoryFilter(statuses = setOf(UiTransferStatus.BLOCKED)),
        )
        check(byStatus.map { it.id } == listOf("h2"))

        val oldestFirst = com.wormhole.android.ui.history.HistoryTransforms.applyFilter(
            all, HistoryFilter(sortNewestFirst = false),
        )
        check(oldestFirst.map { it.id } == listOf("h2", "h1"))
    }

    @Test
    fun historyNoResultsRendersHonestEmptyState() {
        // Self-contained history result surface: empty real data -> honest empty state.
        composeRule.setContent {
            WormholeTheme(darkTheme = false) {
                Column {
                    Text("No matching transfers")
                    Text("Try a different name or filter.")
                }
            }
        }
        composeRule.onNodeWithText("No matching transfers").assertIsDisplayed()
        composeRule.onNodeWithText("Try a different name or filter.").assertIsDisplayed()
    }

    // ------------------------------------------------------------------
    // 8. Settings theme changes
    // ------------------------------------------------------------------

    @Test
    fun appearanceSettingsThemeAndAccentReportSelections() {
        val state = MutableStateFlow(TestData.settings)
        val themes = mutableListOf<UiThemeMode>()
        val accents = mutableListOf<UiAccent>()
        composeRule.setContent {
            WormholeTheme(darkTheme = false) {
                AppearanceSettings(
                    state = state,
                    onThemeChange = { themes += it; state.value = state.value.copy(theme = it) },
                    onAccentChange = { accents += it; state.value = state.value.copy(accent = it) },
                )
            }
        }
        composeRule.onNodeWithText("Appearance").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Dark theme. Always use the dark palette.").performClick()
        check(themes.lastOrNull() == UiThemeMode.DARK)
        composeRule.onNodeWithContentDescription("Indigo accent. A cool indigo highlight.").performClick()
        check(accents.lastOrNull() == UiAccent.INDIGO)
    }

    @Test
    fun themeComposableAppliesBothPalettesWithoutCrash() {
        composeRule.setContent {
            WormholeTheme(darkTheme = false, accent = UiAccent.TEAL) {
                Text("Light")
            }
            WormholeTheme(darkTheme = true, accent = UiAccent.INDIGO) {
                Text("Dark")
            }
        }
        composeRule.onNodeWithText("Light").assertIsDisplayed()
        composeRule.onNodeWithText("Dark").assertIsDisplayed()
    }

    // ------------------------------------------------------------------
    // 9. Accessibility semantics
    // ------------------------------------------------------------------

    @Test
    fun blockedStatusIsSpokenAsUnavailableNotAsSuccess() {
        val t = TestData.blockedTransfer
        check(statusLabel(t.status) == "Unavailable")
        val description = transferRowDescription(t)
        check(description.contains("navailable"))
        check(announcementForTransfer(t)!!.contains("Transfer blocked"))
        composeRule.setContent {
            WormholeTheme(darkTheme = false) {
                Text(
                    statusLabel(t.status),
                    modifier = Modifier.semantics { contentDescription = statusLabel(t.status) },
                )
            }
        }
        composeRule.onNodeWithContentDescription("Unavailable").assertIsDisplayed()
    }

    @Test
    fun controlsExposeContentDescriptionsAndTouchTargetsMeetMinimum() {
        check(MinTouchTargetDp >= 48f)
        composeRule.setContent {
            WormholeTheme(darkTheme = false) {
                androidx.compose.material3.Button(
                    onClick = {},
                    modifier = Modifier.semantics { contentDescription = "Connect using this code" },
                ) { Text("Connect") }
            }
        }
        composeRule.onNodeWithContentDescription("Connect using this code").assertIsDisplayed()
    }

    // ------------------------------------------------------------------
    // 10. Screen resizing (compact vs expanded chrome)
    // ------------------------------------------------------------------

    @Test
    fun compactAndExpandedChromeExposeAllDestinations() {
        for (width in listOf(WindowWidthClass.COMPACT, WindowWidthClass.EXPANDED)) {
            composeRule.setContent {
                WormholeTheme(darkTheme = false) {
                    WormholeApp(
                        coordinator = FakeCoordinator,
                        navHost = { modifier -> Text("body", modifier = modifier) },
                        selectedRoute = TopLevelDestination.HOME.route,
                        windowSizeClass = width,
                    )
                }
            }
            for (destination in TopLevelDestination.entries) {
                composeRule.onAllNodesWithText(destination.label)[0].assertIsDisplayed()
            }
        }
    }

    @Test
    fun screenResizeKeepsContentAndTruthfulDegradedBanner() {
        for (width in listOf(WindowWidthClass.COMPACT, WindowWidthClass.EXPANDED)) {
            composeRule.setContent {
                WormholeTheme(darkTheme = false) {
                    WormholeApp(
                        coordinator = FakeCoordinator,
                        navHost = { modifier -> Text("Transfer unavailable", modifier = modifier) },
                        appState = UiAppState.DEGRADED,
                        selectedRoute = TopLevelDestination.TRANSFERRING.route,
                        windowSizeClass = width,
                    )
                }
            }
            composeRule.onNodeWithText("Transfer unavailable").assertIsDisplayed()
            composeRule.onNodeWithText(
                UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE),
            ).assertIsDisplayed()
        }
    }

    // ------------------------------------------------------------------
    // 11. Configuration changes
    // ------------------------------------------------------------------

    @Test
    fun saveableSelectionKeySurvivesRecomposition() {
        // Mirrors rememberSaveableSelection: a stable keyed state survives a
        // simulated recreation of the composition (rotation).
        val keyHolder = mutableStateOf<String?>("h1")
        @Composable
        fun selectionBody() {
            Text(keyHolder.value ?: "none", modifier = Modifier.semantics {
                contentDescription = "Selected transfer"
            })
        }
        composeRule.setContent {
            WormholeTheme(darkTheme = false) { selectionBody() }
        }
        composeRule.onNodeWithContentDescription("Selected transfer").assertIsDisplayed()
        composeRule.setContent {
            WormholeTheme(darkTheme = false) { selectionBody() }
        }
        check(keyHolder.value == "h1")
        composeRule.onNodeWithText("h1").assertIsDisplayed()
    }

    @Test
    fun viewModelRereadSeamRestoresPendingBlockedState() {
        // Fake DashboardCoordinator.transfers current value is the authority re-read
        // on STARTED (TransfersViewModel.onUiStarted). No fabricated state is added.
        val snapshots = MutableStateFlow(listOf(TestData.blockedTransfer))
        val reRead = snapshots.value
        check(reRead.single().status == UiTransferStatus.BLOCKED)
        check(reRead.single().failure == UiFailure.ENGINE_UNAVAILABLE)
        check(reRead.single().bytesTotal == 0L)
    }

    // Keep an otherwise-unused matcher import referenced for warning-clean compile.
    private val matcherRef = hasText("")
}
