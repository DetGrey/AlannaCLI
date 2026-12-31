package alanna.compose.parser.material3

import alanna.compose.parser.material3.Material3Defaults.Companion.DEFAULT
import alanna.compose.parser.material3.Material3Defaults.Companion.forVersion
import alanna.compose.parser.theme.ComposeTextStyle


// Corner radii of the default theme shapes (`ShapeTokens`). Components name the theme shape they use, e.g.
// `Card` with `medium`, so a theme with its own `medium` also changes the card.
private const val CORNER_EXTRA_SMALL_DP: Float = 4f
private const val CORNER_SMALL_DP: Float = 8f
private const val CORNER_MEDIUM_DP: Float = 12f
private const val CORNER_LARGE_DP: Float = 16f
private const val CORNER_EXTRA_LARGE_DP: Float = 28f

/**
 * Smallest layout size that `Modifier.minimumInteractiveComponentSize()` reserves around a clickable
 * Material component, `LocalMinimumInteractiveComponentSize` (`InteractiveComponentSize.kt`).
 */
private const val MIN_INTERACTIVE_DP: Float = 48f

/**
 * Default values of one Material 3 version that Alanna gives a component or theme role when the
 * code does not set them, e.g. the 40dp minimum height of `Button` or the 12dp corners of `Card`.
 *
 * The default arguments of this class are the values of Material 3 1.4.0, the template. Each
 * supported version is a copy of the template that changes only the values that differ in that
 * version, e.g. the `outline` border colour of 1.3. Get a set with [forVersion]. Handlers read it
 * from `TransformContext.material3`, so one run uses one version throughout.
 *
 * All values come from the Material 3 source at the release commit of each version. Each nested
 * class names the component, and `docs/material3-defaults.md` lists every value with its source.
 * To add a version or change a value, change it here and in that table.
 *
 * Sizes are in dp, line heights in sp, and colours are colour role names of the theme's colour
 * scheme, e.g. `"surface"` for `MaterialTheme.colorScheme.surface`. Shapes are names of the theme's
 * shapes, e.g. `"medium"` for `MaterialTheme.shapes.medium`.
 *
 * @property version The Material 3 minor version these values belong to, e.g. `1.4`.
 */
@ConsistentCopyVisibility
data class Material3Defaults private constructor(
    val version: Material3Version = Material3Version(major = 1, minor = 4),
    /** Smallest size reserved around a clickable component (`LocalMinimumInteractiveComponentSize`). */
    internal val minInteractiveSizeDp: Float = MIN_INTERACTIVE_DP,
    internal val shapes: Shapes = Shapes(),
    internal val typography: Typography = Typography(),
    internal val outline: Outline = Outline(),
    internal val button: Button = Button(),
    internal val iconButton: IconButton = IconButton(),
    internal val fab: Fab = Fab(),
    internal val card: Card = Card(),
    internal val chip: Chip = Chip(),
    internal val topAppBar: TopAppBar = TopAppBar(),
    internal val icon: Icon = Icon(),
    internal val checkbox: Checkbox = Checkbox(),
    internal val radioButton: RadioButton = RadioButton(),
    internal val switch: Switch = Switch(),
    internal val divider: Divider = Divider(),
    internal val listItem: ListItem = ListItem(),
    internal val menuItem: MenuItem = MenuItem(),
    internal val tab: Tab = Tab(),
    internal val snackbar: Snackbar = Snackbar(),
    internal val searchBar: SearchBar = SearchBar(),
    internal val segmentedButton: SegmentedButton = SegmentedButton(),
    internal val navigation: Navigation = Navigation(),
    internal val bottomAppBar: BottomAppBar = BottomAppBar(),
    internal val dialog: Dialog = Dialog(),
    internal val tooltip: Tooltip = Tooltip(),
    internal val dragHandle: DragHandle = DragHandle(),
    internal val badge: Badge = Badge(),
    internal val textField: TextField = TextField(),
    internal val bottomSheet: BottomSheet = BottomSheet()
) {

    /** Corner radii of the default theme shapes, `MaterialTheme.shapes` (`ShapeTokens`). */
    internal data class Shapes(
        val extraSmallDp: Float = CORNER_EXTRA_SMALL_DP,
        val smallDp: Float = CORNER_SMALL_DP,
        val mediumDp: Float = CORNER_MEDIUM_DP,
        val largeDp: Float = CORNER_LARGE_DP,
        val extraLargeDp: Float = CORNER_EXTRA_LARGE_DP
    )

    /**
     * Font weight and line height of each role in the default type scale, `MaterialTheme.typography`
     * (`TypeScaleTokens`), e.g. `bodyLarge` with weight 400 and a 24sp line height.
     *
     * @property styles The type scale roles by name.
     */
    internal data class Typography(
        val styles: Map<String, ComposeTextStyle> = mapOf(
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
    ) {
        /** Font weights of the type scale (`TypefaceTokens`). */
        private companion object {
            const val REGULAR = 400
            const val MEDIUM = 500
        }
    }

    /**
     * The outline that `OutlinedButton`, `OutlinedCard` and unselected chips draw by default.
     *
     * @property widthDp Width of the outline, also for `OutlinedCard`.
     * @property color Colour role of the outline of `OutlinedButton` and unselected chips:
     * `outlineVariant` from 1.4, and `outline` in 1.3 (`OutlinedButtonTokens.OutlineColor`,
     * `AssistChipTokens.FlatOutlineColor`). `OutlinedCard` uses [Card.borderColor].
     */
    internal data class Outline(
        val widthDp: Float = 1f,
        val color: String = "outlineVariant"
    )

    /** Text buttons: `Button`, `ElevatedButton`, `FilledTonalButton`, `OutlinedButton` and `TextButton` (`ButtonDefaults`). */
    internal data class Button(
        /** Start and end padding of `ButtonDefaults.ContentPadding`. */
        val horizontalPaddingDp: Float = 24f,
        /** Start and end padding of `ButtonDefaults.TextButtonContentPadding`. */
        val textButtonHorizontalPaddingDp: Float = 12f,
        /** Top and bottom padding of both content paddings. */
        val verticalPaddingDp: Float = 8f,
        /** Minimum drawn width, `ButtonDefaults.MinWidth`. */
        val minWidthDp: Float = 58f,
        /** Minimum drawn height, `ButtonDefaults.MinHeight`. */
        val minHeightDp: Float = 40f,
        /** Touch target reserved around a button, `LocalMinimumInteractiveComponentSize`. */
        val touchTargetDp: Float = MIN_INTERACTIVE_DP
    )

    /** Icon buttons (`IconButton.kt`, `IconButtonDefaults`). */
    internal data class IconButton(
        /** Size of `IconButton` and `IconToggleButton`, which is their touch target. */
        val standardSizeDp: Float = 48f,
        /** Size of the filled, tonal and outlined icon buttons, `IconButtonDefaults.smallContainerSize()`. */
        val containerSizeDp: Float = 40f
    )

    /** Floating action buttons (`FabBaselineTokens`, `FabSmallTokens`, `FabLargeTokens`, `ExtendedFabPrimaryTokens`). */
    internal data class Fab(
        val sizeDp: Float = 56f,
        val smallSizeDp: Float = 40f,
        val largeSizeDp: Float = 96f,
        val shape: String = "large",
        val smallShape: String = "medium",
        val largeShape: String = "extraLarge",
        /** Start and end padding of `ExtendedFloatingActionButton` with a content lambda. */
        val extendedContentPaddingDp: Float = 20f,
        /** Start padding of `ExtendedFloatingActionButton` with `text` and `icon`, before the icon. */
        val extendedIconStartPaddingDp: Float = 16f,
        /** End padding of `ExtendedFloatingActionButton` with `text` and `icon`, after the text. */
        val extendedTextEndPaddingDp: Float = 20f,
        /** Gap between the icon and label in `ExtendedFloatingActionButton` (`ExtendedFabIconPadding`). */
        val extendedIconSpacingDp: Float = 12f
    )

    /** `Card`, `ElevatedCard` and `OutlinedCard` (`CardDefaults.shape`). */
    internal data class Card(
        val shape: String = "medium",
        /** Border colour of `OutlinedCard`, `outlineVariant` since 1.2 (`OutlinedCardTokens.OutlineColor`). */
        val borderColor: String = "outlineVariant"
    )

    /** `AssistChip`, `FilterChip`, `InputChip` and `SuggestionChip` (`Chip.kt`, `AssistChipTokens`). */
    internal data class Chip(
        /** Start and end padding without a leading icon. */
        val horizontalPaddingDp: Float = 16f,
        /** Start padding before a leading icon. */
        val leadingIconStartPaddingDp: Float = 8f,
        /** Start and end padding of `InputChip` without an avatar or icon (`inputChipPadding` 4dp + label 8dp). */
        val inputHorizontalPaddingDp: Float = 12f,
        /** Start padding of `InputChip` before an `avatar` (`inputChipPadding`). */
        val inputAvatarStartPaddingDp: Float = 4f,
        /** Gap between the label and an icon beside it (`HorizontalElementsPadding` around the label). */
        val iconSpacingDp: Float = 8f,
        val shape: String = "small",
        /** Minimum height that the content is centred in (`AssistChipDefaults.Height`). */
        val minHeightDp: Float = 32f
    )

    /** `TopAppBar`, `CenterAlignedTopAppBar`, `MediumTopAppBar`, and `LargeTopAppBar` (`AppBarSmallTokens`, `AppBarMediumTokens`, `AppBarLargeTokens`). */
    internal data class TopAppBar(
        val heightDp: Float = 64f,
        val mediumHeightDp: Float = 112f,
        val largeHeightDp: Float = 152f,
        /** Default container colour of top app bars (`AppBarSmallTokens.ContainerColor`). */
        val containerColor: String = "surface"
    )

    /** `BottomAppBar` (`AppBar.kt`, `BottomAppBarTokens`). */
    internal data class BottomAppBar(
        val heightDp: Float = 80f,
        val containerColor: String = "surfaceContainer",
        /** Padding at the start, end and top (`BottomAppBarDefaults.ContentPadding`). There is none at the bottom. */
        val contentPaddingDp: Float = 4f,
        /** Extra space after the floating action button (`FABHorizontalPadding`). */
        val fabEndPaddingDp: Float = 12f
    )

    /** `Icon` without a size modifier whose painter has no size of its own (`SmallIconButtonTokens.IconSize`). */
    internal data class Icon(
        val sizeDp: Float = 24f
    )

    /** `Checkbox` and `TriStateCheckbox`: a 20dp box with 2dp padding on each side (`Checkbox.kt`). */
    internal data class Checkbox(
        val sizeDp: Float = 24f
    )

    /** `RadioButton`: a 20dp circle (`RadioButtonTokens.IconSize`) with 2dp padding on each side. */
    internal data class RadioButton(
        val sizeDp: Float = 24f
    )

    /** `Switch`: the size of its track (`SwitchTokens.TrackWidth`, `SwitchTokens.TrackHeight`). */
    internal data class Switch(
        val widthDp: Float = 52f,
        val heightDp: Float = 32f
    )

    /** `HorizontalDivider`, its old name `Divider`, and `VerticalDivider` (`DividerDefaults.Thickness`, `DividerDefaults.color`, `DividerTokens`). */
    internal data class Divider(
        val thicknessDp: Float = 1f,
        /** Default line colour (`DividerTokens.Color`). */
        val color: String = "outlineVariant"
    )

    /** `ListItem` (`ListItem.kt`). */
    internal data class ListItem(
        val sidePaddingDp: Float = 16f,
        /** Top and bottom padding with one or two lines. */
        val verticalPaddingDp: Float = 8f,
        /** Top and bottom padding with three lines. */
        val threeLineVerticalPaddingDp: Float = 12f,
        /** Gap between the leading slot, the texts and the trailing slot. */
        val slotGapDp: Float = 16f,
        val oneLineMinHeightDp: Float = 56f,
        val twoLineMinHeightDp: Float = 72f,
        val threeLineMinHeightDp: Float = 88f,
        val containerColor: String = "surface"
    )

    /** `DropdownMenu`, `ExposedDropdownMenu`, and `DropdownMenuItem` (`Menu.kt`, `MenuTokens`). */
    internal data class MenuItem(
        val sidePaddingDp: Float = 12f,
        /** Gap between the leading icon, the text and the trailing icon. */
        val slotGapDp: Float = 12f,
        val minHeightDp: Float = 48f,
        val minWidthDp: Float = 112f,
        val maxWidthDp: Float = 280f,
        /** Default container color of `DropdownMenu` and `ExposedDropdownMenu` (`MenuTokens.ContainerColor`). */
        val containerColor: String = "surfaceContainer",
        /** Default shape of `DropdownMenu` and `ExposedDropdownMenu` (`MenuTokens.ContainerShape`). */
        val shape: String = "extraSmall"
    )

    /** `Tab` (`Tab.kt`). */
    internal data class Tab(
        /** Start and end padding around the tab text. */
        val textSidePaddingDp: Float = 16f,
        /** Minimum height with a text or an icon. */
        val singleSlotMinHeightDp: Float = 48f,
        /** Minimum height with both an icon and a text. */
        val iconAndTextMinHeightDp: Float = 72f,
        /** Default start and end edge padding of scrollable tab rows (`TabRowDefaults.ScrollableTabRowEdgeStartPadding`). */
        val scrollableEdgePaddingDp: Float = 52f,
        /** Minimum width of a tab in a scrollable tab row (`TabRowDefaults.ScrollableTabRowMinTabWidth`). */
        val scrollableMinWidthDp: Float = 90f
    )

    /** `Snackbar` (`Snackbar.kt`, `SnackbarTokens`). */
    internal data class Snackbar(
        val startPaddingDp: Float = 16f,
        /** End padding without a dismiss button. With one it is 0dp. */
        val endPaddingDp: Float = 8f,
        val minHeightDp: Float = 48f,
        val shape: String = "extraSmall",
        val containerColor: String = "inverseSurface"
    )

    /** `SearchBar`, `TopSearchBar`, `DockedSearchBar`, and `SearchBarDefaults.InputField` (`SearchBar.kt`). */
    internal data class SearchBar(
        /** Height of the collapsed search bar input field (`SearchBarDefaults.InputFieldHeight`). */
        val inputFieldHeightDp: Float = 56f,
        /** Half of the 56dp height, because the bar is fully rounded (`SearchBarTokens.ContainerShape`). Not a theme shape. */
        val cornerRadiusDp: Float = 28f,
        /** Theme shape of `DockedSearchBar` (`SearchViewTokens.DockedContainerShape`). */
        val dockedShape: String = "extraLarge"
    )

    /** `SegmentedButton` (`SegmentedButton.kt`, `OutlinedSegmentedButtonTokens`). */
    internal data class SegmentedButton(
        /** Minimum height of a segmented button (`OutlinedSegmentedButtonTokens.ContainerHeight`). */
        val minHeightDp: Float = 40f,
        /** Gap between icon and label inside a segmented button. */
        val iconSpacingDp: Float = 8f
    )

    /** Navigation rails, navigation bars, and navigation drawers (`NavigationBar.kt`, `NavigationRail.kt`, `NavigationDrawer.kt`, `ShortNavigationBar.kt`). */
    internal data class Navigation(
        /** Minimum height of `NavigationBar` (`NavigationBarTokens.ContainerHeight`). */
        val barMinHeightDp: Float = 80f,
        /** Default container color of `NavigationBar` (`NavigationBarTokens.ContainerColor`). */
        val barContainerColor: String = "surfaceContainer",
        /** Minimum width of a compact `NavigationRail` (`NavigationRailBaselineTokens.ContainerWidth`). */
        val railMinWidthDp: Float = 80f,
        /** Minimum height of `ShortNavigationBar`. */
        val shortBarMinHeightDp: Float = 64f,
        /** Default width of `PermanentDrawerSheet`, `DismissibleDrawerSheet`, and `ModalDrawerSheet` (`NavigationDrawerTokens.ContainerWidth`). */
        val drawerWidthDp: Float = 360f,
        /** Default height of `NavigationDrawerItem` (`NavigationDrawerTokens.ActiveIndicatorHeight`). */
        val drawerItemHeightDp: Float = 56f
    )

    /** `AlertDialog`, `DatePickerDialog`, and `TimePickerDialog` (`DialogTokens`). */
    internal data class Dialog(
        /** Outer padding of `AlertDialog` (`DialogPadding`). */
        val paddingDp: Float = 24f,
        /** Theme shape of Material 3 dialogs (`DialogTokens.ContainerShape`, `DatePickerModalTokens.ContainerShape`). */
        val shape: String = "extraLarge",
        /** Default container color of Material 3 dialogs (`DialogTokens.ContainerColor`). */
        val containerColor: String = "surfaceContainerHigh"
    )

    /** `RichTooltip` and `PlainTooltip` (`RichTooltipTokens`, `PlainTooltipTokens`). */
    internal data class Tooltip(
        /** Theme shape of `RichTooltip` (`RichTooltipTokens.ContainerShape`). */
        val richShape: String = "medium",
        /** Theme shape of `PlainTooltip` (`PlainTooltipTokens.ContainerShape`). */
        val plainShape: String = "extraSmall",
        /** Default container color of `RichTooltip` (`RichTooltipTokens.ContainerColor`). */
        val richContainerColor: String = "surfaceContainer",
        /** Default container color of `PlainTooltip` (`PlainTooltipTokens.ContainerColor`). */
        val plainContainerColor: String = "inverseSurface"
    )

    /** `VerticalDragHandle` (`VerticalDragHandleDefaults.Sizes.defaultSize`). */
    internal data class DragHandle(
        val verticalWidthDp: Float = 4f,
        val verticalHeightDp: Float = 48f
    )

    /** `Badge` (`Badge.kt`, `BadgeTokens`). */
    internal data class Badge(
        /** Fixed width and height of an empty dot `Badge` (`BadgeTokens.Size`). */
        val emptySizeDp: Float = 6f,
        /** Minimum width and height of a `Badge` with content (`BadgeTokens.LargeSize`). */
        val largeMinSizeDp: Float = 16f,
        /** Padding at each side of the content (`BadgeWithContentHorizontalPadding`). */
        val sidePaddingDp: Float = 4f,
        /** Default container color of `Badge` (`BadgeTokens.Color`). */
        val containerColor: String = "error"
    )

    /** Smallest size of the input box of `TextField`, `OutlinedTextField` and the secure variants. */
    internal data class TextField(
        /** `TextFieldDefaults.MinWidth` and `OutlinedTextFieldDefaults.MinWidth`. */
        val minWidthDp: Float = 280f,
        /** `TextFieldDefaults.MinHeight` and `OutlinedTextFieldDefaults.MinHeight`. */
        val minHeightDp: Float = 56f,
        /** Theme shape of the field (`OutlinedTextFieldTokens.ContainerShape`), only on the top corners of `TextField`. */
        val shape: String = "extraSmall"
    )

    /** `ModalBottomSheet` and `BottomSheetScaffold` (`BottomSheetDefaults.ExpandedShape`, `BottomSheetDefaults.ContainerColor`, `SheetBottomTokens`). */
    internal data class BottomSheet(
        /** Theme shape applied to the top corners of the sheet (`ShapeKeyTokens.CornerExtraLargeTop`). */
        val shape: String = "extraLarge",
        /** Default container colour of `ModalBottomSheet` (`SheetBottomTokens.DockedContainerColor`). */
        val containerColor: String = "surfaceContainerLow",
        /** Height a `BottomSheetScaffold` sheet shows when it is collapsed (`BottomSheetDefaults.SheetPeekHeight`). */
        val peekHeightDp: Float = 56f,
        /** Padding above and below the default drag handle (`DragHandleVerticalPadding`). */
        val dragHandleVerticalPaddingDp: Float = 22f
    )

    /**
     * The supported Material 3 versions and the only way to get a set of default values.
     */
    companion object {
        /** Material 3 1.4.0 (androidx commit `5113b82a`), the template. */
        private val V1_4 = Material3Defaults()

        /**
         * Material 3 1.3.0–1.3.2 (androidx commit `a8c757d3` for 1.3.2). `OutlinedButton` and the
         * chips draw an `outline` border.
         */
        private val V1_3 = V1_4.copy(
            version = Material3Version(major = 1, minor = 3),
            outline = V1_4.outline.copy(color = "outline")
        )

        /** Material 3 1.5.0 (androidx commit `919e948e`). Same values as 1.4.0. */
        private val V1_5 = V1_4.copy(version = Material3Version(major = 1, minor = 5))

        /** The supported versions, oldest first. */
        private val SUPPORTED: List<Material3Defaults> = listOf(V1_3, V1_4, V1_5)

        /** The values used when the project's Material 3 version is not known: 1.4. */
        private val DEFAULT: Material3Defaults = V1_4

        /**
         * Returns the default values for [version], matched by minor version, so `1.3.2` gets the
         * values of 1.3. A version older than all supported ones gets the oldest, e.g. `1.2.1` gets
         * 1.3, and a newer one gets the newest, e.g. `1.6.0` gets 1.5.
         *
         * @param version The project's Material 3 version, or `null` when it is not known.
         * @return The values of the matching or nearest supported version, or [DEFAULT] for `null`.
         */
        fun forVersion(version: Material3Version?): Material3Defaults {
            val minor = version?.minorVersion ?: return DEFAULT
            return SUPPORTED.firstOrNull { it.version == minor }
                ?: if (minor < SUPPORTED.first().version) SUPPORTED.first() else SUPPORTED.last()
        }
    }
}
