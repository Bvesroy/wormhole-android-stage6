@file:Suppress("unused")

package com.wormhole.android.ui.navigation

import androidx.core.net.toUri
import androidx.navigation.NavBackStackEntry
import com.wormhole.android.ui.model.UiDirection
import com.wormhole.android.ui.model.UiTransferStatus

/**
 * Team B1 — argument validation (UI/STAGE7_CONTRACT.md §3: "all validated; unknown
 * args → error/empty state, never crash").
 *
 * Every function here is total: it accepts null/garbage and returns a safe value or
 * an explicit [ValidationResult]. No function throws on user input. Secret-bearing
 * values (Wormhole codes) are never logged or included in error messages.
 */

/** Result type for validators that need to distinguish "absent" from "invalid". */
sealed interface ValidationResult<out T> {
    data class Valid<T>(val value: T) : ValidationResult<T>
    data object Missing : ValidationResult<Nothing>
    data object Invalid : ValidationResult<Nothing>
}

/** Maximum accepted length of a Wormhole code query parameter. */
private const val MAX_CODE_LENGTH = 512
/** Maximum accepted length of an opaque transfer id. */
private const val MAX_TRANSFER_ID_LENGTH = 256
/** Maximum accepted length of a settings section key. */
private const val MAX_SECTION_LENGTH = 64

/** Characters permitted in an opaque id — conservative: no whitespace, no control chars. */
private val SAFE_ID = Regex("^[A-Za-z0-9._~:-]{1,$MAX_TRANSFER_ID_LENGTH}$")
/** Wormhole codes are 'nameplate-rest' tokens: alphanumeric plus a few separators. */
private val SAFE_CODE = Regex("^[A-Za-z0-9._~+/-]{1,$MAX_CODE_LENGTH}$")

/** Read a nullable string argument defensively. */
private fun NavBackStackEntry.arg(key: String): String? =
    arguments?.getString(key)?.takeIf { it.isNotEmpty() }

/**
 * Validates a transfer id. Returns null for absent/malformed/oversized ids so the
 * caller renders an empty/error state instead of dereferencing a bad id.
 */
fun validTransferId(raw: String?): String? =
    raw?.takeIf { SAFE_ID.matches(it) }

fun transferIdOf(entry: NavBackStackEntry): String? = validTransferId(entry.arg(NavArgs.TRANSFER_ID))

/** Parses the `?id=` variant of the transfers route. */
fun transfersDetailIdOf(entry: NavBackStackEntry): String? = transferIdOf(entry)

/** Validates a settings section; unknown sections map to null → settings index state. */
fun validSettingsSection(raw: String?): String? =
    raw?.takeIf { it.length <= MAX_SECTION_LENGTH && it.matches(Regex("^[A-Za-z0-9_-]+$")) }

fun settingsSectionOf(entry: NavBackStackEntry): String? =
    validSettingsSection(entry.arg(NavArgs.SETTINGS_SECTION))

/** Known sections. Unknown-but-safe keys are allowed through; screens show an empty state. */
object SettingsSections {
    const val APPEARANCE = "appearance"
    const val TRANSFER = "transfer"
    const val NETWORK = "network"
    const val STORAGE = "storage"
    const val PRIVACY = "privacy"
    const val ABOUT = "about"

    val all = listOf(APPEARANCE, TRANSFER, NETWORK, STORAGE, PRIVACY, ABOUT)
    fun isKnown(section: String?): Boolean = section in all
}

/** Parse a history direction filter; unknown/missing → null (no filter). */
fun validDirection(raw: String?): UiDirection? = when (raw?.uppercase()) {
    "SEND" -> UiDirection.SEND
    "RECEIVE" -> UiDirection.RECEIVE
    else -> null
}

fun directionOf(entry: NavBackStackEntry): UiDirection? =
    validDirection(entry.arg(NavArgs.HISTORY_DIRECTION))

/** Parse a history status filter; unknown/missing → null (no filter). */
fun validStatus(raw: String?): UiTransferStatus? =
    raw?.uppercase()?.let { name -> UiTransferStatus.entries.firstOrNull { it.name == name } }

fun statusOf(entry: NavBackStackEntry): UiTransferStatus? =
    validStatus(entry.arg(NavArgs.HISTORY_STATUS))

/**
 * Validate a wormhole code supplied by the deep link. The code is a secret: this
 * function never logs it and never includes it in the returned error reason.
 */
fun validateWormholeCode(raw: String?): ValidationResult<String> = when {
    raw.isNullOrEmpty() -> ValidationResult.Missing
    raw.length > MAX_CODE_LENGTH || !SAFE_CODE.matches(raw) -> ValidationResult.Invalid
    else -> ValidationResult.Valid(raw)
}

/**
 * Parsed form of the validated deep link. [code] is present only when validation
 * succeeded. Builders must not print [code] in logs, analytics, or crash reports.
 */
data class ReceiveDeepLink(val code: String)

/**
 * Parse `wormhole://receive?code=...` defensively from a raw URI string.
 *
 * The URI is parsed with [String.toUri]; malformed input is caught and reported as
 * [ValidationResult.Invalid]. The host must be exactly `receive` and the scheme
 * exactly `wormhole`. Query keys are case-sensitive by contract.
 */
fun parseReceiveDeepLink(rawUri: String?): ValidationResult<ReceiveDeepLink> {
    if (rawUri.isNullOrEmpty()) return ValidationResult.Missing
    val uri = try {
        rawUri.toUri()
    } catch (_: RuntimeException) {
        return ValidationResult.Invalid
    }
    if (!uri.scheme.equals("wormhole", ignoreCase = true)) return ValidationResult.Invalid
    if (!uri.host.equals("receive", ignoreCase = true)) return ValidationResult.Invalid
    val codeParam = try {
        uri.getQueryParameter(NavArgs.RECEIVE_CODE)
    } catch (_: RuntimeException) {
        return ValidationResult.Invalid
    }
    return when (val result = validateWormholeCode(codeParam)) {
        is ValidationResult.Valid -> ValidationResult.Valid(ReceiveDeepLink(result.value))
        ValidationResult.Missing -> ValidationResult.Missing
        ValidationResult.Invalid -> ValidationResult.Invalid
    }
}

/** Safe display label for an error state — never includes the code. */
fun receiveDeepLinkErrorLabel(result: ValidationResult<*>): String = when (result) {
    is ValidationResult.Valid -> "Ready to receive"
    ValidationResult.Missing -> "Missing transfer code"
    ValidationResult.Invalid -> "Invalid transfer link"
}
