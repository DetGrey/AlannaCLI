package alanna.compose.parser

/**
 * Default values of Material 3 1.4.0 that Alanna gives a component or theme role when the code
 * does not set them, e.g. the 40dp minimum height of `Button` or the 12dp corners of `Card`.
 *
 * All values come from the Material 3 source at androidx commit `5113b82a`. Each nested object
 * names the component, and `docs/material3-defaults.md` lists every value with its source. To
 * follow another Material 3 version, change the values here and in that table.
 *
 * Sizes are in dp, line heights in sp, and colours are colour role names of the theme's colour
 * scheme, e.g. `"surface"` for `MaterialTheme.colorScheme.surface`.
 */
internal object Material3Defaults {

    /**
     * Smallest layout size that `Modifier.minimumInteractiveComponentSize()` reserves around a clickable
     * Material component, `LocalMinimumInteractiveComponentSize` (`InteractiveComponentSize.kt`).
     */
    const val MIN_INTERACTIVE_SIZE_DP: Float = 48f

    /** Corner radii of the default theme shapes, `MaterialTheme.shapes` (`ShapeTokens`). */
    object Shapes {
        const val EXTRA_SMALL_DP: Float = 4f
        const val SMALL_DP: Float = 8f
        const val MEDIUM_DP: Float = 12f
        const val LARGE_DP: Float = 16f
        const val EXTRA_LARGE_DP: Float = 28f
    }

    /**
     * Font weight and line height of each role in the default type scale, `MaterialTheme.typography`
     * (`TypeScaleTokens`), e.g. `bodyLarge` with weight 400 and a 24sp line height.
     */
    object Typography {
        private const val REGULAR = 400
        private const val MEDIUM = 500

        /** The type scale roles by name. */
        val STYLES: Map<String, ComposeTextStyle> = mapOf(
            "displayLarge" to ComposeTextStyle(fontWeight = REGULAR, lineHeightSp = 64f),
            "displayMedium" to ComposeTextStyle(fontWeight = REGULAR, lineHeightSp = 52f),
            "displaySmall" to ComposeTextStyle(fontWeight = REGULAR, lineHeightSp = 44f),
            "headlineLarge" to ComposeTextStyle(fontWeight = REGULAR, lineHeightSp = 40f),
            "headlineMedium" to ComposeTextStyle(fontWeight = REGULAR, lineHeightSp = 36f),
            "headlineSmall" to ComposeTextStyle(fontWeight = REGULAR, lineHeightSp = 32f),
            "titleLarge" to ComposeTextStyle(fontWeight = REGULAR, lineHeightSp = 28f),
            "titleMedium" to ComposeTextStyle(fontWeight = MEDIUM, lineHeightSp = 24f),
            "titleSmall" to ComposeTextStyle(fontWeight = MEDIUM, lineHeightSp = 20f),
            "bodyLarge" to ComposeTextStyle(fontWeight = REGULAR, lineHeightSp = 24f),
            "bodyMedium" to ComposeTextStyle(fontWeight = REGULAR, lineHeightSp = 20f),
            "bodySmall" to ComposeTextStyle(fontWeight = REGULAR, lineHeightSp = 16f),
            "labelLarge" to ComposeTextStyle(fontWeight = MEDIUM, lineHeightSp = 20f),
            "labelMedium" to ComposeTextStyle(fontWeight = MEDIUM, lineHeightSp = 16f),
            "labelSmall" to ComposeTextStyle(fontWeight = MEDIUM, lineHeightSp = 16f)
        )
    }

    /**
     * The outline that `OutlinedButton`, `OutlinedCard` and unselected chips draw by default:
     * 1dp in `outlineVariant`.
     */
    object Outline {
        const val WIDTH_DP: Float = 1f
        const val COLOR: String = "outlineVariant"
    }

    /** Text buttons: `Button`, `ElevatedButton`, `FilledTonalButton`, `OutlinedButton` and `TextButton` (`ButtonDefaults`). */
    object Button {
        /** Start and end padding of `ButtonDefaults.ContentPadding`. */
        const val HORIZONTAL_PADDING_DP: Float = 24f

        /** Start and end padding of `ButtonDefaults.TextButtonContentPadding`. */
        const val TEXT_BUTTON_HORIZONTAL_PADDING_DP: Float = 12f

        /** Top and bottom padding of both content paddings. */
        const val VERTICAL_PADDING_DP: Float = 8f

        /** Minimum drawn height, `ButtonDefaults.MinHeight`. */
        const val MIN_HEIGHT_DP: Float = 40f

        /** Touch target reserved around a button, `LocalMinimumInteractiveComponentSize`. */
        const val TOUCH_TARGET_DP: Float = MIN_INTERACTIVE_SIZE_DP
    }

    /** Icon buttons (`IconButton.kt`, `IconButtonDefaults`). */
    object IconButton {
        /** Size of `IconButton` and `IconToggleButton`, which is their touch target. */
        const val STANDARD_SIZE_DP: Float = 48f

        /** Size of the filled, tonal and outlined icon buttons, `IconButtonDefaults.smallContainerSize()`. */
        const val CONTAINER_SIZE_DP: Float = 40f
    }

    /** Floating action buttons (`FabBaselineTokens`, `FabSmallTokens`, `FabLargeTokens`, `ExtendedFabPrimaryTokens`). */
    object Fab {
        const val SIZE_DP: Float = 56f
        const val SMALL_SIZE_DP: Float = 40f
        const val LARGE_SIZE_DP: Float = 96f
        const val CORNER_RADIUS_DP: Float = Shapes.LARGE_DP
        const val SMALL_CORNER_RADIUS_DP: Float = Shapes.MEDIUM_DP
        const val LARGE_CORNER_RADIUS_DP: Float = Shapes.EXTRA_LARGE_DP

        /** Start and end padding of `ExtendedFloatingActionButton` with a content lambda. */
        const val EXTENDED_CONTENT_PADDING_DP: Float = 20f

        /** Start padding of `ExtendedFloatingActionButton` with `text` and `icon`, before the icon. */
        const val EXTENDED_ICON_START_PADDING_DP: Float = 16f

        /** End padding of `ExtendedFloatingActionButton` with `text` and `icon`, after the text. */
        const val EXTENDED_TEXT_END_PADDING_DP: Float = 20f

        /** Gap between the icon and label in `ExtendedFloatingActionButton` (`ExtendedFabIconPadding`). */
        const val EXTENDED_ICON_SPACING_DP: Float = 12f
    }

    /** `Card`, `ElevatedCard` and `OutlinedCard` (`CardDefaults.shape`). */
    object Card {
        const val CORNER_RADIUS_DP: Float = Shapes.MEDIUM_DP
    }

    /** `AssistChip`, `FilterChip`, `InputChip` and `SuggestionChip` (`Chip.kt`, `AssistChipTokens`). */
    object Chip {
        /** Start and end padding without a leading icon. */
        const val HORIZONTAL_PADDING_DP: Float = 16f

        /** Start padding before a leading icon. */
        const val LEADING_ICON_START_PADDING_DP: Float = 8f
        const val CORNER_RADIUS_DP: Float = Shapes.SMALL_DP

        /** Minimum height that the content is centred in (`AssistChipDefaults.Height`). */
        const val MIN_HEIGHT_DP: Float = 32f
    }

    /** `TopAppBar`, `MediumTopAppBar`, and `LargeTopAppBar` (`AppBarSmallTokens`, `AppBarMediumTokens`, `AppBarLargeTokens`). */
    object TopAppBar {
        const val HEIGHT_DP: Float = 64f
        const val MEDIUM_HEIGHT_DP: Float = 112f
        const val LARGE_HEIGHT_DP: Float = 152f
    }

    /** `Icon` without a size modifier whose painter has no size of its own (`SmallIconButtonTokens.IconSize`). */
    object Icon {
        const val SIZE_DP: Float = 24f
    }

    /** `Checkbox` and `TriStateCheckbox`: a 20dp box with 2dp padding on each side (`Checkbox.kt`). */
    object Checkbox {
        const val SIZE_DP: Float = 24f
    }

    /** `RadioButton`: a 20dp circle (`RadioButtonTokens.IconSize`) with 2dp padding on each side. */
    object RadioButton {
        const val SIZE_DP: Float = 24f
    }

    /** `Switch`: the size of its track (`SwitchTokens.TrackWidth`, `SwitchTokens.TrackHeight`). */
    object Switch {
        const val WIDTH_DP: Float = 52f
        const val HEIGHT_DP: Float = 32f
    }

    /** `HorizontalDivider` and `VerticalDivider` (`DividerDefaults.Thickness`, `DividerTokens`). */
    object Divider {
        const val THICKNESS_DP: Float = 1f
    }

    /** `ListItem` (`ListItem.kt`). */
    object ListItem {
        const val SIDE_PADDING_DP: Float = 16f

        /** Top and bottom padding with one or two lines. */
        const val VERTICAL_PADDING_DP: Float = 8f

        /** Top and bottom padding with three lines. */
        const val THREE_LINE_VERTICAL_PADDING_DP: Float = 12f

        /** Gap between the leading slot, the texts and the trailing slot. */
        const val SLOT_GAP_DP: Float = 16f
        const val ONE_LINE_MIN_HEIGHT_DP: Float = 56f
        const val TWO_LINE_MIN_HEIGHT_DP: Float = 72f
        const val THREE_LINE_MIN_HEIGHT_DP: Float = 88f
        const val CONTAINER_COLOR: String = "surface"
    }

    /** `DropdownMenu`, `ExposedDropdownMenu`, and `DropdownMenuItem` (`Menu.kt`, `MenuTokens`). */
    object MenuItem {
        const val SIDE_PADDING_DP: Float = 12f

        /** Gap between the leading icon, the text and the trailing icon. */
        const val SLOT_GAP_DP: Float = 12f
        const val MIN_HEIGHT_DP: Float = 48f
        const val MIN_WIDTH_DP: Float = 112f
        const val MAX_WIDTH_DP: Float = 280f

        /** Default container color of `DropdownMenu` and `ExposedDropdownMenu` (`MenuTokens.ContainerColor`). */
        const val CONTAINER_COLOR: String = "surfaceContainer"
    }

    /** `Tab` (`Tab.kt`). */
    object Tab {
        /** Start and end padding around the tab text. */
        const val TEXT_SIDE_PADDING_DP: Float = 16f

        /** Minimum height with a text or an icon. */
        const val SINGLE_SLOT_MIN_HEIGHT_DP: Float = 48f

        /** Minimum height with both an icon and a text. */
        const val ICON_AND_TEXT_MIN_HEIGHT_DP: Float = 72f

        /** Default start and end edge padding of scrollable tab rows (`TabRowDefaults.ScrollableTabRowEdgeStartPadding`). */
        const val SCROLLABLE_EDGE_PADDING_DP: Float = 52f
    }

    /** `Snackbar` (`Snackbar.kt`, `SnackbarTokens`). */
    object Snackbar {
        const val START_PADDING_DP: Float = 16f

        /** End padding without a dismiss button. With one it is 0dp. */
        const val END_PADDING_DP: Float = 8f
        const val MIN_HEIGHT_DP: Float = 48f
        const val CORNER_RADIUS_DP: Float = Shapes.EXTRA_SMALL_DP
        const val CONTAINER_COLOR: String = "inverseSurface"
    }

    /** `SearchBar`, `TopSearchBar`, `DockedSearchBar`, and `SearchBarDefaults.InputField` (`SearchBar.kt`). */
    object SearchBar {
        /** Height of the collapsed search bar input field (`SearchBarDefaults.InputFieldHeight`). */
        const val INPUT_FIELD_HEIGHT_DP: Float = 56f

        /** Corner radius of the pill-shaped search bar (`SearchBarTokens.ContainerShape`). */
        const val CORNER_RADIUS_DP: Float = Shapes.EXTRA_LARGE_DP
    }

    /** `SegmentedButton` (`SegmentedButton.kt`, `OutlinedSegmentedButtonTokens`). */
    object SegmentedButton {
        /** Minimum height of a segmented button (`OutlinedSegmentedButtonTokens.ContainerHeight`). */
        const val MIN_HEIGHT_DP: Float = 40f

        /** Gap between icon and label inside a segmented button. */
        const val ICON_SPACING_DP: Float = 8f
    }

    /** Navigation rails, short navigation bar, and navigation drawers (`NavigationRail.kt`, `NavigationDrawer.kt`, `ShortNavigationBar.kt`). */
    object Navigation {
        /** Minimum width of a compact `NavigationRail` (`NavigationRailBaselineTokens.ContainerWidth`). */
        const val RAIL_MIN_WIDTH_DP: Float = 80f

        /** Minimum height of `ShortNavigationBar`. */
        const val SHORT_BAR_MIN_HEIGHT_DP: Float = 64f

        /** Default width of `PermanentDrawerSheet`, `DismissibleDrawerSheet`, and `ModalDrawerSheet` (`NavigationDrawerTokens.ContainerWidth`). */
        const val DRAWER_WIDTH_DP: Float = 360f

        /** Default height of `NavigationDrawerItem` (`NavigationDrawerTokens.ActiveIndicatorHeight`). */
        const val DRAWER_ITEM_HEIGHT_DP: Float = 56f
    }

    /** `AlertDialog`, `DatePickerDialog`, and `TimePickerDialog` (`DialogTokens`). */
    object Dialog {
        /** Outer padding of `AlertDialog` (`DialogPadding`). */
        const val PADDING_DP: Float = 24f

        /** Container corner radius of Material 3 dialogs (`DialogTokens.ContainerShape`). */
        const val CORNER_RADIUS_DP: Float = Shapes.EXTRA_LARGE_DP

        /** Default container color of Material 3 dialogs (`DialogTokens.ContainerColor`). */
        const val CONTAINER_COLOR: String = "surfaceContainerHigh"
    }

    /** `RichTooltip` and `PlainTooltip` (`RichTooltipTokens`, `PlainTooltipTokens`). */
    object Tooltip {
        /** Corner radius of `RichTooltip` (`RichTooltipTokens.ContainerShape`). */
        const val RICH_CORNER_RADIUS_DP: Float = Shapes.MEDIUM_DP

        /** Corner radius of `PlainTooltip` (`PlainTooltipTokens.ContainerShape`). */
        const val PLAIN_CORNER_RADIUS_DP: Float = Shapes.EXTRA_SMALL_DP

        /** Default container color of `RichTooltip` (`RichTooltipTokens.ContainerColor`). */
        const val RICH_CONTAINER_COLOR: String = "surfaceContainer"

        /** Default container color of `PlainTooltip` (`PlainTooltipTokens.ContainerColor`). */
        const val PLAIN_CONTAINER_COLOR: String = "inverseSurface"
    }

    /** `VerticalDragHandle` (`VerticalDragHandleDefaults.Sizes.defaultSize`). */
    object DragHandle {
        const val VERTICAL_WIDTH_DP: Float = 4f
        const val VERTICAL_HEIGHT_DP: Float = 48f
    }
}
