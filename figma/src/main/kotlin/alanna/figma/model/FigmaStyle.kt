package alanna.figma.model

import kotlinx.serialization.Serializable
import java.util.Locale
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
        val alpha = a ?: return null
        val red = r ?: return null
        val green = g ?: return null
        val blue = b ?: return null
        if (alpha !in 0f..1f || red !in 0f..1f || green !in 0f..1f || blue !in 0f..1f) return null

        val effectiveAlpha = (alpha * opacity * 255f).roundToInt()
        val rByte = (red * 255f).roundToInt()
        val gByte = (green * 255f).roundToInt()
        val bByte = (blue * 255f).roundToInt()
        return String.format(Locale.ROOT, "#%02X%02X%02X%02X", effectiveAlpha, rByte, gByte, bByte)
    }
}

/**
 * Stroke width per side of a layer, set when the sides have different widths, e.g. a cell with
 * `bottom = 0.5` and the other sides at `0` draws only a line under it.
 */
@Serializable
data class FigmaStrokeWeights(
    val top: Float = 0f,
    val right: Float = 0f,
    val bottom: Float = 0f,
    val left: Float = 0f
)

/**
 * Visual paint element (e.g., solid color, image fill, gradient) in Figma REST API.
 *
 * @property type Paint type (e.g., [FigmaPaintType.SOLID], [FigmaPaintType.IMAGE], [FigmaPaintType.GRADIENT_LINEAR]).
 * @property visible Whether this fill is currently visible in the design.
 * @property opacity Opacity multiplier for the fill [0.0 .. 1.0].
 * @property color Solid color payload if [type] is [FigmaPaintType.SOLID].
 */
@Serializable
data class FigmaPaint(
    val type: FigmaPaintType? = null,
    val visible: Boolean = true,
    val opacity: Float = 1f,
    val color: FigmaColor? = null,
    val gradientStops: List<FigmaGradientStop> = emptyList(),
    val gradientHandlePositions: List<FigmaGradientHandle> = emptyList()
)

/** A color at a position along a gradient axis. */
@Serializable
data class FigmaGradientStop(val position: Float, val color: FigmaColor)

/** A gradient handle in normalized design coordinates. */
@Serializable
data class FigmaGradientHandle(val x: Float, val y: Float)

/**
 * Typography styling attributes associated with a TEXT node in Figma REST API.
 *
 * @property fontFamily Name of the font family (e.g., "Inter", "Poppins", "Roboto").
 * @property fontPostScriptName PostScript name of the font.
 * @property fontWeight Numeric font weight (e.g., 400 for Regular, 700 for Bold).
 * @property fontSize Font size in density-independent pixels / points.
 * @property textAlignHorizontal Horizontal text alignment ([FigmaTextAlignHorizontal]).
 * @property textAlignVertical Vertical text alignment ([FigmaTextAlignVertical]).
 * @property letterSpacing Tracking / letter spacing in pixels.
 * @property lineHeightPx Line height in pixels.
 * @property lineHeightUnit Unit used to specify the line height, including intrinsic values.
 * @property textAutoResize How the text box grows with its text: `WIDTH_AND_HEIGHT` hugs the text,
 *   `HEIGHT` keeps the width and grows downwards, `NONE` and `TRUNCATE` keep a fixed box.
 */
@Serializable
data class FigmaTextStyle(
    val fontFamily: String? = null,
    val fontPostScriptName: String? = null,
    val fontWeight: Float? = null,
    val fontSize: Float? = null,
    val textAlignHorizontal: FigmaTextAlignHorizontal? = null,
    val textAlignVertical: FigmaTextAlignVertical? = null,
    val letterSpacing: Float? = null,
    val lineHeightPx: Float? = null,
    val lineHeightUnit: String? = null,
    val textAutoResize: String? = null
)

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
    val y: Float? = null,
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
