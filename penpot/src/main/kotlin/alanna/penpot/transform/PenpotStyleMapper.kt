package alanna.penpot.transform

import alanna.core.ir.BackgroundStyle
import alanna.core.ir.BorderStroke
import alanna.core.ir.ColorValue
import alanna.core.ir.CornerRadius
import alanna.core.ir.GradientOrientation
import alanna.core.ir.IrValue
import alanna.core.ir.LeafKind
import alanna.core.ir.PaddingEdge
import alanna.core.ir.StyleProperties
import alanna.core.ir.TextAlign
import alanna.core.ir.withAlpha
import alanna.design.DesignValues
import alanna.penpot.model.PenpotFill
import alanna.penpot.model.PenpotGradient
import alanna.penpot.model.PenpotGrowType
import alanna.penpot.model.PenpotItemSizing
import alanna.penpot.model.PenpotShape
import alanna.penpot.model.PenpotStroke
import alanna.penpot.model.PenpotTextContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import java.util.Locale
import kotlin.math.abs

/**
 * Maps Penpot fills, strokes, corner radii (`r1`..`r4`), clipping (`showContent`),
 * shadows, and rich-text content trees into canonical IR styles and typography.
 */
object PenpotStyleMapper {

    private const val GRADIENT_AXIS_TOLERANCE: Float = 0.05f
    private const val DEFAULT_FONT_WEIGHT: Int = 400
    private const val TOKEN_KEY_FILL: String = "fill"
    private const val TOKEN_KEY_STROKE_COLOR: String = "strokeColor"

    private val TEXT_JSON = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Extracted text wording and typography fields from a Penpot `content` tree.
     */
    data class ExtractedText(
        val text: String,
        val fontSizeSp: IrValue<Float>,
        val fontWeight: IrValue<Int>,
        val fontFamily: IrValue<String>,
        val lineHeightSp: IrValue<Float>,
        val color: IrValue<ColorValue>,
        val textAlign: IrValue<TextAlign>
    )

    /**
     * Extracts visual [StyleProperties] (background, corner radius, border, elevation, clipping) for [shape].
     */
    fun extractStyle(shape: PenpotShape): StyleProperties = StyleProperties(
        background = mapBackground(shape.fills, shape.opacity, fillTokenName = shape.appliedTokens[TOKEN_KEY_FILL]),
        cornerRadius = mapCornerRadius(shape),
        border = mapBorder(shape.strokes, strokeColorTokenName = shape.appliedTokens[TOKEN_KEY_STROKE_COLOR]),
        elevationDp = mapElevation(shape),
        clipsContent = shape.showContent == false
    )

    /**
     * Separates leaf icon tint from container background style so icon leaves expose `tint` consistently.
     */
    fun extractLeafTintAndStyle(kind: LeafKind, style: StyleProperties): Pair<IrValue<ColorValue>, StyleProperties> =
        DesignValues.extractLeafTintAndStyle(kind, style, "Penpot")

    /**
     * Extracts text wording and typography from a Penpot text shape's `content` tree.
     *
     * Reads `textAlign` from the `paragraph` node (falling back to the first text run), parses
     * string `fontSize`/`fontWeight`, and computes `lineHeightSp = fontSize * lineHeight`.
     */
    fun extractText(shape: PenpotShape): ExtractedText {
        val textContent = decodeTextContent(shape.content)
        val paragraphs = collectParagraphs(textContent)
        val combinedText = paragraphs.joinToString("\n") { paragraph ->
            val runText = paragraph.children.joinToString("") { it.text.orEmpty() }
            if (runText.isNotEmpty()) runText else paragraph.text.orEmpty()
        }
        val firstParagraph = paragraphs.firstOrNull()
        val firstRun = firstParagraph?.children?.firstOrNull()
        val rawFontSize = firstRun?.fontSize ?: firstParagraph?.fontSize
        val parsedFontSize = parsePositiveFloat(rawFontSize)
        val rawWeight = firstRun?.fontWeight ?: firstParagraph?.fontWeight
        val rawFamily = firstRun?.fontFamily ?: firstParagraph?.fontFamily
        val rawLineHeight = firstRun?.lineHeight ?: firstParagraph?.lineHeight
        val rawAlign = firstParagraph?.textAlign ?: firstRun?.textAlign
        val fills = firstRun?.fills?.ifEmpty { firstParagraph.fills }.orEmpty().ifEmpty { shape.fills }

        val hugsHorizontal = shape.textGrowType == PenpotGrowType.AUTO_WIDTH &&
            (shape.itemHSizing == null || shape.itemHSizing == PenpotItemSizing.AUTO)
        val textAlign = if (hugsHorizontal) IrValue.Absent else mapTextAlign(rawAlign)

        return ExtractedText(
            text = combinedText,
            fontSizeSp = mapFontSize(parsedFontSize),
            fontWeight = mapFontWeight(rawWeight),
            fontFamily = mapFontFamily(rawFamily),
            lineHeightSp = mapLineHeight(parsedFontSize, rawLineHeight),
            color = mapFillColor(fills, shape.opacity, fillTokenName = shape.appliedTokens[TOKEN_KEY_FILL]),
            textAlign = textAlign
        )
    }

    /**
     * Maps Penpot fills to a canonical [BackgroundStyle], ignoring image fills (handled as `LeafKind.IMAGE`).
     *
     * When [fillTokenName] is non-blank, solid fills emit [ColorValue.TokenRef] carrying the resolved hex.
     */
    fun mapBackground(
        fills: List<PenpotFill>,
        layerOpacity: Float = 1f,
        fillTokenName: String? = null
    ): IrValue<BackgroundStyle> {
        val visible = fills.filter { fill ->
            val op = fill.fillOpacity ?: 1f
            op > 0f && fill.fillImage == null && (fill.fillColor != null || fill.fillColorGradient != null)
        }
        val topFill = visible.lastOrNull() ?: return IrValue.Absent
        val gradient = topFill.fillColorGradient
        if (gradient != null) {
            return mapGradient(gradient, layerOpacity)
        }
        val hex = formatColorHex(topFill.fillColor, (topFill.fillOpacity ?: 1f) * layerOpacity)
            ?: return IrValue.Unknown("Penpot fill color is invalid")
        return IrValue.Known(BackgroundStyle.Solid(buildColorValue(hex, fillTokenName)))
    }

    /**
     * Maps the first visible solid fill color into a [ColorValue], applying fill and layer opacity.
     *
     * When [fillTokenName] is non-blank, emits [ColorValue.TokenRef] carrying the resolved hex.
     */
    fun mapFillColor(
        fills: List<PenpotFill>,
        layerOpacity: Float = 1f,
        fillTokenName: String? = null
    ): IrValue<ColorValue> {
        val fill = fills.lastOrNull { it.fillColor != null && (it.fillOpacity ?: 1f) > 0f }
            ?: return IrValue.Absent
        val hex = formatColorHex(fill.fillColor, (fill.fillOpacity ?: 1f) * layerOpacity)
            ?: return IrValue.Unknown("Penpot fill color is invalid")
        return IrValue.Known(buildColorValue(hex, fillTokenName))
    }

    private fun buildColorValue(hex: String, tokenName: String?): ColorValue {
        val trimmed = tokenName?.trim()
        return if (!trimmed.isNullOrEmpty()) {
            ColorValue.TokenRef(name = trimmed, resolvedHex = IrValue.Known(hex))
        } else {
            ColorValue.Literal(hex)
        }
    }

    /**
     * Formats a Penpot `#RRGGBB` hex string and opacity into canonical uppercase `#AARRGGBB`.
     */
    fun formatColorHex(rawHex: String?, opacity: Float = 1f): String? {
        val clean = rawHex?.trim()?.removePrefix("#") ?: return null
        if (clean.length != 6 || clean.any { !it.isDigit() && it.lowercaseChar() !in 'a'..'f' }) {
            return null
        }
        return withAlpha("#FF${clean.uppercase(Locale.ROOT)}", opacity)
    }

    private fun mapGradient(gradient: PenpotGradient, layerOpacity: Float): IrValue<BackgroundStyle> {
        if (!gradient.type.equals("linear", ignoreCase = true) || gradient.stops.size < 2) {
            return IrValue.Unknown("Penpot gradient type '${gradient.type}' is unsupported")
        }
        val orientation = resolveGradientOrientation(gradient)
            ?: return IrValue.Unknown("Penpot gradient direction is diagonal or unreadable")
        val colors = gradient.stops.map { stop ->
            val hex = formatColorHex(stop.color, (stop.opacity ?: 1f) * layerOpacity)
                ?: return IrValue.Unknown("Penpot gradient stop color is invalid")
            ColorValue.Literal(hex)
        }
        val offsets = gradient.stops.mapNotNull { it.offset?.takeIf { o -> o.isFinite() } }
        return IrValue.Known(
            BackgroundStyle.Gradient(
                colors = colors,
                orientation = orientation,
                stopOffsets = if (offsets.size == colors.size) offsets else emptyList()
            )
        )
    }

    private fun resolveGradientOrientation(gradient: PenpotGradient): GradientOrientation? {
        val sx = gradient.startX ?: return null
        val sy = gradient.startY ?: return null
        val ex = gradient.endX ?: return null
        val ey = gradient.endY ?: return null
        val dx = abs(ex - sx)
        val dy = abs(ey - sy)
        return when {
            dx <= GRADIENT_AXIS_TOLERANCE && dy > GRADIENT_AXIS_TOLERANCE -> GradientOrientation.VERTICAL
            dy <= GRADIENT_AXIS_TOLERANCE && dx > GRADIENT_AXIS_TOLERANCE -> GradientOrientation.HORIZONTAL
            else -> null
        }
    }

    private fun mapCornerRadius(shape: PenpotShape): IrValue<CornerRadius> {
        val radii = listOf(shape.r1, shape.r2, shape.r3, shape.r4)
        if (radii.all { it == null }) return IrValue.Absent
        val r1 = nonNegativeOrNull(shape.r1) ?: 0f
        val r2 = nonNegativeOrNull(shape.r2) ?: 0f
        val r3 = nonNegativeOrNull(shape.r3) ?: 0f
        val r4 = nonNegativeOrNull(shape.r4) ?: 0f
        if (r1 == 0f && r2 == 0f && r3 == 0f && r4 == 0f) return IrValue.Absent
        return IrValue.Known(
            CornerRadius(
                topStartDp = IrValue.Known(r1),
                topEndDp = IrValue.Known(r2),
                bottomEndDp = IrValue.Known(r3),
                bottomStartDp = IrValue.Known(r4)
            )
        )
    }

    private fun mapBorder(strokes: List<PenpotStroke>, strokeColorTokenName: String? = null): IrValue<BorderStroke> {
        val stroke = strokes.firstOrNull { it.isVisibleStroke() } ?: return IrValue.Absent
        val colorHex = formatColorHex(stroke.strokeColor, stroke.strokeOpacity ?: 1f)
            ?: return IrValue.Unknown("Penpot stroke color is invalid")
        val colorValue = buildColorValue(colorHex, strokeColorTokenName)
        val sideWidths = mapOf(
            PaddingEdge.TOP to nonNegativeOrNull(stroke.strokeWidthTop),
            PaddingEdge.END to nonNegativeOrNull(stroke.strokeWidthRight),
            PaddingEdge.BOTTOM to nonNegativeOrNull(stroke.strokeWidthBottom),
            PaddingEdge.START to nonNegativeOrNull(stroke.strokeWidthLeft)
        )
        val activeEdges = sideWidths.filterValues { it != null && it > 0f }
        if (activeEdges.isNotEmpty() && activeEdges.size < PaddingEdge.entries.size) {
            val width = activeEdges.values.filterNotNull().max()
            return IrValue.Known(
                BorderStroke(
                    widthDp = IrValue.Known(width),
                    color = IrValue.Known(colorValue),
                    edges = activeEdges.keys
                )
            )
        }
        val uniformWidth = nonNegativeOrNull(stroke.strokeWidth)
            ?: activeEdges.values.filterNotNull().firstOrNull()
            ?: return IrValue.Unknown("Penpot stroke width is missing")
        return IrValue.Known(BorderStroke(uniformWidth, colorValue))
    }

    private fun mapElevation(shape: PenpotShape): IrValue<Float> {
        val dropShadow = shape.shadow.firstOrNull { !it.hidden && it.style.equals("drop-shadow", ignoreCase = true) }
            ?: return IrValue.Absent
        val blur = nonNegativeOrNull(dropShadow.blur) ?: return IrValue.Absent
        return if (blur > 0f) IrValue.Known(blur) else IrValue.Absent
    }

    private fun decodeTextContent(raw: JsonElement?): PenpotTextContent? {
        val obj = raw as? JsonObject ?: return null
        return runCatching { TEXT_JSON.decodeFromJsonElement<PenpotTextContent>(obj) }.getOrNull()
    }

    private fun collectParagraphs(content: PenpotTextContent?): List<PenpotTextContent> {
        if (content == null) return emptyList()
        if (content.type == "paragraph") return listOf(content)
        return content.children.flatMap { collectParagraphs(it) }
    }

    private fun parsePositiveFloat(raw: String?): Float? {
        val cleaned = raw?.trim()?.removeSuffix("px")?.removeSuffix("sp") ?: return null
        val value = cleaned.toFloatOrNull() ?: return null
        return if (value.isFinite() && value > 0f) value else null
    }

    private fun mapFontSize(fontSize: Float?): IrValue<Float> =
        if (fontSize != null) IrValue.Known(fontSize) else IrValue.Unknown("Penpot font size is missing")

    private fun mapFontWeight(raw: String?): IrValue<Int> {
        val trimmed = raw?.trim()?.lowercase(Locale.ROOT) ?: return IrValue.Known(DEFAULT_FONT_WEIGHT)
        val numeric = trimmed.toIntOrNull()
        if (numeric != null && numeric in 100..1000) return IrValue.Known(numeric)
        return when (trimmed) {
            "normal", "regular" -> IrValue.Known(400)
            "medium" -> IrValue.Known(500)
            "semibold", "semi-bold" -> IrValue.Known(600)
            "bold" -> IrValue.Known(700)
            else -> IrValue.Unknown("Penpot font weight '$raw' could not be parsed")
        }
    }

    private fun mapFontFamily(raw: String?): IrValue<String> {
        val family = raw?.trim()
        return if (family.isNullOrEmpty()) IrValue.Absent else IrValue.Known(family)
    }

    private fun mapLineHeight(fontSize: Float?, rawLineHeight: String?): IrValue<Float> {
        val multiplier = parsePositiveFloat(rawLineHeight) ?: return IrValue.Absent
        val size = fontSize ?: return IrValue.Absent
        return IrValue.Known(size * multiplier)
    }

    private fun mapTextAlign(raw: String?): IrValue<TextAlign> = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        "left", "start" -> IrValue.Known(TextAlign.START)
        "center" -> IrValue.Known(TextAlign.CENTER)
        "right", "end" -> IrValue.Known(TextAlign.END)
        "justify" -> IrValue.Known(TextAlign.JUSTIFY)
        null, "" -> IrValue.Unknown("Penpot text alignment is missing")
        else -> IrValue.Unknown("Penpot text alignment '$raw' is unsupported")
    }
}
