package com.wormhole.android.ui.components.a11y

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.pow

/**
 * Accessibility tokens and *pure* contrast utilities for Stage 7
 * (UI/STAGE7_CONTRACT.md §2, android-accessibility skill).
 *
 * Design rules this file enforces:
 *  - Every interactive control has a touch target of at least [MinTouchTargetDp] = 48dp.
 *  - Normal body text requires >= [NormalTextContrast] = 4.5:1 foreground/background contrast.
 *  - Large text (>= 18sp regular or >= 14sp bold) and UI components (icons, strokes, focus
 *    indicators) require >= [LargeTextAndUiContrast] = 3:1.
 *  - Typography scales with the user's font-scale setting: sizes are expressed in [sp], never
 *    converted to px or dp; [scaledSp] only multiplies in `sp` space so scaling stays intact.
 *
 * This file contains NO I/O, NO Android framework calls and NO mock/sample production data.
 * Everything here is deterministic and unit-testable without a device.
 */

// ---------------------------------------------------------------------------
// Touch targets
// ---------------------------------------------------------------------------

/** Minimum recommended touch target size: 48dp (Material / WCAG 2.2 AA Target Size). */
const val MinTouchTargetDp: Float = 48f

/** Typed [Dp] form of [MinTouchTargetDp] for use in `Modifier.size(...)`. */
val MinTouchTarget: Dp = MinTouchTargetDp.dp

/**
 * Returns the larger of [requested] and the 48dp minimum.
 *
 * Use this for icon buttons, checkbox/switch thumb hit areas and any control whose visible
 * glyph is smaller than the recommended target. The *visual* size may stay small; the hit
 * area is what this guarantees.
 */
fun accessibleTouchTarget(requested: Dp): Dp =
    if (requested.value >= MinTouchTargetDp) requested else MinTouchTarget

/**
 * True when [size] satisfies the minimum touch-target requirement.
 *
 * The tolerance accommodates floating-point rounding when a `Dp` comes from a layout
 * measurement rather than a literal.
 */
fun isAccessibleTouchTarget(size: Dp, tolerance: Float = 0.01f): Boolean =
    size.value + tolerance >= MinTouchTargetDp

// ---------------------------------------------------------------------------
// Contrast thresholds (WCAG 2.2 AA)
// ---------------------------------------------------------------------------

/** Required contrast for normal-size text: 4.5:1. */
const val NormalTextContrast: Double = 4.5

/** Required contrast for large text (>=18sp / >=14sp bold) and non-text UI: 3:1. */
const val LargeTextAndUiContrast: Double = 3.0

/**
 * WCAG 2.x absolute luminance of an sRGB [Color].
 *
 * The alpha channel is intentionally ignored: a contrast ratio is defined for the
 * *composited* color, and callers must composite translucent colors against their actual
 * background before calling this function. Result is in [0.0, 1.0].
 *
 * Formula: for each channel c in {R,G,B}, let s = c/255; if s <= 0.03928 then
 * c_lin = s/12.92 else c_lin = ((s+0.055)/1.055)^2.4;
 * L = 0.2126*R_lin + 0.7152*G_lin + 0.0722*B_lin.
 */
fun relativeLuminance(color: Color): Double {
    fun channel(srgb: Float): Double {
        val s = srgb.coerceIn(0f, 1f).toDouble()
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * channel(color.red) +
        0.7152 * channel(color.green) +
        0.0722 * channel(color.blue)
}

/**
 * Pure WCAG contrast ratio between two opaque sRGB colors, in [1.0, 21.0].
 *
 * `(L_lighter + 0.05) / (L_darker + 0.05)`. Order of arguments is irrelevant.
 * Alpha is ignored by [relativeLuminance]; composite translucent colors first.
 */
fun contrastRatio(foreground: Color, background: Color): Double {
    val l1 = relativeLuminance(foreground)
    val l2 = relativeLuminance(background)
    val lighter = maxOf(l1, l2)
    val darker = minOf(l1, l2)
    return (lighter + 0.05) / (darker + 0.05)
}

/** Severity of a contrast check relative to the AA requirements above. */
enum class ContrastVerdict {
    /** Meets the stricter 4.5:1 normal-text threshold. */
    PASS_NORMAL_TEXT,

    /** Misses 4.5:1 but meets 3:1 — acceptable only for large text or UI components. */
    PASS_LARGE_TEXT_OR_UI_ONLY,

    /** Below 3:1 — fails WCAG AA for both text and non-text UI. */
    FAIL,
}

/**
 * Classifies a measured [ratio] against the AA thresholds.
 *
 * Callers choose [kind] to decide whether a 3:1 result is sufficient for their element.
 */
fun contrastVerdict(ratio: Double, kind: ContrastUsage): ContrastVerdict = when {
    ratio >= NormalTextContrast -> ContrastVerdict.PASS_NORMAL_TEXT
    ratio >= LargeTextAndUiContrast -> ContrastVerdict.PASS_LARGE_TEXT_OR_UI_ONLY
    else -> ContrastVerdict.FAIL
}

/** What a foreground/background pair is used for; decides which threshold applies. */
enum class ContrastUsage {
    /** Body / caption / label text: requires 4.5:1. */
    NORMAL_TEXT,

    /** >=18sp regular or >=14sp bold text: requires 3:1. */
    LARGE_TEXT,

    /** Icons, focus rings, component boundaries, progress tracks: requires 3:1. */
    UI_COMPONENT,
}

/** True when [ratio] clears the AA threshold for [kind]. */
fun meetsContrast(ratio: Double, kind: ContrastUsage): Boolean = when (kind) {
    ContrastUsage.NORMAL_TEXT -> ratio >= NormalTextContrast
    ContrastUsage.LARGE_TEXT, ContrastUsage.UI_COMPONENT -> ratio >= LargeTextAndUiContrast
}

/**
 * Picks whichever of [candidates] has the highest contrast against [background].
 *
 * Pure: returns null only when [candidates] is empty. Useful when an icon must be rendered
 * over a known surface (e.g. choosing `onAccent` vs neutral ink) without hardcoding colors
 * in feature composables — the candidate colors must still come from `WormholeTheme`.
 */
fun bestContrastingColor(background: Color, candidates: Iterable<Color>): Color? =
    candidates.maxByOrNull { contrastRatio(it, background) }

/**
 * Blends [foreground] over an opaque [background] using [alpha] in [0f, 1f].
 *
 * Use this to compute the actual composited color before measuring contrast — measuring a
 * translucent color directly would be meaningless. Result is opaque.
 */
fun compositeOver(background: Color, foreground: Color, alpha: Float): Color {
    val a = alpha.coerceIn(0f, 1f)
    fun mix(bg: Float, fg: Float) = fg * a + bg * (1f - a)
    return Color(
        red = mix(background.red, foreground.red),
        green = mix(background.green, foreground.green),
        blue = mix(background.blue, foreground.blue),
        alpha = 1f,
    )
}

// ---------------------------------------------------------------------------
// Font-scale-safe sizing
// ---------------------------------------------------------------------------

/**
 * Scales a text size in `sp` by a positive [factor], staying in `sp` space.
 *
 * Because the value remains [TextUnit] with `sp` as its type, the system font-scale
 * setting is still applied at render time. Never convert to px to "lock" a size.
 * A non-positive [factor] is clamped to 1f so text can never vanish.
 */
fun scaledSp(base: TextUnit, factor: Float): TextUnit {
    require(base.type == TextUnitType.Sp) { "scaledSp expects an sp value, got ${base.type}" }
    val safeFactor = if (factor > 0f) factor else 1f
    return (base.value * safeFactor).sp
}

/**
 * Scales a dimension in `dp` by a positive [factor].
 *
 * For *text* prefer [scaledSp]; this helper is for spacing/sizing that should grow with
 * a caller-controlled density factor but must still respect the 48dp touch minimum when
 * applied to a control — combine with [accessibleTouchTarget] for hit areas.
 */
fun scaledDp(base: Dp, factor: Float): Dp {
    val safeFactor = if (factor > 0f) factor else 1f
    return (base.value * safeFactor).dp
}

// ---------------------------------------------------------------------------
// Contrast audit
// ---------------------------------------------------------------------------

/** One foreground/background pairing submitted for audit. */
data class ContrastPair(
    /** Human-readable name of the pairing, e.g. `"onSurface / surface"` (for report output only). */
    val label: String,
    val foreground: Color,
    val background: Color,
    val usage: ContrastUsage,
)

/** Result for one audited [ContrastPair]. */
data class ContrastCheck(
    val label: String,
    val ratio: Double,
    val usage: ContrastUsage,
    val requiredRatio: Double,
    val verdict: ContrastVerdict,
) {
    /** Convenience: does this specific pairing pass its declared usage threshold? */
    val passes: Boolean
        get() = meetsContrast(ratio, usage)
}

/**
 * Immutable audit report for a set of color pairings.
 *
 * Contains no I/O: formatting or persisting this report is the caller's responsibility
 * (e.g. the Stage 7 `ACCESSIBILITY_AUDIT.md` author).
 */
data class ContrastReport(
    val checks: List<ContrastCheck>,
) {
    /** All checks whose pairing failed its declared usage threshold. */
    val failures: List<ContrastCheck>
        get() = checks.filter { !it.passes }

    /** True when every pairing meets its declared AA threshold; empty input trivially passes. */
    val allPass: Boolean
        get() = failures.isEmpty()

    /** Lowest measured ratio, or null when no pairs were supplied. */
    val minimumRatio: Double?
        get() = checks.minByOrNull { it.ratio }?.ratio
}

/**
 * Audits [pairs] into a [ContrastReport] using the pure WCAG calculation.
 *
 * @param pairs color pairings to audit; an empty list yields an empty, passing report.
 */
fun auditContrast(pairs: Iterable<ContrastPair>): ContrastReport =
    ContrastReport(
        checks = pairs.map { pair ->
            val ratio = contrastRatio(pair.foreground, pair.background)
            ContrastCheck(
                label = pair.label,
                ratio = ratio,
                usage = pair.usage,
                requiredRatio = when (pair.usage) {
                    ContrastUsage.NORMAL_TEXT -> NormalTextContrast
                    ContrastUsage.LARGE_TEXT, ContrastUsage.UI_COMPONENT -> LargeTextAndUiContrast
                },
                verdict = contrastVerdict(ratio, pair.usage),
            )
        },
    )

// ---------------------------------------------------------------------------
// Documented WormholeTheme color requirements
// ---------------------------------------------------------------------------

/*
 * WormholeTheme color contrast contract (theme/Color.kt + UI/STAGE7_CONTRACT.md §2).
 * These are expectations for theme authors and auditors, not data to be rendered.
 *
 * Normal text (>= 4.5:1):
 *   onSurface       / surface           — primary body text
 *   onBackground    / background        — primary text on app background
 *   onSurfaceMuted  / surface           — secondary text (theme documents ~7.94:1 light / 9.38:1 dark)
 *   onSurfaceDisabled / surface         — disabled text (theme documents ~4.6:1 light / 4.7:1 dark)
 *   onAccent        / accent            — text on filled accent controls
 *   onAccentContainer / accentContainer — text on accent containers
 *   onSuccess       / success           — success status text
 *   onDanger        / danger            — error status text
 *   onWarning       / warning           — warning status text
 *   success / danger / warning against background — status text colors (>= ~5.5:1 per theme docs)
 *
 * Large text and UI components (>= 3:1):
 *   outline / surfaceDeep               — focus indicators and component borders
 *   accent  / surface                   — icon-only buttons and active navigation indicators
 *   accentMuted / surface               — de-emphasized UI marks (verify per accent/theme before use)
 *   progress track/thumbs against their container — must be distinguishable without color alone
 *
 * Audit procedure: build ContrastPair values from WormholeTheme.colorScheme /
 * WormholeTheme.extendedColors for both darkTheme = false and true and for every
 * WormholeAccent, pass them to auditContrast, and record any failures in
 * UI/ACCESSIBILITY_AUDIT.md. Note that accentMuted/AMBER pairs are the likely edge cases.
 * Never hardcode palette literals here — read them from the theme so the audit tracks edits.
 */
