package alanna.diff.engine.scoring

import java.util.Locale

/** Layer names that only say what kind of layer it is, so two equal names are no evidence for a pair. */
private val GENERIC_LAYER_NAMES: Set<String> = setOf(
    "box", "row", "column", "frame", "group", "text", "icon", "image"
)

/**
 * Returns `true` when [figmaLabel] and [composeLabel] match case-insensitively after removing
 * spaces, hyphens, and underscores. A designer's layer name such as `Top app bar` or
 * `top-app-bar` therefore matches the Compose call `TopAppBar`.
 *
 * @param figmaLabel Figma layer name.
 * @param composeLabel Compose node name, usually the composable call name.
 * @return `true` when both labels are non-blank and equal after normalization.
 */
internal fun hasMatchingLabel(figmaLabel: String?, composeLabel: String?): Boolean {
    if (figmaLabel.isNullOrBlank() || composeLabel.isNullOrBlank()) return false
    val figmaKey = normalizeLabel(figmaLabel)
    val composeKey = normalizeLabel(composeLabel)
    return figmaKey.isNotEmpty() && figmaKey.equals(composeKey, ignoreCase = true)
}

/** Returns `true` when [name] holds at least one letter or digit, e.g. `Icon` but not `􀁣`. */
internal fun isLabel(name: String?): Boolean = name != null && name.any { it.isLetterOrDigit() }

/** Returns `true` when [rawName] is missing or only names a kind of layer, e.g. `Frame` or `icon`. */
internal fun isGenericLayerName(rawName: String?): Boolean =
    rawName.isNullOrBlank() || rawName.matchKey() in GENERIC_LAYER_NAMES

/** Removes word separators so `Top app bar`, `top_app_bar`, and `TopAppBar` compare equal. */
internal fun normalizeLabel(label: String): String =
    label.filterNot { it.isWhitespace() || it == '-' || it == '_' }

/** One or more spaces or line breaks after each other, also the soft line break U+2028 that Figma stores. */
private val WHITESPACE = Regex("[\\s\\p{Z}]+")

/**
 * Returns this text on one line without surrounding space, and with single spaces between the words. A designer
 * may break a line that Compose wraps by itself, so "Daily\ndeals" is the same text as "Daily deals".
 */
internal fun String.foldWhitespace(): String = trim().replace(WHITESPACE, " ")

/**
 * Returns this name or text in the form two sides are compared in: with folded whitespace and in lower case,
 * so " Add to\ncart" equals "ADD TO CART".
 */
internal fun String.matchKey(): String = foldWhitespace().lowercase(Locale.ROOT)
