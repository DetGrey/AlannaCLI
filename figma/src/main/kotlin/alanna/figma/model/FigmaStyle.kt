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
    val r: Float = 0f,
    val g: Float = 0f,
    val b: Float = 0f,
    val a: Float = 1f
) {
    /**
     * Converts normalized RGBA components into an ARGB hexadecimal string (e.g., "#FF1A2B3C").
     */
    fun toArgbHex(): String {
        val alpha = (a.coerceIn(0f, 1f) * 255f).roundToInt()
        val red = (r.coerceIn(0f, 1f) * 255f).roundToInt()
        val green = (g.coerceIn(0f, 1f) * 255f).roundToInt()
        val blue = (b.coerceIn(0f, 1f) * 255f).roundToInt()
        return String.format("#%02X%02X%02X%02X", alpha, red, green, blue)
    }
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
    val type: String = "SOLID",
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
    val width: Float = 0f,
    val height: Float = 0f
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
