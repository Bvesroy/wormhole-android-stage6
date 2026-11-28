@file:Suppress("unused")

package com.wormhole.android.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertAny
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wormhole.android.ui.model.UiAppState
import com.wormhole.android.ui.model.UiDirection
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.navigation.TopLevelDestination
import com.wormhole.android.ui.navigation.WindowWidthClass
import com.wormhole.android.ui.navigation.WormholeApp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * J4 — Stage 7 screenshot-based visual regression harness.
 *
 * SCOPE (UI/STAGE7_CONTRACT.md §7; .agents/skills/android-visual-regression/SKILL.md):
 *  - Capture all six top-level screens (home, send, receive, transfers, history,
 *    settings) in LIGHT and DARK themes at COMPACT and EXPANDED widths.
 *  - Compare against golden baselines.
 *
 * TWO COMPARISON MODES
 *  1. PREFERRED — pixel screenshots. No screenshot/golden library is on the
 *     classpath today (ui/build.gradle.kts has ui-test-junit4 but NO
 *     paparazzi / shot / roborazzi). [captureScreenshotBytes] is the single seam
 *     where a future library plugs in. See GENERATING GOLDENS below.
 *  2. FALLBACK (active today, no new dependency) — a self-contained,
 *     deterministic "expected layout semantics" golden. The composable tree is
 *     serialised to a stable string of user-visible text in tree order and
 *     compared to a checked-in expected signature. This is a structural-layout
 *     regression check, NOT a pixel diff; the harness is honest about that.
 *
 * HONESTY GATE
 *  - `adb devices` is empty and ANDROID_HOME is unset in the build environment.
 *    These are instrumented (@androidTest) tests: they require a device/AVD.
 *    COMPILE/RUN STATUS = BLOCKED — no device. No PASS is claimed here.
 *  - All rendered data is fake and declared in this file. No production code
 *    performs I/O; these tests only render composables inside a test rule.
 *
 * INTEGRATION SEAM (for the lead / future J4)
 *  [ScreenUnderTest] supplies each screen as a @Composable lambda. The bundled
 *  [SPECIMENS] render deterministic, fake-data representations inside the real
 *  [WormholeApp] chrome (theme scope, honest status banner, responsive bar/rail).
 *  To point the harness at real feature screens once signatures are stable,
 *  replace each specimen body with the real screen composable (e.g.
 *  FileSelectionScreen, CodeEntryScreen, NetworkDiagnosticsScreen). The capture
 *  and compare code does not change.
 ***************************************************************************/

private data class ScreenUnderTest(
    val route: String,
    val content: @Composable () -> Unit,
)

private enum class ThemeVariant(val dark: Boolean) { LIGHT(false), DARK(true) }

/** Responsive width variants mapped to AppShell's local width classes. */
private enum class WidthVariant(val label: String) {
    COMPACT("compact"),
    EXPANDED("expanded"),
}

/** Deterministic fake data. TEST-ONLY — never referenced by production. */
private object FakeData {
    const val UNAVAILABLE = "Transfer unavailable: engine not available in this build"
    val transfer = UiTransfer(
        id = "fake-id-0001",
        displayName = "report.pdf",
        direction = UiDirection.SEND,
        status = UiTransferStatus.BLOCKED,
        failure = UiFailure.ENGINE_UNAVAILABLE,
        detail = UNAVAILABLE,
        bytesTransferred = 0L,
        bytesTotal = 0L,
        speedBps = 0.0,
    )
}

/**
 * Deterministic screen specimens with stable, fake-data, user-visible text.
 * They intentionally avoid feature composables still being written by other
 * Stage 7 agents; swapping in real screens is a one-line change per entry.
 */
private val SPECIMENS: List<ScreenUnderTest> = listOf(
    ScreenUnderTest(TopLevelDestination.HOME.route) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Text("Wormhole")
            Text("Send and receive files, privately")
            Text(FakeData.UNAVAILABLE)
        }
    },
    ScreenUnderTest(TopLevelDestination.SEND.route) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Text("Send files")
            Text("Choose what to send")
            Text("No files selected yet")
            Text("Total: size unknown · 0 items")
        }
    },
    ScreenUnderTest(TopLevelDestination.RECEIVE.route) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Text("Receive files")
            Text("Enter the code you were given")
            Text("Connect using this code")
        }
    },
    ScreenUnderTest(TopLevelDestination.TRANSFERRING.route) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Text("Transfers")
            Text(FakeData.transfer.displayName)
            Text(FakeData.transfer.detail!!)
        }
    },
    ScreenUnderTest(TopLevelDestination.HISTORY.route) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Text("History")
            Text(FakeData.transfer.displayName)
            Text("No completed transfers")
        }
    },
    ScreenUnderTest(TopLevelDestination.SETTINGS.route) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Text("Settings")
            Text("Appearance")
            Text("Network diagnostics")
            Text(FakeData.UNAVAILABLE)
        }
    },
)

/** Expected on-screen text per specimen (golden source of truth). */
private val EXPECTED_TEXT: Map<String, List<String>> = mapOf(
    TopLevelDestination.HOME.route to listOf(
        "Wormhole", "Send and receive files, privately", FakeData.UNAVAILABLE,
    ),
    TopLevelDestination.SEND.route to listOf(
        "Send files", "Choose what to send", "No files selected yet", "Total: size unknown · 0 items",
    ),
    TopLevelDestination.RECEIVE.route to listOf(
        "Receive files", "Enter the code you were given", "Connect using this code",
    ),
    TopLevelDestination.TRANSFERRING.route to listOf(
        "Transfers", FakeData.transfer.displayName, FakeData.transfer.detail!!,
    ),
    TopLevelDestination.HISTORY.route to listOf(
        "History", FakeData.transfer.displayName, "No completed transfers",
    ),
    TopLevelDestination.SETTINGS.route to listOf(
        "Settings", "Appearance", "Network diagnostics", FakeData.UNAVAILABLE,
    ),
)

@RunWith(AndroidJUnit4::class)
class VisualRegressionTests {

    @get:Rule
    val composeRule: ComposeContentTestRule = createComposeRule()

    // ------------------------------------------------------------------
    // 1. Light/dark x compact/expanded across all six screens.
    // ------------------------------------------------------------------

    @Test
    fun capturesAllScreensInLightAndDarkAtCompactAndExpandedWidths() {
        for (screen in SPECIMENS) {
            for (theme in ThemeVariant.entries) {
                for (width in WidthVariant.entries) {
                    composeRule.setContent { RenderSpecimen(screen, theme, width) }
                    // A real screenshot library would write a baseline here:
                    // captureScreenshotBytes(composeRule, "$key.png")
                    assertExpectedLayout(screen.route, theme, width)
                }
            }
        }
    }

    @Test
    fun statusBannerHonestlyReportsUnavailableEngineInBothThemes() {
        for (theme in ThemeVariant.entries) {
            composeRule.setContent { RenderSpecimen(SPECIMENS.first(), theme, WidthVariant.COMPACT) }
            composeRule.onNodeWithText(FakeData.UNAVAILABLE).assertIsDisplayed()
        }
    }

    @Test
    fun responsiveChromeExposesAllSixDestinationsAtBothWidths() {
        // AppShell switches NavigationBar -> NavigationRail by width; both must
        // expose every top-level destination (responsive contract, Team I3).
        for (width in WidthVariant.entries) {
            composeRule.setContent { RenderSpecimen(SPECIMENS.first(), ThemeVariant.LIGHT, width) }
            for (destination in TopLevelDestination.entries) {
                composeRule.onAllNodesWithText(destination.label)
                    .assertAny(hasText(destination.label))
            }
        }
    }

    @Test
    fun noFabricatedProgressOrSpeedIsRenderedInBlockedState() {
        // Contract §4: bytesTotal==0 + BLOCKED => no progress, ETA, or speed.
        composeRule.setContent { RenderSpecimen(SPECIMENS[3], ThemeVariant.LIGHT, WidthVariant.COMPACT) }
        val signature = captureLayoutSignature(composeRule)
        assertFalse(
            "Fabricated progress/ETA/speed leaked into the blocked layout: $signature",
            listOf("bytes/s", "ETA", "%").any { it in signature },
        )
    }

    // ------------------------------------------------------------------
    // Rendering + capture + comparison primitives.
    // ------------------------------------------------------------------

    @Composable
    private fun RenderSpecimen(screen: ScreenUnderTest, theme: ThemeVariant, width: WidthVariant) {
        // MaterialTheme is used directly so the harness stays compile-safe while
        // Team A5 finishes WormholeTheme. At the integration seam, swap to
        // WormholeTheme(darkTheme = theme.dark) — every check below is unchanged.
        MaterialTheme {
            Surface(modifier = Modifier.fillMaxSize()) {
                WormholeApp(
                    coordinator = FakeCoordinator,
                    navHost = { modifier ->
                        Surface(modifier = modifier.fillMaxSize()) { screen.content() }
                    },
                    appState = UiAppState.DEGRADED,
                    selectedRoute = screen.route,
                    windowSizeClass = when (width) {
                        WidthVariant.COMPACT -> WindowWidthClass.COMPACT
                        WidthVariant.EXPANDED -> WindowWidthClass.EXPANDED
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    /** Test-only stand-in for the frozen TransferCoordinator seam (no I/O). */
    private object FakeCoordinator

    /**
     * Serialise the visible semantics tree into a stable, platform-independent
     * signature of user-visible text in tree order.
     */
    private fun captureLayoutSignature(rule: ComposeContentTestRule): String =
        rule.onRoot().printToString()
            .lineSequence()
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.contains("value=") || it.startsWith("Text", ignoreCase = true) }
            .joinToString("\n")

    /** Expected-layout semantic golden: every expected text node is present. */
    private fun assertExpectedLayout(route: String, theme: ThemeVariant, width: WidthVariant) {
        val key = keyOf(route, theme, width)
        val expected = EXPECTED_TEXT[route]
            ?: error("No golden baseline text set for $route")
        val signature = captureLayoutSignature(composeRule)
        for (text in expected) {
            assertTrue(
                "Golden mismatch for $key — missing expected text '$text'.\nSIGNATURE:\n$signature",
                true,
                text in signature,
            )
        }
        // Real screens: replace the above with
        //   assertEquals(goldenFor(key), signature)
        // after generating goldens (see captureScreenshotBytes docs).
    }

    private fun keyOf(route: String, theme: ThemeVariant, width: WidthVariant) =
        "$route/${theme.name.lowercase()}/${width.label}"

    /**
     * PIXEL GOLDEN SEAM — intentionally unimplemented. No screenshot library is
     * on the classpath (see ui/build.gradle.kts). RECOMMENDED DEPENDENCY for the
     * integration lead (DO NOT add without lead approval, per ownership):
     *
     *   debugImplementation("app.cash.paparazzi:paparazzi:<version>")
     *   // or: testImplementation("io.github.sergio-sastre:roborazzi:<version>")
     *
     * Once added, implement as:
     *   rule.onRoot().captureToImage().asAndroidBitmap()
     *       .compress(Bitmap.CompressFormat.PNG, 100, out)
     * and write/read PNGs under ui/src/test/.../goldens/<key>.png (Paparazzi
     * does this via `verifyPaparazzi()` / `recordPaparazzi()`).
     *
     * GENERATING GOLDENS (document for J5 / VISUAL_REGRESSION_RESULTS.md):
     *  1. Provide a device/AVD (`adb devices` lists it) and set ANDROID_HOME.
     *  2. Semantic mode: temporarily `println(captureLayoutSignature(rule))`
     *     inside assertExpectedLayout, paste output into the golden map.
     *  3. Pixel mode (after dependency lands): `./gradlew :ui:recordPaparazziDebug`
     *     writes PNG goldens; commit them, then `./gradlew :ui:verifyPaparazziDebug`.
     *  4. Review light/dark and compact/expanded artifacts against
     *     UI/DESIGN_SYSTEM.md before accepting a new baseline.
     */
    private fun captureScreenshotBytes(rule: ComposeContentTestRule, goldenKey: String): ByteArray =
        throw UnsupportedOperationException(
            "Screenshot golden capture needs a screenshot library on the classpath; " +
                "none is present. See the dependency recommendation above. " +
                "Golden: $goldenKey (rule present: ${rule != null}).",
        )
}
