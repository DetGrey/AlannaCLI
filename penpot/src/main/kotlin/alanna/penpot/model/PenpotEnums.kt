package alanna.penpot.model

import java.util.Locale

/**
 * Recognized Penpot shape types in exported JSON documents.
 */
enum class PenpotShapeType {
    FRAME,
    GROUP,
    RECT,
    CIRCLE,
    TEXT,
    PATH,
    BOOL,
    IMAGE,
    SVG_RAW,
    UNKNOWN;

    companion object {
        /**
         * Maps a raw JSON `type` string (for example `"frame"`, `"rect"`, `"svg-raw"`) to a [PenpotShapeType].
         *
         * @param raw Raw JSON type value, or `null`.
         * @return Matching [PenpotShapeType], or [UNKNOWN] when absent or unrecognized.
         */
        fun fromRaw(raw: String?): PenpotShapeType = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "frame", "board" -> FRAME
            "group" -> GROUP
            "rect" -> RECT
            "circle" -> CIRCLE
            "text" -> TEXT
            "path" -> PATH
            "bool" -> BOOL
            "image" -> IMAGE
            "svg-raw" -> SVG_RAW
            else -> UNKNOWN
        }
    }
}

/**
 * Penpot container layout mode (`layout` field).
 */
enum class PenpotLayoutType {
    FLEX,
    GRID,
    UNKNOWN;

    companion object {
        /**
         * Maps a raw JSON `layout` value to a [PenpotLayoutType], or returns `null` when absent.
         */
        fun fromRawOrNull(raw: String?): PenpotLayoutType? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            null, "" -> null
            "flex" -> FLEX
            "grid" -> GRID
            else -> UNKNOWN
        }
    }
}

/**
 * Flex direction of a Penpot Flex container (`layoutFlexDir`).
 */
enum class PenpotFlexDir {
    ROW,
    ROW_REVERSE,
    COLUMN,
    COLUMN_REVERSE,
    UNKNOWN;

    /** `true` when this direction lays children out horizontally. */
    val isHorizontal: Boolean get() = this == ROW || this == ROW_REVERSE

    /** `true` when this direction lays children out vertically. */
    val isVertical: Boolean get() = this == COLUMN || this == COLUMN_REVERSE

    /** `true` when Penpot's reversed z-order `shapes` list must be reversed to match visual order. */
    val needsVisualReversal: Boolean get() = this == ROW || this == COLUMN

    companion object {
        /**
         * Maps a raw JSON `layoutFlexDir` value to a [PenpotFlexDir], or returns `null` when absent.
         */
        fun fromRawOrNull(raw: String?): PenpotFlexDir? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            null, "" -> null
            "row" -> ROW
            "row-reverse" -> ROW_REVERSE
            "column" -> COLUMN
            "column-reverse" -> COLUMN_REVERSE
            else -> UNKNOWN
        }
    }
}

/**
 * Flow direction of a Penpot CSS Grid container (`layoutGridDir`).
 *
 * `"row"` fills cells left-to-right across fixed columns (matching Compose `LazyVerticalGrid`);
 * `"column"` fills cells top-to-bottom across fixed rows (matching Compose `LazyHorizontalGrid`).
 */
enum class PenpotGridDir {
    ROW,
    COLUMN,
    UNKNOWN;

    companion object {
        /**
         * Maps a raw JSON `layoutGridDir` value to a [PenpotGridDir], or returns `null` when absent.
         */
        fun fromRawOrNull(raw: String?): PenpotGridDir? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            null, "" -> null
            "row" -> ROW
            "column" -> COLUMN
            else -> UNKNOWN
        }
    }
}

/**
 * Text box growth mode on a Penpot text shape (`growType`), mirroring Figma's `textAutoResize`.
 */
enum class PenpotGrowType {
    AUTO_WIDTH,
    AUTO_HEIGHT,
    FIXED,
    UNKNOWN;

    companion object {
        /**
         * Maps a raw JSON `growType` value (`"auto-width"`, `"auto-height"`, `"fixed"`) to a [PenpotGrowType].
         */
        fun fromRawOrNull(raw: String?): PenpotGrowType? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            null, "" -> null
            "auto-width" -> AUTO_WIDTH
            "auto-height" -> AUTO_HEIGHT
            "fixed" -> FIXED
            else -> UNKNOWN
        }
    }
}

/**
 * Per-axis sizing mode for a Penpot shape (`layoutItemHSizing` / `layoutItemVSizing`).
 */
enum class PenpotItemSizing {
    FIX,
    AUTO,
    FILL,
    UNKNOWN;

    companion object {
        /**
         * Maps a raw JSON sizing token (`"fix"`, `"auto"`, `"fill"`) to a [PenpotItemSizing].
         */
        fun fromRawOrNull(raw: String?): PenpotItemSizing? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            null, "" -> null
            "fix", "fixed" -> FIX
            "auto" -> AUTO
            "fill" -> FILL
            else -> UNKNOWN
        }
    }
}

/**
 * Flex wrap mode (`layoutWrapType`).
 */
enum class PenpotLayoutWrap {
    WRAP,
    NOWRAP,
    UNKNOWN;

    companion object {
        /**
         * Maps a raw JSON `layoutWrapType` value to a [PenpotLayoutWrap].
         */
        fun fromRawOrNull(raw: String?): PenpotLayoutWrap? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            null, "" -> null
            "wrap" -> WRAP
            "nowrap" -> NOWRAP
            else -> UNKNOWN
        }
    }
}

/**
 * Main-axis alignment token in Penpot Flex layouts (`layoutJustifyContent`).
 */
enum class PenpotJustifyContent {
    START,
    CENTER,
    END,
    SPACE_BETWEEN,
    SPACE_AROUND,
    SPACE_EVENLY,
    STRETCH,
    UNKNOWN;

    companion object {
        /**
         * Maps a raw JSON `layoutJustifyContent` value to a [PenpotJustifyContent].
         */
        fun fromRawOrNull(raw: String?): PenpotJustifyContent? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            null, "" -> null
            "start" -> START
            "center" -> CENTER
            "end" -> END
            "space-between" -> SPACE_BETWEEN
            "space-around" -> SPACE_AROUND
            "space-evenly" -> SPACE_EVENLY
            "stretch" -> STRETCH
            else -> UNKNOWN
        }
    }
}

/**
 * Cross-axis alignment token in Penpot Flex layouts (`layoutAlignItems`).
 */
enum class PenpotAlignItems {
    START,
    CENTER,
    END,
    STRETCH,
    UNKNOWN;

    companion object {
        /**
         * Maps a raw JSON `layoutAlignItems` value to a [PenpotAlignItems].
         */
        fun fromRawOrNull(raw: String?): PenpotAlignItems? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            null, "" -> null
            "start" -> START
            "center" -> CENTER
            "end" -> END
            "stretch" -> STRETCH
            else -> UNKNOWN
        }
    }
}
