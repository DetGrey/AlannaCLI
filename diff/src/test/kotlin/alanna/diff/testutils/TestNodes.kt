package alanna.diff.testutils

import alanna.core.ir.IrValue
import alanna.core.ir.TextNode

/** Font size of [text], in sp. */
private const val DEFAULT_FONT_SIZE_SP = 14f

/**
 * Creates a text with a known font size.
 */
internal fun text(value: String): TextNode = TextNode(value, IrValue.Known(DEFAULT_FONT_SIZE_SP))

/**
 * Creates a text whose font size is not set.
 */
internal fun textWithoutFontSize(value: String): TextNode = TextNode(value, IrValue.Absent)
