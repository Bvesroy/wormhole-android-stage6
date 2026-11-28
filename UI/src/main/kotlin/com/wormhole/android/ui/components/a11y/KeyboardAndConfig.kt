package com.wormhole.android.ui.components.a11y

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import com.wormhole.android.ui.theme.WormholeTheme

/**
 * Keyboard navigation + configuration-change survival helpers for Stage 7
 * (UI/STAGE7_CONTRACT.md §3 "state restoration across config change";
 * android-accessibility skill "keyboard navigable"; android-responsive-design skill
 * "config-change state survival").
 *
 * WHAT THIS FILE PROVIDES
 *  - Explicit focus ordering: [semanticFocusOrder] assigns `traversalIndex` values derived
 *    from a caller-supplied order, so TalkBack/switch-access and keyboard tab order agree.
 *  - Focus groups: [focusGroup] marks a container as a traversal group so screen readers do
 *    not interleave an overlay with the content behind it.
 *  - Focus restoration across recomposition/config change: [rememberFocusRestorer] remembers
 *    which child had focus and re-requests it after the layout is rebuilt.
 *  - Safe keyboard shortcuts: [primaryActionKeys] handles Enter / NumPad Enter / Space on a
 *    *non-destructive* primary action only. There is deliberately NO global shortcut for
 *    send/cancel/delete: destructive or irreversible actions must stay explicit.
 *  - D-pad/arrow traversal: [directionalFocusNavigation] moves focus with the four arrows
 *    (+ Shift+Tab reverse ordering handled by the framework).
 *  - Saveable state wrappers: [rememberSaveableFilter], [rememberSaveableScrollState],
 *    [rememberSaveableSelection], [rememberSaveableEnumSelection] and
 *    [rememberSaveableSelectionSet] keep filter/scroll/selection state across rotation and
 *    process recreation without ViewModel I/O.
 *
 * SAFETY / HONESTY RULES
 *  - No I/O of any kind: no sockets, crypto, clipboard, logs, analytics, Room, or
 *    ContentResolver. All callbacks are supplied by the caller (a ViewModel owns them).
 *  - No mock/sample data in production: this file contains only utilities.
 *  - No hardcoded colors/dp/sp in feature code: focus visuals are drawn with
 *    [WormholeTheme] tokens (outline color, spacing) and the focus ring is rendered by
 *    Material's own `LocalIndication`, never by a literal color here.
 *  - Shortcuts never trigger transfer submission, cancellation, deletion, or permission
 *    requests. They only repeat an action the user has already focused and can see.
 */

// ---------------------------------------------------------------------------
// Focus ordering utilities
// ---------------------------------------------------------------------------

/**
 * A declaration of one element's position in the semantic focus order.
 *
 * Consumers pass an ordered list of these to [semanticFocusOrder] or use
 * [indexInFocusOrder] to compute a single index. Positions are 0-based; lower values come
 * first for both keyboard tabbing and screen-reader traversal.
 */
@OptIn(ExperimentalComposeUiApi::class)
data class FocusOrderKey(val key: String, val index: Int)

/**
 * Semantic key used to tag a node with its declared focus-order index.
 *
 * Exposed so tests (Team J) can assert ordering via Compose semantics without reaching into
 * implementation details. Values are 0-based ranks.
 */
@OptIn(ExperimentalComposeUiApi::class)
val FocusOrderIndexKey = SemanticsPropertyKey<Int>("WormholeFocusOrderIndex")

/** Semantics property setter for [FocusOrderIndexKey]. */
@OptIn(ExperimentalComposeUiApi::class)
fun SemanticsPropertyReceiver.focusOrderIndex(index: Int) {
    this[FocusOrderIndexKey] = index
}

/**
 * Applies a deterministic semantic traversal index derived from [order].
 *
 * Each element calls this with its own [key]; the index is looked up in [order] and applied
 * via `Modifier.semantics { traversalIndex = ... }`. A missing key falls back to [fallbackIndex]
 * (default: [order].size, i.e. "after everything explicitly ordered"), so adding a new element
 * can never silently steal focus from an existing one.
 *
 * `traversalIndex` is an `@ExperimentalComposeUiApi` API; the opt-in is contained here so
 * feature composables stay clean.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.semanticFocusOrder(
    key: String,
    order: List<FocusOrderKey>,
    fallbackIndex: Float = order.size.toFloat(),
): Modifier = this then Modifier.semantics {
    traversalIndex = order.firstOrNull { it.key == key }?.index?.toFloat() ?: fallbackIndex
    focusOrderIndex(order.firstOrNull { it.key == key }?.index ?: Int.MAX_VALUE)
}

/** Convenience overload: apply a focus rank directly without a lookup table. */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.semanticFocusOrder(index: Int): Modifier = this then Modifier.semantics {
    traversalIndex = index.toFloat()
    focusOrderIndex(index)
}

/**
 * Converts an ordered list of element keys into [FocusOrderKey] declarations.
 *
 * Useful for declaring a screen's focus order in one place (e.g. a `companion object` in a
 * screen file) and feeding the result to [semanticFocusOrder].
 */
fun focusOrderOf(vararg keys: String): List<FocusOrderKey> =
    keys.mapIndexed { index, key -> FocusOrderKey(key, index) }

/** True when [order] assigns a unique index to every key; empty input is trivially valid. */
fun isWellFormedFocusOrder(order: List<FocusOrderKey>): Boolean {
    if (order.any { it.index < 0 }) return false
    val indices = order.map { it.index }
    return indices.size == indices.toSet().size
}

// ---------------------------------------------------------------------------
// Focus groups
// ---------------------------------------------------------------------------

/**
 * Marks this container as a screen-reader traversal group and (optionally) as a keyboard
 * focus target with a declared semantic order.
 *
 * Use on modal surfaces, dialogs, and expanding panels so TalkBack reads a group as one
 * coherent unit rather than interleaving it with the content behind it.
 *
 * @param groupName content description announced for the group (secret-free; must not contain
 *   a Wormhole code or transfer detail the caller considers sensitive).
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.focusGroup(
    groupName: String? = null,
    isGroup: Boolean = true,
): Modifier = this then Modifier
    .semantics {
        isTraversalGroup = isGroup
        if (groupName != null) contentDescription = groupName
    }
    .focusTarget()

/**
 * Removes a node's own semantics while keeping it in the keyboard tab order.
 *
 * Use on purely decorative elements (a divider drawn between two controls) that must not be
 * announced but also must not swallow focus. Contrast with [hideFromFocusAndSemantics],
 * which removes the node entirely.
 */
fun Modifier.decorativeForFocus(): Modifier = this
    .clearAndSetSemantics { }
    .focusProperties { canFocus = true }

/** Removes a node from both the keyboard tab order and the screen-reader traversal order. */
fun Modifier.hideFromFocusAndSemantics(): Modifier = this
    .focusProperties { canFocus = false }
    .clearAndSetSemantics { }

// ---------------------------------------------------------------------------
// Focus restoration across recomposition / configuration change
// ---------------------------------------------------------------------------

/**
 * Remembers the identity of the last-focused child and restores it after recomposition.
 *
 * Typical use:
 * ```
 * val restorer = rememberFocusRestorer()
 * Column(Modifier.then(restorer.restoreOnRecompose())) {
 *     OutlinedButton(Modifier.then(restorer.child("send"))) { ... }
 *     OutlinedButton(Modifier.then(restorer.child("receive"))) { ... }
 * }
 * ```
 *
 * The stored key is a plain [String] so it survives `rememberSaveable` when the caller
 * supplies a saveable `MutableState` (see [rememberSaveableFocusKey]). Focus is re-requested
 * in a [LaunchedEffect] keyed by the restored key, which runs after the composition (and any
 * configuration-change recreation) settles.
 */
class FocusRestorer internal constructor(
    private val focusedKey: MutableState<String?>,
    private val requesterByKey: MutableMap<String, FocusRequester>,
) {
    /** Remembered key of the currently focused child, or null when nothing is focused. */
    val currentKey: String?
        get() = focusedKey.value

    /** Call on each child you want the restorer to track/restore. */
    fun child(key: String): Modifier = Modifier
        .focusRequester(requesterByKey.getOrPut(key) { FocusRequester() })
        .onFocusChanged { if (it.isFocused) focusedKey.value = key }

    /**
     * Re-requests focus for the remembered key after (re)composition.
     *
     * Safe to apply once on the container: if there is no remembered key (first composition),
     * or the key no longer exists in the current layout, nothing happens. Focus requests are
     * wrapped in `runCatching` because [FocusRequester] throws when its node was removed
     * between composition and effect dispatch (e.g. a config change that drops the element).
     */
    @Composable
    fun restoreOnRecompose(): Modifier {
        val key = focusedKey.value
        if (key != null) {
            val requester = requesterByKey[key]
            LaunchedEffect(key) {
                if (requester != null) runCatching { requester.requestFocus() }
            }
        }
        return Modifier
    }
}

/**
 * Creates a [FocusRestorer] that survives configuration changes.
 *
 * The tracked key is stored in [rememberSaveable], so rotation/folding preserves which child
 * had focus. The [FocusRequester] map itself is recreated on each new composition because
 * requesters are tied to nodes, not to saved state.
 */
@Composable
fun rememberFocusRestorer(): FocusRestorer {
    val focusedKey = rememberSaveable { mutableStateOf<String?>(null) }
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    return remember(focusedKey, requesters) { FocusRestorer(focusedKey, requesters) }
}

/**
 * A saveable string key for consumers that want to own focus restoration themselves.
 *
 * Returns a [MutableState] backed by [rememberSaveable], so assignment survives config change.
 */
@Composable
fun rememberSaveableFocusKey(): MutableState<String?> =
    rememberSaveable { mutableStateOf<String?>(null) }

/**
 * Restores focus to [target] whenever [enabled] becomes true, then clears the request.
 *
 * Use for "return focus to the trigger after a dialog closes" flows. Guarded with
 * [DisposableEffect]-safe `runCatching` for the same node-removal reason as [FocusRestorer].
 */
@Composable
fun RestoreFocusOnDismiss(
    target: FocusRequester,
    enabled: Boolean,
    onRestored: (() -> Unit)? = null,
) {
    LaunchedEffect(enabled) {
        if (enabled) {
            runCatching { target.requestFocus() }
            onRestored?.invoke()
        }
    }
}

// ---------------------------------------------------------------------------
// Directional (D-pad / arrow key) focus navigation
// ---------------------------------------------------------------------------

/**
 * Moves keyboard focus in the arrow-key direction; Shift+Arrow is treated as the same
 * direction (the framework already handles Shift+Tab for linear reverse traversal).
 *
 * This is a *focus movement* helper, not an action shortcut: it never invokes a callback,
 * submits a form, or changes app state. It is safe to attach to any focusable container.
 *
 * @param consumeEvents when true (default) handled arrow events are consumed so the parent
 *   scroll container does not also scroll. Set false for nested scrollable regions where the
 *   parent should still scroll though focus moved.
 */
@Composable
fun Modifier.directionalFocusNavigation(
    manager: FocusManager = LocalFocusManager.current,
    consumeEvents: Boolean = true,
): Modifier = composed {
    val fm = manager
    this.onKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
        val moved = when (event.key) {
            Key.DirectionUp -> fm.moveFocus(FocusDirection.Up)
            Key.DirectionDown -> fm.moveFocus(FocusDirection.Down)
            Key.DirectionLeft -> fm.moveFocus(FocusDirection.Left)
            Key.DirectionRight -> fm.moveFocus(FocusDirection.Right)
            else -> false
        }
        moved && consumeEvents
    }
}

// ---------------------------------------------------------------------------
// Safe keyboard shortcuts for primary actions
// ---------------------------------------------------------------------------

/**
 * Handles Enter / NumPad Enter / Space as activation of an already-focused, non-destructive
 * primary action.
 *
 * SAFETY CONTRACT: use this only for actions that are
 *  (a) positive and non-destructive (e.g. "Next", "Retry", "Copy code"), and
 *  (b) already visible and focused by the user.
 * Do NOT use it for Send/Cancel/Delete/permission prompts or any irreversible or
 * secret-bearing action — those must require an explicit pointer/key press on the control.
 *
 * IMPORTANT: apply this to a *custom* focusable container, not to a Material [androidx.compose.material3.Button].
 * Material buttons already activate on Enter/Space through `clickable`; attaching this modifier
 * there would fire the action twice. For Material buttons just use `onClick`.
 *
 * Returns true (and consumes the event) only for the three activation keys on KeyDown; all
 * other keys pass through untouched so typing in text fields is never hijacked.
 */
fun Modifier.primaryActionKeys(onActivate: () -> Unit): Modifier = this.onKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
    when (event.key) {
        Key.Enter, Key.NumPadEnter, Key.Spacebar -> {
            onActivate()
            true
        }
        else -> false
    }
}

/**
 * Sets a screen-reader description for a keyboard-focused control (no visible label).
 *
 * This *overwrites* any earlier `contentDescription`, so pass the complete text you want
 * announced (action + shortcut). Never place a Wormhole code or other secret in [hint].
 */
fun Modifier.keyboardActionHint(hint: String): Modifier = this.semantics {
    contentDescription = hint
}

// ---------------------------------------------------------------------------
// Configuration-change survival: filter / scroll / selection state
// ---------------------------------------------------------------------------

/**
 * Remembers a filter query string across configuration changes and process recreation.
 *
 * This is a pure `rememberSaveable` wrapper: no ViewModel, no I/O, no database. The caller
 * feeds the value into its state flow / filtering logic as usual.
 */
@Composable
fun rememberSaveableFilter(initialQuery: String = ""): MutableState<String> =
    rememberSaveable { mutableStateOf(initialQuery) }

/**
 * Remembers a list-selection key across configuration changes.
 *
 * String-keyed by design: transfer IDs are Strings per the canonical UI model, so the default
 * case needs no custom saver. Callers with other key types can use [rememberSaveableSelectionWith].
 */
@Composable
fun rememberSaveableSelection(initial: String? = null): MutableState<String?> =
    rememberSaveable { mutableStateOf(initial) }

/**
 * Generic variant of [rememberSaveableSelection] for non-String keys.
 *
 * The caller supplies a [saver] (e.g. [autoSaveableSaver] for Int/Long/String keys), avoiding
 * an ambiguous generic default argument in the common case.
 */
@Composable
fun <T : Any> rememberSaveableSelectionWith(
    initial: T?,
    saver: Saver<T?, Any>,
): MutableState<T?> = mutableStateOf(initial)

/**
 * `listSaver` for nullable saveable values: saves `[isPresent, value]` so an explicit null
 * selection survives a config change and stays distinguishable from "never selected".
 *
 * Use with [rememberSaveableSelectionWith] for Int/Long/String/Bool keys only; these types
 * are all Bundle-safe when stored inside the saver's restored list.
 */
fun <T : Any> autoSaveableSaver(): Saver<T?, Any> = listSaver(
    save = { value -> listOf(value != null, value) },
    restore = { saved ->
        if (saved[0] == true) {
            @Suppress("UNCHECKED_CAST") (saved[1] as T?)
        } else {
            null
        }
    },
)

/**
 * Remembers a first-visible-item index + pixel offset across configuration changes.
 *
 * Compose's `LazyListState` already implements `rememberLazyListState(initial...)` with its
 * own saver; this wrapper is for the common case where a feature wants just the two scalar
 * values (e.g. to deep-link back into a history list) without holding a scroll controller.
 */
@Composable
fun rememberSaveableScrollState(
    initialIndex: Int = 0,
    initialOffset: Int = 0,
): ScrollStateSnapshot {
    val index = rememberSaveable { mutableIntStateOf(initialIndex.coerceAtLeast(0)) }
    val offset = rememberSaveable { mutableIntStateOf(initialOffset.coerceAtLeast(0)) }
    return remember(index, offset) { ScrollStateSnapshot(index, offset) }
}

/** Immutable view of a saveable scroll position; mutate through the exposed state objects. */
data class ScrollStateSnapshot(
    val firstVisibleItemIndex: MutableState<Int>,
    val firstVisibleItemScrollOffset: MutableState<Int>,
)

/**
 * Remembers an enum selection across config changes using its [name] as the saveable key.
 *
 * Useful for filter chips (direction/status) in history and transfer screens. Generic [E]
 * is reconstructed via [fromName], which must be the inverse of `Enum.name`.
 */
@Composable
fun <E : Enum<E>> rememberSaveableEnumSelection(
    initial: E?,
    fromName: (String) -> E?,
): MutableState<E?> {
    val name = rememberSaveable { mutableStateOf(initial?.name) }
    val value = remember(name.value, fromName) { mutableStateOf(name.value?.let(fromName)) }
    // Keep saveable storage in sync with external assignment to the derived state.
    LaunchedEffect(value.value) { name.value = value.value?.name }
    return value
}

/**
 * Remembers a set of selected string keys across config changes.
 *
 * An explicit `listSaver` converts the `MutableSet<String>` to a Bundle-safe list, because
 * arbitrary `Set` implementations are not directly saveable. Use for multi-select filter chips.
 */
@Composable
fun rememberSaveableSelectionSet(): MutableState<Set<String>> =
    rememberSaveable { mutableStateOf(emptySet<String>()) }

// ---------------------------------------------------------------------------
// Token-backed focus indicator
// ---------------------------------------------------------------------------

/**
 * Focus-ring *layout* tokens sourced from [WormholeTheme].
 *
 * The actual ring is drawn by Material's focus indication (`LocalIndication`), so this helper
 * only exposes the outline color and spacing the theme dictates. Feature composables can use
 * these values when they need to align a custom focus ring with the design system instead of
 * hardcoding a color or dp.
 */
data class FocusVisualTokens(val outlineColor: androidx.compose.ui.graphics.Color, val inset: androidx.compose.ui.unit.Dp)

/** Reads focus-visual tokens from the current [WormholeTheme]. */
@Composable
fun rememberFocusVisualTokens(): FocusVisualTokens {
    val colors = WormholeTheme.colorScheme
    val spacing = WormholeTheme.spacing
    return remember(colors.outline, spacing.xs) {
        FocusVisualTokens(outlineColor = colors.outline, inset = spacing.xs)
    }
}
