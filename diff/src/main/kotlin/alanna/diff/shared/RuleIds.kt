package alanna.diff.shared

/**
 * IDs of the findings that are given in the report, e.g. `SPACING_MISMATCH`.
 */
object RuleIds {

    /** Diagnostic ID emitted when known container layout directions disagree. */
    const val TOPOLOGY_DIRECTION_MISMATCH: String = "TOPOLOGY_DIRECTION_MISMATCH"

    /** Diagnostic ID emitted when Figma visible child count falls outside Compose's valid child range. */
    const val CHILD_COUNT_MISMATCH: String = "CHILD_COUNT_MISMATCH"

    /** Diagnostic ID emitted when known primary-axis alignments disagree. */
    const val ALIGNMENT_PRIMARY_MISMATCH: String = "ALIGNMENT_PRIMARY_MISMATCH"

    /** Diagnostic ID emitted when known counter-axis alignments disagree. */
    const val ALIGNMENT_COUNTER_MISMATCH: String = "ALIGNMENT_COUNTER_MISMATCH"

    /** Diagnostic ID emitted when Figma specifies a wrapping FlowLayout while Compose does not. */
    const val FLOW_LAYOUT_MISMATCH: String = "FLOW_LAYOUT_MISMATCH"

    /** Diagnostic ID emitted when known FlowLayout line spacings differ beyond dp tolerance. */
    const val FLOW_LINE_SPACING_MISMATCH: String = "FLOW_LINE_SPACING_MISMATCH"

    /** Diagnostic ID emitted when the number of grid columns or rows differs from the design. */
    const val GRID_SPAN_COUNT_MISMATCH: String = "GRID_SPAN_COUNT_MISMATCH"

    /** Finding recorded when the known Compose repeat count differs from the number of Figma groups. */
    const val REPEAT_COUNT_MISMATCH: String = "REPEAT_COUNT_MISMATCH"

    /** Finding recorded when a Compose child has no matching Figma child. */
    const val EXTRA_NODE_WARNING: String = "EXTRA_NODE_WARNING"

    /** Finding recorded when a Figma child has no matching Compose child. */
    const val MISSING_NODE_ERROR: String = "MISSING_NODE_ERROR"

    /** Finding recorded when children at the same matched position have incompatible types. */
    const val NODE_TYPE_MISMATCH: String = "NODE_TYPE_MISMATCH"

    /** Reports a visible fixed section moving across a repeated section. */
    const val CHILD_ORDER_MISMATCH: String = "CHILD_ORDER_MISMATCH"

    /** Diagnostic ID emitted when inter-child spacing differs beyond dp tolerance. */
    const val SPACING_MISMATCH: String = "SPACING_MISMATCH"

    /** Diagnostic ID emitted when top padding differs beyond dp tolerance. */
    const val PADDING_TOP_MISMATCH: String = "PADDING_TOP_MISMATCH"

    /** Diagnostic ID emitted when start padding differs beyond dp tolerance. */
    const val PADDING_START_MISMATCH: String = "PADDING_START_MISMATCH"

    /** Diagnostic ID emitted when bottom padding differs beyond dp tolerance. */
    const val PADDING_BOTTOM_MISMATCH: String = "PADDING_BOTTOM_MISMATCH"

    /** Diagnostic ID emitted when end padding differs beyond dp tolerance. */
    const val PADDING_END_MISMATCH: String = "PADDING_END_MISMATCH"

    /** Diagnostic ID emitted when top scroll content inset differs beyond dp tolerance. */
    const val SCROLL_INSET_TOP_MISMATCH: String = "SCROLL_INSET_TOP_MISMATCH"

    /** Diagnostic ID emitted when start scroll content inset differs beyond dp tolerance. */
    const val SCROLL_INSET_START_MISMATCH: String = "SCROLL_INSET_START_MISMATCH"

    /** Diagnostic ID emitted when bottom scroll content inset differs beyond dp tolerance. */
    const val SCROLL_INSET_BOTTOM_MISMATCH: String = "SCROLL_INSET_BOTTOM_MISMATCH"

    /** Diagnostic ID emitted when end scroll content inset differs beyond dp tolerance. */
    const val SCROLL_INSET_END_MISMATCH: String = "SCROLL_INSET_END_MISMATCH"

    /** Diagnostic ID emitted when horizontal sizing rules or fixed widths disagree. */
    const val SIZING_HORIZONTAL_MISMATCH: String = "SIZING_HORIZONTAL_MISMATCH"

    /** Diagnostic ID emitted when vertical sizing rules or fixed heights disagree. */
    const val SIZING_VERTICAL_MISMATCH: String = "SIZING_VERTICAL_MISMATCH"

    /** Diagnostic ID emitted when layout weights disagree or unconditional FILL is used without weight in multi-child containers. */
    const val LAYOUT_WEIGHT_MISMATCH: String = "LAYOUT_WEIGHT_MISMATCH"

    /** Diagnostic ID emitted when explicit aspect ratios differ beyond tolerance. */
    const val ASPECT_RATIO_MISMATCH: String = "ASPECT_RATIO_MISMATCH"

    /** Diagnostic warning ID emitted when Compose applies static coordinate offsets via `Modifier.offset`. */
    const val HARDCODED_OFFSET_WARNING: String = "HARDCODED_OFFSET_WARNING"

    /** Diagnostic ID emitted when solid background colors disagree. */
    const val BACKGROUND_COLOR_MISMATCH: String = "BACKGROUND_COLOR_MISMATCH"

    /** Diagnostic ID emitted when linear gradients differ, or when only one side has a gradient. */
    const val BACKGROUND_GRADIENT_MISMATCH: String = "BACKGROUND_GRADIENT_MISMATCH"

    /** Diagnostic ID emitted when text alignments differ after resolving start and end to left and right. */
    const val TEXT_ALIGNMENT_MISMATCH: String = "TEXT_ALIGNMENT_MISMATCH"

    /** Diagnostic ID emitted when text colors disagree. */
    const val TEXT_COLOR_MISMATCH: String = "TEXT_COLOR_MISMATCH"

    /** Diagnostic ID emitted when icon tint colors disagree. */
    const val ICON_TINT_MISMATCH: String = "ICON_TINT_MISMATCH"

    /** Diagnostic ID emitted when border stroke colors disagree. */
    const val BORDER_COLOR_MISMATCH: String = "BORDER_COLOR_MISMATCH"

    /** Diagnostic ID emitted when border stroke widths disagree beyond tolerance. */
    const val BORDER_WIDTH_MISMATCH: String = "BORDER_WIDTH_MISMATCH"

    /** Diagnostic ID emitted when text font sizes disagree beyond 0.1sp. */
    const val FONT_SIZE_MISMATCH: String = "FONT_SIZE_MISMATCH"

    /** Diagnostic ID emitted when text font weights disagree. */
    const val FONT_WEIGHT_MISMATCH: String = "FONT_WEIGHT_MISMATCH"

    /** Diagnostic ID emitted when known typeface families disagree. */
    const val FONT_FAMILY_MISMATCH: String = "FONT_FAMILY_MISMATCH"

    /** Diagnostic ID emitted when nominal line heights disagree beyond 0.1sp. */
    const val LINE_HEIGHT_MISMATCH: String = "LINE_HEIGHT_MISMATCH"

    /** Diagnostic ID emitted when uniform corner radii or circularity expectations disagree. */
    const val CORNER_RADIUS_MISMATCH: String = "CORNER_RADIUS_MISMATCH"

    /** Diagnostic ID emitted when asymmetric top-start corner radii disagree beyond tolerance. */
    const val CORNER_RADIUS_TOP_START_MISMATCH: String = "CORNER_RADIUS_TOP_START_MISMATCH"

    /** Diagnostic ID emitted when asymmetric top-end corner radii disagree beyond tolerance. */
    const val CORNER_RADIUS_TOP_END_MISMATCH: String = "CORNER_RADIUS_TOP_END_MISMATCH"

    /** Diagnostic ID emitted when asymmetric bottom-end corner radii disagree beyond tolerance. */
    const val CORNER_RADIUS_BOTTOM_END_MISMATCH: String = "CORNER_RADIUS_BOTTOM_END_MISMATCH"

    /** Diagnostic ID emitted when asymmetric bottom-start corner radii disagree beyond tolerance. */
    const val CORNER_RADIUS_BOTTOM_START_MISMATCH: String = "CORNER_RADIUS_BOTTOM_START_MISMATCH"

    /** Diagnostic warning ID emitted when Compose text specifies a hardcoded `.dp` font size. */
    const val HARDCODED_TEXT_DP_WARNING: String = "HARDCODED_TEXT_DP_WARNING"

    /** Diagnostic warning ID emitted when a redundant wrapper container was flattened pre-diff. */
    const val REDUNDANT_BOX_WARNING: String = "REDUNDANT_BOX_WARNING"

    /** Diagnostic warning ID emitted when an unresolved dimension token fell back to a heuristic dp value. */
    const val SUGGESTED_DIMENSION_TOKEN_WARNING: String = "SUGGESTED_DIMENSION_TOKEN_WARNING"
}
