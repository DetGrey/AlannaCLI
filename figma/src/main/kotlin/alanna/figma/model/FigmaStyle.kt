package alanna.figma.model

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/**
 * Normalized RGBA color representation from Figma REST API (values in 0.0 .. 1.0 range).
 *
 * @property r Red channel float [0.0 .. 1.0].
 * @property g Green channel float [0.0 .. 1.0].
 * @property b Blue channel float [0.0 .. 1.0].
 * @property a Alpha channel float [0.0 .. 1.0].
 */
@Serializable
data class FigmaColor(
    val r: Float? = null,
    val g: Float? = null,
    val b: Float? = null,
    val a: Float? = null
) {
    /**
     * Converts complete RGBA data into an ARGB hex string, or returns null if it cannot be read.
     */
    fun toArgbHex(opacity: Float = 1f): String? {
        // A missing channel does not tell us whether its value was zero.
        if (opacity !in 0f..1f) return null
        val alpha = a?.takeIf { it in 0f..1f } ?: return null
        val red = r.toByteValue() ?: return null
        val green = g.toByteValue() ?: return null
        val blue = b.toByteValue() ?: return null
        val effectiveAlpha = (alpha * opacity).toByteValue() ?: return null
        return String.format("#%02X%02X%02X%02X", effectiveAlpha, red, green, blue)
    }

    /**
     * Converts a channel in the zero-to-one range to an eight-bit value.
     */
    private fun Float?.toByteValue(): Int? = this?.takeIf { it in 0f..1f }?.let { (it * 255f).roundToInt() }
}

/**
 * Visual paint element (e.g., solid color, image fill, gradient) in Figma REST API.
 *
 * @property type Paint type (e.g., "SOLID", "IMAGE", "GRADIENT_LINEAR").
 * @property visible Whether this fill is currently visible in the design.
 * @property opacity Opacity multiplier for the fill [0.0 .. 1.0].
 * @property color Solid color payload if [type] is "SOLID".
 */
@Serializable
data class FigmaPaint(
    val type: String? = null,
    val visible: Boolean = true,
    val opacity: Float = 1f,
    val color: FigmaColor? = null
)

/**
 * Typography styling attributes associated with a TEXT node in Figma REST API.
 *
 * @property fontFamily Name of the font family (e.g., "Inter", "Poppins", "Roboto").
 * @property fontPostScriptName PostScript name of the font.
 * @property fontWeight Numeric font weight (e.g., 400 for Regular, 700 for Bold).
 * @property fontSize Font size in density-independent pixels / points.
 * @property textAlignHorizontal Horizontal text alignment ("LEFT", "CENTER", "RIGHT", "JUSTIFIED").
 * @property textAlignVertical Vertical text alignment ("TOP", "CENTER", "BOTTOM").
 * @property letterSpacing Tracking / letter spacing in pixels.
 * @property lineHeightPx Line height in pixels.
 */
@Serializable
data class FigmaTextStyle(
    val fontFamily: String? = null,
    val fontPostScriptName: String? = null,
    val fontWeight: Float? = null,
    val fontSize: Float? = null,
    val textAlignHorizontal: String? = null,
    val textAlignVertical: String? = null,
    val letterSpacing: Float? = null,
    val lineHeightPx: Float? = null
) {
    /**
     * Convenient integer representation of font weight, defaulting to 400 (normal/regular).
     */
    val fontWeightInt: Int
        get() = fontWeight?.roundToInt() ?: 400
}

/**
 * 2D bounding rectangle in absolute canvas coordinates.
 *
 * @property x X coordinate on the canvas.
 * @property y Y coordinate on the canvas.
 * @property width Width in density-independent pixels.
 * @property height Height in density-independent pixels.
 */
@Serializable
data class FigmaBoundingBox(
    val x: Float = 0f,
    val y: Float = 0f,
    val width: Float? = null,
    val height: Float? = null
)

/**
 * Override descriptor for Figma component instances.
 *
 * @property id The node ID being overridden.
 * @property overriddenFields List of field names overridden on this node.
 */
@Serializable
data class FigmaOverride(
    val id: String? = null,
    val overriddenFields: List<String> = emptyList()
)
