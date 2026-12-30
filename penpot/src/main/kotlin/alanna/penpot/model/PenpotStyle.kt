package alanna.penpot.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * Axis-aligned selection rectangle (`selrect`) of a Penpot shape on the canvas.
 */
@Serializable
data class PenpotRect(
    val x: Float? = null,
    val y: Float? = null,
    val width: Float? = null,
    val height: Float? = null,
    val x1: Float? = null,
    val y1: Float? = null,
    val x2: Float? = null,
    val y2: Float? = null
)

/**
 * CSS-ordered container padding in Penpot (`p1` = top, `p2` = right/end, `p3` = bottom, `p4` = left/start).
 */
@Serializable
data class PenpotPadding(
    val p1: Float? = null,
    val p2: Float? = null,
    val p3: Float? = null,
    val p4: Float? = null
)

/**
 * Row and column gap values in a Penpot Flex or Grid container (`layoutGap`).
 */
@Serializable
data class PenpotGap(
    val rowGap: Float? = null,
    val columnGap: Float? = null
)

/**
 * CSS-ordered item margin in Penpot (`m1` = top, `m2` = right/end, `m3` = bottom, `m4` = left/start).
 */
@Serializable
data class PenpotMargin(
    val m1: Float? = null,
    val m2: Float? = null,
    val m3: Float? = null,
    val m4: Float? = null
)

/**
 * Single fill layer on a Penpot shape or text run.
 */
@Serializable
data class PenpotFill(
    val fillColor: String? = null,
    val fillOpacity: Float? = null,
    val fillColorGradient: PenpotGradient? = null,
    val fillImage: JsonObject? = null
)

/**
 * Gradient definition attached to a [PenpotFill].
 */
@Serializable
data class PenpotGradient(
    val type: String? = null,
    val startX: Float? = null,
    val startY: Float? = null,
    val endX: Float? = null,
    val endY: Float? = null,
    val stops: List<PenpotGradientStop> = emptyList()
)

/**
 * Single color stop inside a [PenpotGradient].
 */
@Serializable
data class PenpotGradientStop(
    val color: String? = null,
    val opacity: Float? = null,
    val offset: Float? = null
)

/**
 * Border stroke entry on a Penpot shape (`strokes`).
 */
@Serializable
data class PenpotStroke(
    val strokeColor: String? = null,
    val strokeOpacity: Float? = null,
    val strokeStyle: String? = null,
    val strokeWidth: Float? = null,
    val strokeWidthTop: Float? = null,
    val strokeWidthRight: Float? = null,
    val strokeWidthBottom: Float? = null,
    val strokeWidthLeft: Float? = null,
    val strokeAlignment: String? = null
)

/**
 * Drop or inner shadow effect entry on a Penpot shape (`shadow`).
 */
@Serializable
data class PenpotShadow(
    val hidden: Boolean = false,
    val style: String? = null,
    val offsetX: Float? = null,
    val offsetY: Float? = null,
    val blur: Float? = null,
    val spread: Float? = null
)

/**
 * Recursive node inside a Penpot text shape's `content` tree (`root` -> `paragraph-set` -> `paragraph` -> runs).
 */
@Serializable
data class PenpotTextContent(
    val type: String? = null,
    val verticalAlign: String? = null,
    val text: String? = null,
    val textAlign: String? = null,
    val fontSize: String? = null,
    val fontWeight: String? = null,
    val fontFamily: String? = null,
    val lineHeight: String? = null,
    val fills: List<PenpotFill> = emptyList(),
    val children: List<PenpotTextContent> = emptyList()
)
