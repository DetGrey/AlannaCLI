# Changelog

All notable changes to the Alanna CLI project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- Shared `:design-common` module providing provider-neutral design target contracts (`DesignProviderId`, `DesignTarget`, `DesignExtractionResult`, `DesignIngestionMetrics`), atomic disk caching (`DiskDesignCache`, `DesignCachePathResolver`), and OS certificate trust (`SystemTrustManager`) for multi-provider support.
- New `:penpot` module supporting both offline local Penpot JSON exports (single-screen `objects` maps and `_file.json` exports) and remote Penpot workspace URLs (cloud `design.penpot.app` and self-hosted instances) via `POST /api/rpc/command/get-file` with `PENPOT_ACCESS_TOKEN`, atomic subtree disk caching, `alanna fetch`, and `alanna cache clear`. Includes Flex layout extraction with visual child ordering, `layoutItemMargin` folding into container spacing/padding, CSS Grid (`layout: "grid"`) mapping to `GridLayout` (span count and cross-axis spacing), `appliedTokens` mapping to `ColorValue.TokenRef` and `DimensionValue.TokenRef`, `paragraph`-level text alignment, per-edge strokes, `showContent` clipping negation, and `DesignSectionHints`/`DesignBounds` collection.
- `--provider [figma|penpot]` option on `alanna check` with automatic provider detection from browser URLs and local JSON files, plus `--dump-ir=design` (retaining `figma` and `penpot` as aliases).
- Breaking JSON report change (pre-1.0): `JsonAgentReporter` now emits `designId` and `designName` instead of `figmaId` and `figmaName` on diagnostics and `notComparedValues`, includes an optional top-level `provider` field (`"figma"` or `"penpot"`), and `--dump-ir --json` now uses `"design"` instead of `"figma"`.

- `LazyVerticalGrid`, `LazyHorizontalGrid`, `LazyVerticalStaggeredGrid`, and `LazyHorizontalStaggeredGrid` now extract `columns`/`rows` (`GridCells.Fixed(...)` / `StaggeredGridCells.Fixed(...)`, with `Adaptive`/`FixedSize` recorded as unknown) and cross-axis spacing into `ContainerNode.grid`. In `:diff`, perpendicular undecorated Figma grid row/column frames are flattened into a cell list before pairing, column/row mismatches are reported as `GRID_SPAN_COUNT_MISMATCH`, and cross-axis spacing mismatches are reported as `SPACING_MISMATCH`.
- `ComposableInliner` and `ExternalComposableResolver` now resolve and inline project `LazyListScope`, `LazyGridScope`, and `LazyStaggeredGridScope` extension functions (in the same file, same package, or via explicit import) when called inside lazy list or grid containers.

### Fixed

- Added lightweight no-error support for popular third-party and AndroidX UI composables and modifiers: Coil (`AsyncImage`, `SubcomposeAsyncImage`), Glide Compose (`GlideImage`), and Lottie Compose (`LottieAnimation`) emit `LeafKind.IMAGE`; `AndroidView`, `AndroidViewBinding`, `GoogleMap` (when its lambda contains no Compose UI pins), `PlayerSurface` (Media3 1.6+), `CameraXViewfinder` (CameraX 1.5+), and `CartesianChartHost` (Vico 2) emit composite `LeafKind.CONTROL`; `ConstraintLayout` emits a `STACK` container and `Modifier.constrainAs` keeps the modifier chain readable (marking only constraint-assigned `width`/`height` axes unknown); and Reorderable's `longPressDraggableHandle` and `draggableHandle` are treated as layout-neutral modifiers.
- `ExpandedDockedSearchBar`, `HorizontalCenteredHeroCarousel`, and Material 3 `Label(label = { ... }) { ... }` (without shadowing project-defined `Label` composables) are now supported.
- Material 3 text buttons (`Button`, `ElevatedButton`, `FilledTonalButton`, `OutlinedButton`, `TextButton`) now carry their `58dp` minimum width (`ButtonDefaults.MinWidth`), `ExtendedFloatingActionButton` carries its `56dp` minimum height (`ExtendedFabPrimaryTokens.ContainerHeight`), and `InputChip` now extracts its `avatar` slot and applies Material 3's `inputChipPadding` (4dp start with `avatar`, 8dp with `leadingIcon`, 12dp without; 8dp end with `trailingIcon`, 12dp without).
- `ThemeFinder` now also resolves explicitly imported token files outside a theme package (such as `com.example.design.Dimens`) even when a theme folder has already been discovered, without scanning unrelated files.
- `Arrangement.Absolute` horizontal arrangements (`Left`, `Right`, `Center`, `SpaceBetween`, `SpaceAround`, `SpaceEvenly`, and `Arrangement.Absolute.spacedBy(...)`) are now read under LTR layout.
- Loops over static integer ranges (`0..2`, `0 until 3`, `0..<3`) and static collection literals (`listOf(...)`, `arrayOf(...)`, `setOf(...)`, `emptyList()`) in `for`, `forEach`/`map`, and lazy `items(...)` now resolve their exact repetition count on `RepeatNode`.
- `Modifier.minimumInteractiveComponentSize()` now resolves to Material 3's default `48dp` touch target (`Material3Defaults.minInteractiveSizeDp`) instead of `IrValue.Unknown`, matching clickable Material controls.
- `DropdownMenu` and `ExposedDropdownMenu` now extract `shape` with Material 3's default `extraSmall` (4dp) corner radius.
- `ModalBottomSheet` now extracts `shape` (defaulting to Material 3's top-rounded `extraLarge` shape, 28dp top / 0dp bottom) and `containerColor` (defaulting to `surfaceContainerLow`).
- `HorizontalMultiBrowseCarousel` now marks `FILL` horizontal sizing on direct item templates as unknown because Material 3 distributes item widths dynamically across carousel keylines, removing false horizontal sizing mismatches.
- `HorizontalDivider`, `VerticalDivider`, and `Divider` now extract `color` (defaulting to Material 3's `outlineVariant`) into `style.background`, and `DesignValues.extractLeafTintAndStyle` promotes design `LINE` divider stroke colors into `style.background` so both `LINE` and 1dp `RECTANGLE` dividers compare uniformly across Figma and Penpot.
- `TopAppBar`, `CenterAlignedTopAppBar`, `MediumTopAppBar`, and `LargeTopAppBar` now extract `containerColor` from `colors` and default to Material 3's `surface` role when `colors` is omitted.
- Added a Windows PowerShell launcher (`bin/alanna.ps1`, plus `distribution/alanna.ps1` for vendored repositories) that invokes `java.exe` directly without `cmd.exe`, preventing `&` query parameters in Penpot and Figma URLs from being split by the shell in PowerShell.
- `ComposeFolding` now also unwraps synthetic padding wrappers around `Box`-positioned texts (`Text(Modifier.align(...).padding(...))`) when paired against a design text node.
- `ComposeFolding` now folds an undecorated `LAYOUT` container wrapping a single same-direction lazy list or grid (including nested `ChoiceNode` branches and optional/spacer-only siblings that are absent in Figma) into one container combining outer and inner padding while preserving the lazy container's spacing, scroll insets, and role, and folds an unstyled, unpadded `Box` without fixed dimensions or non-default alignment wrapping a single container (including a `ChoiceNode` such as `TextField`) when its direction matches the design.
- `NodeSimilarityScorer` now samples lazy list and grid children by best template match per design item rather than positionally, and looks through a single-child `STACK` wrapper around an unstyled linear container when scoring containers.
- 22 more Compose modifiers no longer make the width, height and padding of the whole modifier chain unknown, because they do not change them: `hoverable`, `indication`, `draggable`, `anchoredDraggable`, `transformable`, `nestedScroll`, `pullToRefresh`, `onKeyEvent`, `onPreviewKeyEvent`, `focusProperties`, `bringIntoViewRequester`, `progressSemantics`, `onSizeChanged`, `onGloballyPositioned`, `onPlaced`, `layoutId`, `keepScreenOn`, `dropShadow`, `innerShadow`, `animateItem`, `animateEnterExit` and `sharedElement`. Differences that were hidden before, e.g. in `Modifier.onSizeChanged { }.size(60.dp)`, are now reported. The shadows and animations themselves are not compared.
- An `if` or `when` in a modifier chain no longer makes the whole chain unknown. Both branches are read, and only values that differ between them are unknown. In `Modifier.size(50.dp).then(if (active) Modifier.background(Color.Red) else Modifier)` the size is compared and the background is not. When the code gives the condition a fixed value, only the branch that runs is read. A chain stays unknown when a branch cannot be read, or when its conditions give more than 32 combinations.
- The project's own modifier functions, e.g. `fun Modifier.card(padded: Boolean = false): Modifier`, are now read in place of the call with its arguments, including `composed { ... }`. Findings point at the call. Functions with several `return`s, overloads and functions that call themselves stay unknown.
- `fillMaxRowHeight`, `exposedDropdownSize`, `paddingFromBaseline`, `alignByBaseline`, `basicMarquee`, `paint`, `sharedBounds` and `animateItemPlacement` no longer make the whole chain unknown. Only the values they decide at runtime are unknown, e.g. the height for `fillMaxRowHeight`.
- When a modifier chain sets the same size twice, the first one now counts, as in Compose. `Modifier.size(100.dp).size(60.dp)` is read as 100dp instead of 60dp. This also applies to `fillMaxWidth`, `fillMaxHeight` and `fillMaxSize`. `requiredSize`, `requiredWidth` and `requiredHeight` still replace an earlier size, and so does a size after `wrapContentSize`.
- A width or height given by `Modifier.aspectRatio(...)` is no longer reported as `HUG`. The ratio is compared with the measured size of the design layer instead, so `Modifier.fillMaxWidth().aspectRatio(1f)` against a 252 x 168dp layer gives `ASPECT_RATIO_MISMATCH`. With only a ratio in the code, the sizes match a design layer that fills its parent and are otherwise recorded as not compared.
- Figma layers of type `SLOT`, the frame a designer fills in a component instance, are now read as frames. Their direction, alignment, padding and size are compared, e.g. for the items in a drawer or the tabs in a tab row.
- A tab group and the divider below it are now folded into the tab row when Figma's metadata says that the group draws nothing, also when its elevation is unknown.
- `FigmaFolding` now folds a state layer with a corner radius but no fill, stroke, effect or effective clipping into the component around it, e.g. in an extended FAB or a chip. The padding of two such layers on the same edges is added together, so 8dp + 8dp in the design matches 16dp in Compose.
- A design frame that only adds space beside a text, e.g. the label frame in a Design Kit chip, is now opened when the code has the text directly in the container. Its space is added to the container's padding and gaps.
- Chips with a leading or trailing icon now get the Material 3 gap of 8dp between label and icon instead of 0dp. A chip with only a label has no gap to compare.
- Counter alignment is no longer reported when the design children are wider than their container and begin at its start, e.g. 336dp wide items in a 300dp wide drawer.
- A Compose `Column` or `Row` that only groups its children is now opened when the design has the children directly in the parent, e.g. three settings rows in a `Column` inside a `LazyColumn`. The only `Column` in a list is also opened when the design divides its content into sections. Every distance between the children is kept, and the group stays when it paints, pads, has a size of its own or does not fit the design better when opened.
- The value of a layout weight is no longer compared when one child has a weight on each side, because `Modifier.weight(3f)` then takes the same space as `Modifier.weight(1f)`.
- A hugging Compose `Column` that centres its content no longer gives `SIZING_HORIZONTAL_MISMATCH` against a filling, centred design layer when its parent centres the column too. Both draw the content in the same place.
- A bar at the bottom of the screen is now compared with the design's freely placed bar instead of the invisible `Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter)` or bottom-arranged `Column` around it. The padding of the invisible layer is subtracted from the bar's width. The distance to the bottom of the screen is not compared.
- A `Row` inside a `Row` is now opened when it holds a text field that the design has directly in the outer row. The text fields are compared, and other children of the inner row are reported as extra.
- A design frame with only one card is no longer folded into the card when the code draws the cards in a loop, e.g. a day with one meal in `Column { meals.forEach { MealCard(it) } }`.
- `list.map { ... }` and `mapIndexed` are now read as loops like `forEach` when their lambda draws content. A `map` that only converts data still gives nothing.
- `stickyHeader { ... }` in a lazy list is now read like `item { ... }`.
- A loop inside a loop can now match several design layers, e.g. a header and all its rows in `groups.forEach { Header(it); it.rows.forEach { Row(...) } }`. This also covers design rows with several grid cells.
- A loop that draws a divider after each item now matches a design without dividers. The divider is reported once as extra instead of leaving the items unmatched.
- `Surface { Text(Modifier.padding(...)) }` is now compared as one container with padding.
- `BasicText` is now read like `Text`. A text style kept in a local `val` is resolved for both, including its `.copy(...)` calls.
- `SnackbarHost` and the `snackbarHost` slot in `Scaffold` are now read as optional content, so a design without a snackbar gives no findings.
- `BottomAppBar` now reads both `actions` and `floatingActionButton`, and gets the Material 3 height of 80dp, `surfaceContainer` background, padding and start arrangement.
- The text column in a `ListItem` no longer has a made-up name, so it is paired with the design's text layer also when the design has a leading icon that the code does not.
- A loop is now paired with its design layers also when the design lacks the elements after the loop. The missing elements used to reserve the last layers, so the items were reported as missing.
- A component is now paired with a design layer that has a more or less exact name for it, e.g. `Top app bar` with `CenterAlignedTopAppBar` or `Button/Primary` with `Button`.
- Components whose design layers have other names, e.g. two `Button`s against the layers `Dismiss` and `Confirm`, are now paired by their place when both sides have equally many elements left.
- When two branches of an `if` or `when` fit the design equally well and the design shows only an icon or image, the branch with only an icon or image is now chosen, e.g. an `IconButton` over a `TextButton`.
- `RoundedCornerShape(50)` and `RoundedCornerShape(percent = 50)` are now compared as `CircleShape`. Corners given in another percentage, or with an argument name Alanna does not know, are unknown instead of 0dp.
- `Divider`, the old name of `HorizontalDivider`, now gets the same full width and 1dp thickness.
- A `Column` that only adds dividers around one row or list is now paired by that content when the design draws it without lines. The dividers are reported as extra.
- `LazyRow { item { Row(Arrangement.spacedBy(8.dp)) { for (...) ... } } }` is now compared as one row of items with 8dp between them. This also covers a plain `Row` or `Column` around a loop in the same direction.
- The background of a `FilterChip`, `ElevatedFilterChip` or `InputChip` is now unknown when `selected` is a variable, and `selectedContainerColor` when it is `true`. It was always `containerColor`.
- `item { ... }` and `items(...)` are now read in a lambda that a composable of the project passes on to its own lazy list, e.g. `content: LazyListScope.() -> Unit`. The content used to be missing.
- An optional list is now paired with the design layer that is left in its place, e.g. `if (items.isNotEmpty()) { LazyColumn { ... } }`. The list used to be skipped, so all its content was reported as one missing layer.
- A branch of an `if` or `when` that draws its content in a loop is now scored against all the design layers of the loop, and not only the first.
- A design frame that holds all the parts of one loop item is no longer folded away, e.g. a frame with a label and a progress bar for each goal.
- A `Column` or `Row` at the end of a loop item that only holds an optional inner loop is now opened when the design has the rows directly in the item, e.g. a header followed by its rows. Padding after the last row of the opened group is not compared.
- The distance between two elements is now compared as a whole, no matter if the code writes it as a gap, as padding or margin on one of the elements, or as `contentPadding` in a list. For example, `Column { Text(...); LazyColumn(contentPadding = PaddingValues(16.dp)) { ... } }` matches a design with a 16dp gap. A different distance is still reported, and padding inside an element with a background or border does not count.
- A divider with padding, e.g. `HorizontalDivider(Modifier.padding(vertical = 8.dp))`, is now compared with a design that draws only the line. The padding counts as part of the distance to its neighbours, or of the container's padding at the edge. This also covers a divider after each item of a loop, which used to leave all items after the first as missing. Side padding is reported when the design line fills the width.
- The content of a `Scaffold` is now paired with the design's content frame when they are the only containers left without a partner.
- Design rows with equally many items are now compared as one wrapping row when the code has a `FlowRow` or another horizontal flow.
- A design frame without Auto Layout is now opened when the code has its layers in one `Box`, e.g. a map with a panel on top.
- A floating action button inside the content `Box` is now compared with the design's button on top of the screen, when the design has one.
- A loop can now start after design layers that do not fit it, e.g. a label before the markers on a map, when at least two items follow.
- An optional icon is now paired with the only icon in a design container, also when their names differ.
- The direction of a card that shows one child at a time, e.g. a picture or a placeholder icon, is no longer compared when the design card has one child.
- A margin in the code is now compared with padding in the design when neither side draws a background or border.
- Side padding on a design frame around several texts is now compared with the same padding on each text in the code.
- A design column is now compared with a `Box` that draws its children on top of each other. The column's padding is moved to the children it surrounds.
- Empty Figma frames used as spacers between two layers are now added to the gap.
- The column in a `Scaffold` body is now opened when the design has its children next to the bars. A last `Row` or `Column` that fills the rest of the space can be opened too.
- A code root in another direction than the design screen is now compared with the screen's only content when other layers lie on top of it. A layer on top no longer takes the place of that content.
- A nested `Scaffold` whose floating action button is compared on the screen is now compared as the list it holds.
- The line below tabs and the mark of the selected tab are no longer reported as missing, because Material 3 draws them. They are still compared when the code draws its own.
- A design text with one symbol, e.g. `☺` or `✎`, is now paired with an `Icon`. Its size is not compared.
- Design names that end with `FloatingActionButton`, e.g. `LargeFloatingActionButton (Add)`, are now recognised as a floating action button.
- An unstyled `Box` or `BoxWithConstraints` with padding around one `Row` or `Column` is now compared with one padded design frame.
- An optional painted label, e.g. `if (count > 0) Badge { Text("$count") }`, is now paired with the last label in the design. A design row drawn without the label keeps its own layer.
- The direction of a painted button around one icon is no longer compared.
- Tabs in scrollable tab rows now follow their content with a minimum width of 90dp or `minTabWidth`, instead of filling the row.
- Items in `AppBarRow` and `AppBarColumn` are now read as an `IconButton` or `IconToggleButton` around the icon.
- `Badge` with content now has 4dp padding at the sides.
- Padding from the call site on a `ListItem` is now read as margin, because it lies outside the background.
- When an `if` or `when` shows the whole content of a sheet or screen, the branch whose children fit the design best is now compared. Before, a wrong branch could be chosen when the texts are only known at runtime.
- A centred design sheet no longer reports a different alignment when only its drag handle has room to move. The IR marks the handle of `ModalBottomSheet` with `isDragHandle`.
- An optional row no longer takes the design row that fits the row after it better, and the first text of a condition is now recognised after an extra row.
- A `LazyColumn` at the end of a column is now opened when the design has its items next to the other children.
- A group of buttons beside a title with `Modifier.weight(1f)` is now opened when the design has the buttons directly in the row.
- An unstyled `Column` around one `Row` that fills its width is now compared with one design row.
- A design group with padding above or below it is now opened when a condition in the code shows its children. The padding is compared as part of the gap.
- A tooltip or dialog between two children no longer counts as a gap of its own when a group is opened.
- A design section with a heading and rows is now kept as one item when the code draws it with a loop inside a loop, e.g. `sections.forEach { Column { Text(it.title); it.rows.forEach { Row { ... } } } }`.
- `Row { if (canEdit) Icon(...); Icon(...) }` is now compared as one icon when the design draws only one.
- `Box { if (isEditing) TextField(...) else Text(name) }` is now compared as the text when the design draws a text.
- `Modifier.height(IntrinsicSize.Min)` and the other `IntrinsicSize` sizes are now read as `HUG` instead of an unknown fixed size.
- A `Canvas` with a fixed width or height is now compared with a design frame that only has shapes, e.g. the bars of a chart.
- When two branches show the same text in different styles, the branch with the colour and font weight of the design is now compared.
- The gaps of `SpaceEvenly` and `SpaceAround` are now measured from the padding in the code. The padding of the design used to be left out of its edge gaps.
- `Modifier.align(Alignment.End)` on a hugging row is now accepted against a design row that fills the width and aligns its content at the end. The IR has a new optional field, `selfAlignment`, for an alignment on one axis.
- A small drawing in a square icon frame of 16 to 32dp now takes the size of the frame, e.g. a 10x5dp arrow in a 24x24dp frame.
- `Modifier.fillMaxWidth(fraction)` with a fraction that cannot be read is now recorded as not compared against a fixed design width.
- The items of a `ShortNavigationBar` now share its width equally, unless another `arrangement` is set.
- The sheet of a `BottomSheetScaffold` now starts with its drag handle, unless `sheetDragHandle` is `null`. It is at least as tall as `sheetPeekHeight` (56dp by default), and has 22dp above the default handle.
- A drag handle is now paired with the bar in the design, no matter what the layer is called.
- A slot such as `label` is now read when it is kept in a local `val` or chosen by an `if` whose result is known.
- A `TextField` whose value is only known at runtime is now read in both its filled and its empty state when it has no label. A filled design field with a label above the value is compared with the filled one. The IR has a new container role, `TEXT_FIELD`.
- The label and value of a text field with icons in the design are now compared as one column between the icons.
- The height of a `Tab` is now unknown unless it is written, because the row gives all its tabs the height of the highest one.
- A tab in a design kit is now compared through the frames around its content, and the mark of the selected tab is recognised when it lies in a frame.
- Equal padding on both sides of centred content is no longer reported when the design has at least as much space there.
- Design layers that are tilted a little, e.g. a card turned 2 degrees, now get the size they have before they are turned. Figma gives the larger upright box around them.
- A `Row` that only holds a loop is now paired with a design group of several such items, e.g. overlapping avatars next to a caption.
- When a wrapper in the code is opened because one child matches the design, its other children are now also paired by how they are built.
- A design group is no longer opened when the code draws as many children as the design already has.
- An offset that is calculated when the app runs no longer gives a warning about a hardcoded offset.
- A row is now read as filling the width when a weighted child is present in every branch of an `if` or `when`.
- Content behind a condition such as `val items = state.items ?: return` is now compared when the design has one layer left for it. Before, the condition was read as showing nothing.
- A design frame around the sections of a list is now opened when the code has the sections in a loop with their own padding. The padding and spacing of the frame are compared with those of each section.
- Figma layers with `opacity` 0 are no longer reported as missing. Their space still counts in the gap when they lie in Auto Layout.
- A title in the design's top bar is now compared with the first text of the content when the code has no top bar.
- A design group is now opened when the code has its layers as siblings, and the cells of a loop inside a loop are compared one by one.
- With several optional elements after a loop, a later one can now get the last design layer. When texts do not tell them apart, the background does.
- The margin of a text next to a `Spacer` is now added to the space between the two elements.
- Design sections in Auto Layout are now opened when the code writes their headings and content directly after each other. The distances between and inside the sections are still compared.
- A dialog or bottom sheet in the code is now paired with the surface under the design's dark overlay when there is one of each, also when they share no text, e.g. a sheet with a date picker. The IR marks these containers with `isModal`. Menus and tooltips are not marked.
- `ModalBottomSheet` now fills the width. The padding, spacing and alignment of a dialog or sheet are not compared when a control such as a date picker is its only content.
- An icon passed as `leadingIcon = if (selected) { { Icon(...) } } else null` is now optional, and the padding beside it is unknown. This applies to every composable with slots.
- A chip's label is now compared when the design shows only the label and the code also has an icon.
- The 48dp touch target of chips now counts in the distance between the lines of a `FlowRow`.
- In frames without Auto Layout, containers with a fixed size are now paired with layers of the same size, padded boxes are opened when every child finds a layer, groups that draw nothing are opened when the code has their content directly in the parent, and an icon is paired with an image when they are the only graphics.
- The number of children is no longer compared on a screen whose floating action button is written in a nested `Scaffold`.

## [0.10.0] - 2026-12-30

### Added

- `AppBarRow` and `AppBarColumn` are now parsed in `AppBarHandler` (extracting visible DSL items `clickableItem`, `toggleableItem`, `customItem`, and appending `overflowIndicator` when `maxItemCount` caps the items).
- `SwipeToDismissBox` is now unwrapped in `ListRowHandler` to its primary resting content (ignoring hidden swipe `backgroundContent`).
- `ModalWideNavigationRail` is now supported in `NavigationHandler` alongside `WideNavigationRail`.
- Compose defaults for Material 3 1.3, 1.4 and 1.5. `alanna check` reads the version from the project's Gradle files (a direct `androidx.compose.material3:material3` version, else the Compose BOM, with own tables for `compose-bom-alpha` and `compose-bom-beta`) and otherwise uses 1.4. A version without its own values uses the nearest supported one. In 1.3, `OutlinedButton` and unselected chips get an `outline` border instead of `outlineVariant`.
- `--material3 <version>` on `alanna check` sets the Material 3 version, e.g. `--material3 1.3` or `--material3 1.3.2`. Text that is not a version stops with exit code `2`.
- The JSON report has an optional `material3` object, e.g. `{"found":"1.3.2","used":"1.3","source":"gradle"}`, with `source` `flag`, `gradle` or `default`. The terminal writes an `[INFO]` line before the result when no version was found or the version is not supported. Neither changes the status, the summary or the exit code.
- `NavigationBar` now gets its Material 3 default 80dp minimum height and `surfaceContainer` container color (overridable via `containerColor`).
- `Badge` now gets its Material 3 default size (`6dp x 6dp` when empty, `16dp` minimum width and height with content) and `error` container color (overridable via `containerColor`).
- `LinearProgressIndicator`, `CircularProgressIndicator`, `Slider`, and `RangeSlider` are now emitted as opaque `LeafKind.CONTROL` leaves so they pair cleanly against composite Figma component frames without `NODE_TYPE_MISMATCH`.
- `TextField`, `OutlinedTextField`, `SecureTextField`, and `OutlinedSecureTextField` now extract `prefix`, `suffix`, and `supportingText` slots (wrapping the full-width input box and `supportingText` in an undecorated vertical container when `supportingText` is provided).
- `ModalBottomSheet` now emits an optional `LeafKind.CONTROL` drag handle before its content by default (or extracts a custom `dragHandle` slot), and omits it when `dragHandle = null`.
- `AppBarHandler` now registers `NavigationBarItem` as a top-level callee (with Material 3 equal weight and managed spacing/padding) so items inside `forEach`/`for`/`repeat` loops parse identically to direct children of `NavigationBar`.
- `TabHandler` now supports `LeadingIconTab` (`HORIZONTAL` row with `icon` before `text`, 16dp horizontal padding, and 48dp minimum height).
- `TextField`, `OutlinedTextField`, `SecureTextField` and `OutlinedSecureTextField` now get their Material 3 minimum size of 280dp x 56dp on the input box, unless `modifier` sets another size.
- `TextField`, `OutlinedTextField` and the secure variants now get their Material 3 default corners, `MaterialTheme.shapes.extraSmall`, unless `shape` is set. The filled variants are only rounded at the top. A theme that sets `extraSmall` is followed. The corners stay unknown when `colors` is set, or when the modifier or the theme shape could not be read.
- `BACKGROUND_GRADIENT_MISMATCH` is now also given when only one side has a gradient and the other a solid color. A gradient with one color at every stop is not compared.
- `SIZING_HORIZONTAL_MISMATCH` and `SIZING_VERTICAL_MISMATCH` are now given when the code fills only a part of the space the design fills, e.g. `Modifier.fillMaxWidth(0.5f)`. A child that shares a `Row` or `Column` with siblings on that axis, or has a minimum or maximum size, is not reported.
- Breaking IR change. A container has one optional `scroll` field with `contentInsets` and `insetsLocation`, the line of `contentPadding`. It replaces the stored fields `isScrollable` and `scrollContentInsets`. `isLazyContainer` is no longer stored, but follows from the roles `LAZY_LIST` and `LAZY_GRID`.
- The IR marks floating action buttons with the container role `FLOATING_ACTION_BUTTON`, and leaves drawn by the code itself, such as `Canvas`, with `isFreeDrawing`. Both appear in the IR dump. The comparison uses them instead of Compose function names.
- `alanna check --verbose` shows the stack trace of an internal error in Alanna. The terminal prints it on stderr, and `--json` adds it to the error object as `stackTrace`.

### Fixed

- `ChoiceBranchSelector` now disambiguates tied branches using `RepeatNode` item-template similarity and single-container state fit (emptiness and matching background color), and scopes the contentless-skeleton penalty in sequential containers to the leading Figma nodes the branch occupies.
- `TopologyRule` now skips primary and counter alignment checks when both Figma and Compose containers have no children, eliminating false alignment mismatches on empty containers.
- `ExternalComposableResolver` now resolves explicitly imported top-level `Modifier` extensions across Gradle modules, and `ComposeModifierParser` extracts `drawImage(...)` calls inside `drawBehind { ... }` (both direct and from resolved project `Modifier` extensions) as `isFreeDrawing = true` backdrop `LeafKind.IMAGE` leaves without flagging `hasUnreadModifier`.
- Floating action buttons (and unstyled FAB columns/rows) placed inside a nested `Scaffold` alongside root overlays are now hoisted to screen root as overlays so they pair directly with root overlay FABs in Figma without competing with flow siblings.
- `BottomSheetScaffold` nested directly inside `Scaffold` is now flattened into the enclosing `Scaffold` in standard slot order (`topBar`, flow content, `bottomBar`, `floatingActionButton`, overlays) so the top bar and screen body align directly with Figma.
- `TopAppBar` with `actions` and two-row `MediumTopAppBar`/`LargeTopAppBar` now mark Material 3-managed primary alignment as unknown instead of `START`, eliminating false `ALIGNMENT_PRIMARY_MISMATCH` findings across both Design Kit and local design system screens.
- Transparent `IconButton` wrappers (default touch target with no background, border, padding, or explicit size modifier) now unwrap to their sole icon child when paired against a flat design icon or an icon frame smaller than the touch target, eliminating false 48dp vs. 24dp findings while keeping full touch-target frames and explicit size modifiers checked.
- Undecorated 3-layer design icon wrapper chains (such as touch-target frames around a 24dp icon frame) now unwrap to the icon leaf and adopt the innermost icon frame size instead of the outer touch-target size.
- Undecorated, unsized stack containers holding a single required icon and only optional/conditional overlay branches (such as `BadgedBox` with a conditional `Badge`) now unwrap to their icon child when paired against a design icon target.
- Dialog action rows built by `DialogHandler` (`AlertDialog`, `DatePickerDialog`, `TimePickerDialog`) are now end-aligned, full-width, and mark their padding as dialog-managed, eliminating false alignment, width, and top-padding findings.
- Overlay `Surface` containers (such as `Dialog { Surface { Column(...) } }`) now fold their unstyled layout body like non-overlay surfaces while preserving `isOverlay = true`.
- Transparent `TextButton` calls (without explicit container color or border) now carry `ContainerRole.TEXT_BUTTON` and unwrap to their sole text child when paired directly against a flat design text node.
- Multi-section native picker controls (`DatePicker`, `DateRangePicker`, `TimePicker`, `TimeInput`) now set `isCompositeControl = true` in the IR so they can cover multiple leading sibling layers in a design container while preserving pairing of subsequent siblings such as dialog action rows.
- `SIZING_HORIZONTAL_MISMATCH` is no longer given when an undecorated `START`-aligned `Column`, a `Column`/`Box` with a nested full-width descendant, or an undecorated `Row` with a mandatory `weight(..., fill = true)` child inside a vertical or stacked parent hugs its content against a filling design frame. Decorated, centered, end-aligned, or `SPACE_BETWEEN` containers are still reported.
- A fixed design width is now compared against a partial Compose fill (`Modifier.fillMaxWidth(fraction)`) using the parent's available width (`availableDp * fraction`), reporting the computed dp when they differ.
- An unsized Compose vector icon whose intrinsic drawable width exceeds its parent's available width is now clamped proportionally to the parent's available width instead of comparing the raw intrinsic size. Icons with an explicit size modifier are still compared as written.
- Material 3 chips (`AssistChip`, `FilterChip`, `InputChip`, `SuggestionChip`, and their elevated variants) now carry their default 32dp minimum height, and fixed/scrollable tab rows carry their default 48dp minimum height, eliminating false `SIZING_VERTICAL_MISMATCH` findings against fixed 32dp/48dp design frames while still reporting mismatched heights.
- An internal error in Alanna now has its own message, e.g. `Internal error in Alanna while reading the Compose code (NullPointerException)`. Before, it looked like an error in the user's code or design.
- Code or a design that is nested too deeply for Alanna to read now stops with exit code `2` and a message. Before, it ended with a Java error and exit code `1`.
- An internal error during the comparison now stops with exit code `2`. Before, it gave exit code `1`, which means that differences were found.
- A syntax error in a theme file or in a file with a composable that the screen uses now stops with exit code `2` and names the file and line, as it already did for the screen's own file. Before, the file was skipped without a message, which could give false findings or leave values out of the comparison. Files the screen does not use are still skipped. A theme file that cannot be read also stops the run.
- `--watch` now also reruns when a broken theme or component file is saved after a first run that failed.
- The Material 3 default corners of a component are no longer used when its modifier could not be fully read, because a project's own modifier may round it. This could give a false `CORNER_RADIUS_MISMATCH`.
- Components whose default corners are a theme shape now follow the shapes the project's theme sets. This applies to cards, floating action buttons, chips, snackbars, dialogs, tooltips and `DockedSearchBar`. Before, they always got the Material 3 default, which could give a false `CORNER_RADIUS_MISMATCH`.
- A theme shape that could not be read, e.g. `Shapes(large = CutCornerShape(4.dp))`, is now unknown instead of the Material 3 default.
- The `shape` argument of dialogs and tooltips is now read.
- Padding findings on a scrollable list now point at the `contentPadding` argument when the edge has no padding modifier, instead of at the list.
- A text with an unreadable side padding no longer stops the margins of the other texts in the same `Column` or `Row` from counting as spacing. Before, those texts could give `MISSING_NODE_ERROR`, `NODE_TYPE_MISMATCH` and `SPACING_MISMATCH`.
- `ALIGNMENT_COUNTER_MISMATCH` and `ALIGNMENT_PRIMARY_MISMATCH` are no longer given for a container whose only child is a full-width text that aligns its own lines like the design container does, e.g. `Modifier.fillMaxWidth()` with `textAlign = TextAlign.Center` in a design frame that centres its text.
- A value that a component gets as a parameter is now read like a value written in the component, e.g. `clip(shape)`, `weight(share)`, `Card(shape = shape)`, `Column(horizontalAlignment = alignment)` or `Text(text, fontSize = size)`. Before, many arguments of modifiers, containers, buttons, chips and texts became unknown and were not compared. A parameter that is only known when the app runs is still unknown.
- A name in an argument is now looked up where it is written first, so a caller's `val size` is not mixed up with a `size` parameter of the component it is passed to.
- `SIZING_HORIZONTAL_MISMATCH` is no longer given for a `Box` that is as wide as a child with `Modifier.fillMaxWidth()`, or for a text in a `Column` that places it like the design does, e.g. a centred text in a column with `Alignment.CenterHorizontally`.
- A gradient of theme colours is now compared with both the light and the dark theme, so a dark design no longer gives `BACKGROUND_GRADIENT_MISMATCH`. All colours of the gradient must fit in the same theme.
- `if`/`when` branches inside other branches now count with all their possible sizes when children are paired. A loop no longer stops early for a following sibling that may be empty, and a container is recognised by the number of children its nested branches can draw.
- Containers left over between the same paired neighbours are now paired in order when there are equally many in the design and in Compose, and no pair has conflicting directions, texts or child counts. Before, this only applied to a single container on each side, so consecutive lazy lists with their loop inside a branch gave `MISSING_NODE_ERROR` and `EXTRA_NODE_WARNING`.
- Line breaks and repeated spaces no longer make a design text different from the same words in Compose when nodes are paired and branches are chosen. This includes the soft line breaks that Figma stores.
- The dark theme colour of an icon tint now counts when a branch is chosen, as it already did when the tint was compared.
- The upper bound of `Modifier.widthIn(max = ...)` on a text now counts when its width is compared with a fixed-width design text. The text is taken to wrap at the smaller of that bound and the width its parent leaves for it, so a bound narrower than the design is reported as `SIZING_HORIZONTAL_MISMATCH`, and a bound that matches the design is accepted also in a wider parent. A bound that cannot be read is recorded as not compared.
- An optional text with padding, e.g. `if (error != null) Text(error, Modifier.padding(top = 4.dp))`, no longer gives `EXTRA_NODE_WARNING` and `SPACING_MISMATCH` when the design does not show it. Its margin only counts when the design draws the text. An optional column around a loop also stays optional.
- A `Modifier.offset(...)` on an `IconButton` around a styled or sized control is no longer lost, so `HARDCODED_OFFSET_WARNING` is reported for it.
- An optional container such as `AnimatedVisibility(...) { Surface { ... } }` is now matched by the fixed words of its text template, e.g. `"$deals deals found"` against "4 deals found". A missing text inside it is reported as that text instead of the whole container.
- A `Card` or `Surface` folded with its inner `Column` or `Row` now keeps `minWidth` and `maxWidth`, so a 250dp design no longer gives `SIZING_HORIZONTAL_MISMATCH` against `Card(Modifier.widthIn(max = 280.dp)) { Column { ... } }`. Size findings on the folded container now point at the modifier that sets the size, e.g. `.height(50.dp)`.
- `SizingConstraintRule` now accepts unconditional primary-axis `FILL(1)` without `Modifier.weight(...)` when the node is the sole weighted child in Figma and either sits at the end of its parent flow container or inside a `Scaffold` content slot, while still warning when followed by other flow children or sharing weight with siblings.
- `WrapperFolding` now folds an undecorated outer Figma wrapper carrying cross-axis padding around a styled inner component (such as a padded `SearchBarWrapper`) onto the inner component with combined padding, and folds a styled `Box` wrapping a single unstyled layout container (`Column`/`Row`/`Box`) into one container with combined padding and style.
- `WrapperFolding` now folds single-child undecorated Compose `STACK` wrappers that only add main-axis padding around a `TextNode` (e.g. `Text(Modifier.padding(top = 4.dp))`) into the parent container's spacing while exposing the bare `TextNode` for direct comparison.
- `ChoiceBranchSelector` now includes semantic subtree text overlap directly in single-node branch scoring and lets the empty branch win over an optional container branch when the next required Compose sibling has semantic overlap with the leading design node.
- `FigmaGroupingWrapperFolding` now flattens same-direction nested Figma groups when every required Compose child pairs cleanly and remaining unmatched nodes belong to the outer layer (still reporting those outer nodes as missing).
- `ListItem` with one headline text no longer adds a column around that text, and `ListItem` with several texts and no leading or trailing content is read as one column. A `Column` without arguments in one of its slots is left out.
- `ExposedDropdownMenuDefaults.TrailingIcon` is now read as a 24dp icon instead of an unknown leaf. A project's own `TrailingIcon` is not affected.
- The gap between text and icons in an empty text field is now unknown instead of 0dp.
- The text of a text field with a trailing icon now fills the free width, so a `SPACE_BETWEEN` design is accepted.
- `TopologyRule` no longer compares the vertical alignment of a weighted `Column` in a `Row` when both design and code are only as tall as their content.
- Material 3 tab rows (`ContainerRole.TAB_ROW`) now unwrap a vertical Figma shell containing `[group, divider]` so the tabs inside the group align directly with Compose tabs and loops without false `TOPOLOGY_DIRECTION_MISMATCH` or missing-divider errors.
- `RepeatNodeMatcher` now supports loops whose template ends with an optional divider (`if (i < lastIndex) HorizontalDivider()`), matching `[item, divider]` when a divider is present and `[item]` when omitted (still reporting one `EXTRA_NODE_WARNING` when a divider is absent across all 2+ iterations).
- `NodeSimilarityScorer.scoreSequence` no longer penalizes trailing Figma siblings as unmatched when a `RepeatNode` is present in the Compose lookahead window, and `ChoiceBranchSelector` weights semantic text overlap directly when ranking competing non-empty branches in a container.
- `ChoiceBranchSelector` now strips non-visual `Spacer` leaves from candidate branches before selection, so a spacer-only fallback branch (e.g. `if (selectionMode) SelectionModeBar() else Spacer(...)`) acts as an empty visual alternative.
- `WrapperFolding` now unwraps redundant undecorated, unpadded same-direction Compose `LAYOUT` wrappers around a `RepeatNode` when their spacing matches the parent and Figma does not already model a matching neutral list container.
- `SequentialChildAligner` now skips an optional `TextNode` or `LeafNode` when the remaining Figma children are already reserved for following required Compose siblings and the next sibling matches at least as well.
- `NodeSimilarityScorer` now excludes generic layer names (`text`, `icon`, `image`, `box`, `row`, `column`, `frame`, `group`) from `hasContainerMatchEvidence` and semantic subtree name overlap, preventing unrelated optional bars or dialogs from claiming a match on generic child names.
- `IrConformanceDiffVisitor` now uses `isUndecoratedInnerContainer` in `isTextOnlyAuxiliaryLayer` so Design Kit text fields (`[Container, Supporting text container]`) unwrap directly onto Compose `TextField`/`OutlinedTextField` and report missing supporting text cleanly.
- `FigmaGroupingWrapperFolding` now flattens an unpadded container whose leading child is a padded, undecorated same-direction group with outer trailing extras (such as `Ingredient > [Completable list item, icon]`), promoting the inner padding while keeping outer extras for missing-node reporting.
- `NodeSimilarityScorer` now recognizes matching fixed-size container pairs (e.g. `30dp x 30dp` checkbox boxes) as match evidence and treats 0–1 child `STACK` vs. Auto Layout containers with matching fixed size or an optional single-child `ChoiceNode` as direction-equivalent.
- `WrapperFolding` now allows a second padded state-layer hop in `foldSingleChildFigmaContainer` when the outer and inner paddings occupy disjoint edges (e.g. horizontal-only + vertical-only).

## [0.9.0] - 2026-12-21

### Added

- `ChoiceBranch` in `:core-ir` has an optional `isLoading: Boolean = false` field so Compose can mark loading branches (`if (uiState.isLoading)`, `is UiState.Loading`) without breaking older IR caches.
- `LeafKind.CONTROL` in `:core-ir` for atomic Material 3 selection controls (`Switch`, `Checkbox`, `TriStateCheckbox`, `RadioButton`), allowing them to pair against Figma component frames on outer size without emitting `NODE_TYPE_MISMATCH` or descending into internal Figma sublayers.
- `TabHandler` now supports `TabRow`, `PrimaryTabRow`, `ScrollableTabRow`, `PrimaryScrollableTabRow`, and `SecondaryScrollableTabRow` in addition to `SecondaryTabRow`. Fixed tab rows distribute width equally across tabs; scrollable tab rows preserve natural tab widths and read `edgePadding` (default 52dp).
- `ChipHandler` now supports `ElevatedAssistChip`, `ElevatedFilterChip`, and `ElevatedSuggestionChip` (with no default outline border).
- Added `SearchBarHandler` for `SearchBar`, `TopSearchBar`, `DockedSearchBar`, `SearchBarDefaults.InputField` (56dp pill bar), and `ExpandedFullScreenSearchBar` (optional overlay).
- Added `SegmentedButtonHandler` for `SingleChoiceSegmentedButtonRow`, `MultiChoiceSegmentedButtonRow`, and `SegmentedButton` (40dp minimum height, 8dp icon-to-label gap).
- Added `NavigationHandler` for `NavigationRail`, `NavigationRailItem`, `WideNavigationRail`, `WideNavigationRailItem`, `ShortNavigationBar`, `ShortNavigationBarItem`, `PermanentNavigationDrawer`, `DismissibleNavigationDrawer`, `ModalNavigationDrawer`, `PermanentDrawerSheet`, `DismissibleDrawerSheet`, `ModalDrawerSheet`, and `NavigationDrawerItem`.
- Added `TooltipHandler` for `TooltipBox` (emitting anchor content in flow and `tooltip` as an optional overlay), `RichTooltip` (12dp corners), and `PlainTooltip` (4dp corners).
- `DialogHandler` (renamed from `AlertDialogHandler`) now supports `Dialog`, `BasicAlertDialog`, `DatePickerDialog`, and `TimePickerDialog` as overlay containers (`isOverlay = true`), extracts the `icon` slot on `AlertDialog`, and applies Material 3 defaults (24dp padding, 28dp corners, and `surfaceContainerHigh` background on `AlertDialog`; 28dp corners and `surfaceContainerHigh` on picker dialogs).
- `ScaffoldHandler` now supports `BottomSheetScaffold`, extracting `topBar`, primary `content`, and `sheetContent` as an overlay.
- `LazyListHandler` now supports `HorizontalMultiBrowseCarousel` and `HorizontalUncontainedCarousel` (`itemSpacing`, `contentPadding`, and `RepeatNode` item templates), and `Modifier.maskClip(...)` is parsed as a corner-radius clip modifier.
- `TextFieldHandler` now supports `SecureTextField` and `OutlinedSecureTextField` (with outline border default on `OutlinedSecureTextField`).
- `VisualLeafHandler` now supports `VerticalDragHandle` (`4dp x 48dp`, `48dp` touch target) and Material 3 picker controls (`TimeInput`, `TimePicker`, `DatePicker`, `DateRangePicker`) as `LeafKind.CONTROL`.

### Fixed

- `DropdownMenu` and `ExposedDropdownMenu` with a dynamic `expanded` argument now emit an optional overlay container (`isOverlay = true, isOptional = true`) so open menus in Figma can pair and be validated while closed menus continue to skip cleanly.
- Nested Compose `isOverlay = true` popup/window nodes (dropdowns, tooltips, modal dialogs, and bottom sheet scaffold sheets) are hoisted iteratively in `:diff` to pair against top-level `ABSOLUTE` Figma overlays without modifying container identity or breaking match hints.
- Translucent Figma modal scrim overlays wrapping a single dialog, sheet, or drawer card are unwrapped in `:diff` when paired with a Compose overlay so the dialog/sheet card is compared directly.
- Undecorated padded single-child inner Figma wrappers (such as Design Kit `State-layer` or `Content` frames inside a zero-padded styled component) are folded into their outer container in `:diff` with combined padding when paired against a flat Compose component, while preserving 2-layer Figma-vs-Compose pairs.
- A single neutral, zero-padded Figma flow wrapper (such as a top-level `Content` frame sitting alongside `ABSOLUTE` overlays) is unwrapped in `:diff` when Compose supplies multiple flat flow siblings, preventing the first flow child from pairing with the entire wrapper.
- Empty coextensive first-child Figma surface frames (such as Design Kit `Shape` frames supplying a border or fill) are now treated as the parent container's surface style in `:figma` alongside `RECTANGLE` and `ELLIPSE` background shapes.
- `ComposeTypographyParser` and `TextHandler` now resolve the weights declared in `FontFamily(Font(..., weight = ...))` and map requested weights below `600` (such as Material 3's inherited `500` on a `400`-only font family) to the nearest available weight in the family, avoiding false `FONT_WEIGHT_MISMATCH` errors when Android renders `400`.
- `MediumTopAppBar` and `LargeTopAppBar` are now modeled as two-row `VERTICAL` containers (an upper horizontal action row for `navigationIcon` and `actions`, followed by `title`) with Material 3 heights of 112dp and 152dp.
- `ExtendedFloatingActionButton` with `text` and `icon` slots now extracts both `icon` and `text` in visual order with Material 3's 12dp gap instead of dropping one slot.
- `Icon` without a size modifier now reads `android:width` and `android:height` from vector drawables in `res/drawable*/<name>.xml` when using `painterResource(R.drawable.…)` or `vectorResource(…)`, caps direct icon children of Material 3 icon buttons to the 40dp surface, and marks unresolvable painters as unknown instead of assuming 24dp. `Icons.*` keeps 24dp.
- `TextField` and `OutlinedTextField` with a `label` now model filled states as a vertical `label` + `value` stack (direct `VERTICAL` without icons, or a vertical column between icons), emit a `ChoiceNode` between filled and empty states when `value` is dynamic, mark internal spacing and Material 3 content padding as unknown, and read conditional slot lambdas such as `label = if (label != null) { { Text(label) } } else null`.
- Loading and contentless skeleton branches in `if`/`when` are deprioritized in `ChoiceBranchSelector` when the Figma target contains real visual content (texts, icons, or images) and the loading branch has no semantic text overlap with it.
- `Modifier.menuAnchor(...)` is recognized as layout-neutral so following modifiers such as `fillMaxWidth()` stay readable.
- Composable lambdas stored in a local `val` and passed as a slot argument are resolved and read.
- Annotated composable calls such as `@Suppress("DEPRECATION") TabRow(...)` are unwrapped instead of dropped.
- `VerticalDivider` defaults to `FILL` vertical sizing (`fillMaxHeight()`), matching Material 3 1.4.0 and `HorizontalDivider`.

### Changed

- In `alanna check --watch` with colours, the update notice is shown after the report instead of between the header and the report, so the findings come first.

## [0.8.0] - 2026-12-21

### Added

- `alanna fetch <figma-target> <file.json>` saves a Figma frame as a local JSON file that `alanna check` can read, so `curl` is no longer needed. It always fetches the frame live from Figma, does not read or write the cache, creates missing folders and replaces an existing file.

### Changed

- **Breaking:** Alanna has commands. A screen is compared with `alanna check <Screen.kt> <figma-target> [options]` instead of `alanna <Screen.kt> <figma-target> [options]`. All options of the comparison stay the same and belong to `check`. The old form is an error that names the two commands. `--version` is still given without a command.
- **Breaking:** `--clear-cache=<figma-url|all>` is now `alanna cache clear <figma-url|all>`, and `--check-for-updates` is now `alanna version --check`. The messages and exit codes are the same. `alanna version` prints the version like `alanna --version`.

## [0.7.0] - 2026-12-19

### Added

- Containers in the IR have a `margin` field. Padding before the first `background`, `border` or `clip`, as in `Modifier.padding(8.dp).border(...)`, lies outside the painted area and goes into `margin`; padding after it stays in `padding`. Only `padding` is compared. `--dump-ir` shows the margin as `margin=[...]`. Before, both kinds of padding were summed and compared as inner padding.
- `SizingConstraints` in the IR have optional `minHeight` and `maxHeight` fields. `Modifier.heightIn(min = 48.dp, max = 56.dp)` is read as a height that follows the content within these bounds, and theme tokens such as `sizing.touchTarget` are resolved. Material text buttons (`Button`, `ElevatedButton`, `FilledTonalButton`, `OutlinedButton`, `TextButton`) get a 40dp minimum height. `--dump-ir` shows the bounds as `heightBounds=[...]`.
- The report says how many values of matched layers were not compared because one side is unknown, e.g. a theme colour that could not be resolved or a Figma frame without Auto Layout. The terminal adds the number to the summary, e.g. `[OK] Layout conforms to Figma specification (0 errors, 0 warnings, 4 values not compared, use --verbose to list them).`, and the JSON output has a `notCompared` count. With `--verbose`, each value is listed with its property, reason, source location and Figma layer, as `[NOT COMPARED]` lines in the terminal and as `notComparedValues` in JSON. The values do not change the exit code.
- `--clear-cache=<figma-url>` deletes cached Figma responses and prints how many files were deleted and from which folder. A link with `node-id` deletes that frame, a link without `node-id` deletes every frame of the file, and `--clear-cache=all` deletes the whole cache. Without a value, or with a local JSON file, it is a usage error, because only responses from the Figma API are cached. It runs on its own, like `--check-for-updates`.
- `--dump-ir` marks a layer that may be left out at runtime, e.g. inside `if (showError)`, as `optional`. In the terminal, the dump colours the node type, `optional`, `role=...` and unknown values. `--no-color` and `NO_COLOR` turn the colours off, and the JSON dump has none.
- `ListItem`, `DropdownMenuItem`, `Tab`, `SecondaryTabRow` and `Snackbar` with a content lambda are read with the defaults of Material 3 1.4.0, listed in `docs/material3-defaults.md`. A `ListItem` is a row of its leading slot, a column of its texts and its trailing slot, with 16dp at the sides and a 56, 72 or 88dp minimum height. A `DropdownMenuItem` has 12dp at the sides and is 48dp tall and 112–280dp wide at least. A tab is at least 48dp tall, or 72dp with an icon and a text, and a `SecondaryTabRow` gives each tab the same width. A snackbar has 16dp at the start, 4dp corners and an `inverseSurface` background. Before, these calls were read as unknown composables. The text styles that the components give their slots are not applied.
- `SizingConstraints` in the IR have optional `minWidth` and `maxWidth` fields. `Modifier.widthIn(...)`, `sizeIn(...)` and `defaultMinSize(...)` are read as a width that follows the content within these bounds, and `sizeIn` also gives height bounds. A fixed design width outside the bounds is reported, e.g. `Expected horizontal sizing FIXED(100dp), found HUG(max 80dp)`. Inside the bounds the width is listed as not compared. `--dump-ir` shows the bounds as `widthBounds=[...]`. `requiredSize`, `requiredWidth` and `requiredHeight` are read as fixed sizes.
- `Arrangement.SpaceAround` and `Arrangement.SpaceEvenly` are read as the alignments `SPACE_AROUND` and `SPACE_EVENLY`. Figma has no such alignment, so Alanna measures the gaps at the edges and between the children in the design and checks that they match: equal gaps with `SpaceEvenly`, half a gap at the edges with `SpaceAround`. A mismatch is reported with the measured gaps, e.g. `Expected gaps edges 10dp/10dp, between 50dp/50dp, found SPACE_EVENLY(30dp)`. Without readable positions, or with fewer than two children, the alignment is listed as not compared. Before, these arrangements were unknown.
- `Checkbox`, `TriStateCheckbox`, `RadioButton` and `Switch` get their Material 3 size, 24dp or 52dp x 32dp for `Switch`, and a 48dp touch target when their handler is not `null`. Before, they had no size, and a design vector was compared with a 24dp box, also for `Switch`.
- Containers in the IR have a `hasUnreadModifier` field. It is `true` when the modifier chain holds a call that could not be read and may draw on the container, e.g. a project modifier such as `Modifier.artworkLayer(...)` from another module that paints an image with `drawBehind`. A design image or icon without a Compose partner in such a container is listed as not compared instead of missing, and the child count is not compared.
- In a design without Auto Layout, the children of a `Column`, `LazyColumn` or vertical lazy grid are paired with the design layers by their place from top to bottom, starting from a child already paired on its text or name. For example, a promotion card with the text `30% Off` pairs with "Top Card", and the category `Row` and the product loop below it pair with "Categories" and "Items". A loop is compared with the cards of its list, also when they sit in a group with one child. Layers behind others, such as a full-screen background, and navigation bars do not take part.
- In a design without Auto Layout, containers that share no name or text are paired when they are built alike: the same direction, when the design has one, the same number of children and the same kinds of children. A `Row` of four custom tab images pairs with the design layer "Icons" with four icon frames. When more than one container or layer fits, nothing is paired.
- Texts and leaves in a paired `Column` are also paired by their place in the design, next to a child that is already paired. `Text(uiState.title)` above `Text("Select date and time")` is compared with the design text above "Select date and time" instead of being reported as extra.

### Changed

- The README and the quickstart copied by `distribution/vendor.sh` start with one command to run, and say where the Figma design comes from, who can run Alanna, and that it does not change code. They also describe how to save a frame as a JSON file and how to open a finding when its path is not a link in Android Studio's terminal.
- The default tolerance is 0.9dp instead of 1.0dp. Differences below 1dp from rounding, e.g. `47.99` against `48.dp`, still match, while a difference of exactly 1dp is reported, e.g. a `0.dp` divider against a 1dp design line. When Alanna reads the layout from the design's own geometry, such as whether a text is centred or a child fills its row, it allows a fixed 1dp, because Figma rounds an odd pixel to one side. `--tolerance` changes only the reported comparisons, not this reading. Before, a higher `--tolerance` also loosened it.

### Fixed

- Design padding around an icon is met when the code centres the icon in a container of the same outer size. A 24dp icon with 10dp padding matches `Box(Modifier.height(44.dp), contentAlignment = Alignment.Center) { Image(...) }`. When the outer size is not known, e.g. with `Modifier.weight(1f)`, the padding is listed as not compared. When it differs, the padding is still reported. The same applies to other content with a size of its own, and to the top and bottom padding of a text. Before, the padding was compared with 0dp.
- An `Image` with the size of the drawing inside a design icon frame, e.g. 19x20dp in a 24x24dp frame, is listed as not compared. The image file is not read, so it may be cropped to the drawing or include the empty space of the frame. Any other size, and every `Icon`, is still compared with the frame. Before, the image was always compared with the frame.
- A container that draws its background as a picture, e.g. `Box { Image(circle, null, Modifier.fillMaxSize()); Image(ticket, null) }`, matches a design group with a background shape. The surface is listed as not compared, because the picture is not read. Before, the picture was reported as an extra child, and the container could be left without a match.
- A design icon and an `Image` are paired when each is the only child of its parent in a design without Auto Layout. Before, one was reported as missing and the other as extra.
- An empty box that only paints, drawn in a loop, matches design shapes. `repeat(3) { Box(Modifier.size(6.dp).background(color, CircleShape)) }` is compared with three design ellipses. Before, the ellipses were reported as missing.
- `SUGGESTED_DIMENSION_TOKEN_WARNING` says that a token which could not be read from the theme was not compared, and names the value its name usually means. Before, it said that the suggested value was used, although it never was.
- A Figma frame, component, instance or rectangle without `cornerRadius` has square corners, because Figma leaves the field out when the radius is 0. When the layer has a visible fill or stroke, its corner radius is compared as 0dp, so `RoundedCornerShape(8.dp)` against a square card is reported. Before, the radius was unknown and not compared. A layer without fill or stroke, such as the frame around an icon button, has no visible corners, so its radius is not compared. Groups, vectors and ellipses without a radius have none. Square corners do not count as decoration, so a square frame is still treated as a plain layout frame.
- A Figma Auto Layout frame without `primaryAxisAlignItems` or `counterAxisAlignItems` is aligned to the start, because Figma leaves out the default `MIN`. Its alignment is compared. Before, it was unknown and not compared.
- An alignment is not reported when it cannot move any child in the design:
  - on the main axis, when a child fills that axis, e.g. a title with `layoutGrow: 1` in a top bar;
  - on the cross axis, when every child fills it, e.g. two 40dp buttons in a 40dp row. Before, this only applied to a single child.
- A button or other Compose node whose height follows its content within `heightIn` or the 40dp button minimum is compared with the height computed from its content: vertical padding plus the line height of its text, kept within the bounds. `Button(contentPadding = PaddingValues(vertical = 8.dp)) { Text("Add") }` with a 20sp line height is 40dp tall, so a 44dp design button gives `Expected vertical sizing FIXED(44dp), found HUG(40dp)`. Each text counts as one line, so the height is only computed when every text in the design layer is on one line. Otherwise it is listed as not compared, as before.
- A row or column whose height follows its content is compared on height when a child's touch target is taller than the child, e.g. a `TextButton` drawn 40dp tall that takes up 48dp. Such a row is 48dp tall, so a 40dp design row gives `Expected vertical sizing HUG(40dp), found HUG(48dp)`. The button itself is still compared on its drawn height. Material buttons reserve a 48dp touch target, and text buttons keep the 8dp top and bottom padding of `ButtonDefaults.ContentPadding` in the layout.
- `Card` or `Surface` folded into its single `Row` or `Column` keeps the row's `heightIn` bounds and touch target. Before, `Card { Row(Modifier.heightIn(min = 84.dp)) }` lost its 84dp minimum height when folded.
- A plain `Column`, `Row` or `Box` with no background, border or shadow is opened when its children fit the next design siblings in order and together match them better than the container matches the first one. `Column { Row(); HorizontalPager() }` against the design siblings `Week header` and `Week page` now pairs the row with the header and the pager with the page. The container's padding is added to the children it insets, and its spacing is not compared. Before, the column was paired with `Week header`, and `Week page` was reported as missing.
- An optional section right after a list loop, e.g. `if (staples.isNotEmpty()) PantrySection()`, takes the last design node the loop could take when it matches that node better, or equally well with more of the design's texts explained by its own, such as `"Pantry staples not added ($count)"` for `Pantry staples not added (4)`. Before, the loop took the node and the section was compared with nothing.
- A section that can be expanded, e.g. `Column { Row { Text(); Icon() }; if (expanded) FlowRow { ... } }`, is compared as its always-shown row when the design draws it collapsed: the design has as many children as the row and matches the row at least as well as the whole section. A design that also draws the optional part, such as a divider after `if (showDivider)`, keeps the section whole.
- An icon frame whose padding is folded into a fixed size, e.g. a 20dp icon with 2dp padding against `Box(Modifier.size(24.dp))`, is centred on each axis where its padding is equal on both sides. Before, the frame kept its start alignment, so a centred `Box` was reported.
- Default values of Material 3 components follow Material 3 1.4.0, so a component that leaves them at their defaults no longer gets findings against a design that uses them. The values and their sources are listed in `docs/material3-defaults.md`.
  - `OutlinedCard`, `OutlinedButton` and unselected chips have a 1dp `outlineVariant` border instead of `outline`.
  - A selected `FilterChip` or `InputChip` has no border. When `selected` is a variable, the border is not compared.
  - The top and bottom padding of chips is not compared, because the content is centred in a 32dp minimum height.
  - `FloatingActionButton`, `SmallFloatingActionButton` and `LargeFloatingActionButton` have corner radii of 16dp, 12dp and 28dp instead of a circle, and a size of 56dp, 40dp and 96dp when the content is a single icon. Their padding is not compared.
  - `ExtendedFloatingActionButton` has a 16dp corner radius and 20dp horizontal padding (16dp start and 20dp end in the text and icon overload). Its top and bottom padding is not compared.
  - `FilledIconButton`, `FilledTonalIconButton`, `OutlinedIconButton` and their toggle variants are 40dp instead of 48dp when the content is a single icon, and their padding is not compared.
  - The border colour of `OutlinedIconButton` and an unchecked `OutlinedIconToggleButton` is not compared, because it comes from `LocalContentColor`. A checked `OutlinedIconToggleButton` has no border.
- Fetching from Figma works behind antivirus and proxy software that scans HTTPS. Alanna trusts a server certificate when either Java's certificate store or the operating system's store (Windows certificate store, macOS Keychain) trusts it. Before, only Java's store was used, and the run failed with `PKIX path building failed`. If the error still occurs, the message explains the cause and the `ALANNA_OPTS` workaround.
- An expired Figma token is reported as expired, with steps to create a new one, instead of as missing read access to the file. A response with `Invalid token` is reported as an invalid token.
- A failed connection to Figma no longer ends in `null`. The message names the cause, or the exception type when there is no message, and suggests a local Figma JSON file.
- The disk cache writes each entry to a temporary file and moves it into place, so parallel runs never read half-written JSON. A cache entry that cannot be written, for example because Windows has locked the file, no longer stops the run.
- A system gesture bar at the bottom of a Figma screen (a band up to 24dp high holding one handle up to 8dp high) is removed like the status bar, so it is no longer reported as a missing node.
- In a row with `SpaceBetween`, the last design frame is kept when it matches the Compose element in the same place, e.g. a 48dp `Next week` frame around an icon against `IconButton { Icon() }`. Before, the frame was opened and its icon frame was compared with the button.
- A text inside a plain `Box` with no size, padding or style of its own is compared as the text, also with `contentAlignment` and with an optional layer such as `if (loading) CircularProgressIndicator()`. Before, a button label in such a box gave `NODE_TYPE_MISMATCH`.
- A `FloatingActionButton` (and its small, large and extended variants) pairs with a design layer named `FAB`, `Floating action button` or `FAB / …`, or with a frame of the same fixed size that holds one icon. Before, a FAB placed absolutely in the design was reported as missing.
- `ModalBottomSheet` is read as a layer above the screen. It pairs only with an absolutely placed design layer and is skipped when it is shown under a condition, so its content is no longer compared with the screen's content.
- When exactly one design container and one Compose container are left over between the same two paired neighbours, they are compared, unless their directions differ or Compose always shows texts the design does not have. The Compose container must build its children in a loop or have a child count close to the design's. Before, a `LazyColumn` and the design's `Content` frame could both be reported as missing and extra.
- A Figma frame whose strokes are included in the layout (`strokesIncludedInLayout`) adds the stroke width to its padding, because the stroke takes space in the design but `Modifier.border` takes none in Compose. A chip with 8dp padding and a 1dp inside stroke is compared as 9dp.
- A fixed design height is compared with a height that follows the content within bounds. `Expected vertical sizing FIXED(40dp), found HUG(min 48dp)` is reported for a 40dp design button against `Modifier.heightIn(min = 48.dp)`. A design height inside the bounds is not reported, because the drawn height then depends on the content. A 40dp design button against a `Button` without a height is no longer reported as `found HUG`.
- A design child that alone gives its hugging row its height is compared with its own height and vertical padding. Before, a 40dp design button in a row that is 40dp only because of the button was read as filling the row, and its height was replaced with the Compose value before the comparison.
- A finding about padding, spacing or size points at the line of the modifier or argument that sets the value, e.g. `.padding(top = 8.dp)` or `verticalArrangement = ...` on its own line in a call that spans several lines. Before, it pointed at the line of the call, e.g. `LazyColumn(`. Without such a modifier, the finding still points at the call.
- `graphicsLayer`, `rotate`, `scale`, `drawBehind`, `drawWithCache`, `drawWithContent`, `blur`, `onFocusChanged` and `animateContentSize` no longer make the modifier chain unreadable, because they do not change the layout. `windowInsetsTopHeight` and `windowInsetsBottomHeight` make only the height unknown, so the width is still compared.
- A `Card`, `Surface` or other surface whose `Box` draws a background image or `Canvas` behind its content, e.g. `Card { Box { Image(Modifier.fillMaxSize()); Column { ... } } }`, is compared as the `Column` inside. A layer counts as a background when it fills the box on both axes, also when it is shown under a condition.
- `Modifier.matchParentSize()` is read as filling the parent on both axes, like `fillMaxSize()`.
- A container that only clips its children, e.g. a screen viewport with `Modifier.clipToBounds()`, can be opened like a plain container, because clipping draws nothing of its own.
- A navigation bar shown under a condition, e.g. `if (showBar) CatalogBottomBar()`, keeps its bottom bar mark, so it pairs with a design "Tab Bar". Before, the optional copy lost the mark.
- `stringResource(R.string.x)` without format arguments gives the text as written, also when it holds a `%`, e.g. `30% Off`. Before, such a text was kept as an unresolved resource reference.

## [0.6.1] - 2026-12-08

### Fixed

- On Windows, a Compose file with a wildcard import of a theme package, such as `import com.example.ui.theme.*`, no longer fails with `Failed to transform Compose AST to IR: Illegal char <*>`. Theme discovery reads the imported package without the `*`.

## [0.6.0] - 2026-12-08

### Added

- `ContainerNode` has a new optional `role` field (`ContainerRole`: `LAYOUT`, `LAZY_LIST`, `LAZY_GRID`, `SURFACE`, `ICON_BUTTON`, `TOP_APP_BAR`, `SCAFFOLD`). The Compose handlers set it, and the Figma side leaves it `null`. It defaults to `null`, so older IR still reads. `--dump-ir` shows it as `role=...` on container lines.

### Changed

- The diff engine reads `ContainerNode.role` instead of Compose function names such as `"Scaffold"`, `"Card"` or `"Row"` (ADR-05). Lazy grids keep their own role, so checks limited to lazy lists still skip them.
- Split the largest source files without changing behaviour:
  - `ComposeValueParser` → colour parsing moved to `ComposeColorParser` (`extractColor`, `resolveColorExpression`, `extractVisualColor` and the other colour functions).
  - `ComposeModifierParser` → finding and unrolling the modifier chain moved to `ModifierExpressionFinder`.
  - `ComposeIrTransformer` → theme token folding moved to `ThemeTokenFolding`, loop and lazy item counting to `RepeatNodeFactory`, argument and slot binding for inlined composables to `ComposableArgumentBinder`, and applying call-site modifiers to emitted nodes to `CallSiteModifierApplier`.
  - `FigmaIrTransformer` → style and text mapping moved to `FigmaStyleMapper`, vector mapping to `FigmaVectorMapper`, and `collectDesignSectionHints` and `collectDesignBounds` to `FigmaDesignHintsCollector`.
  - Tests that call a moved public function directly moved with it, to `ComposeColorParserTest` and `FigmaDesignHintsCollectorTest`. Internal helpers stay tested through `ComposeModifierParser.parse` and `ComposeIrTransformer.transform`.
- `--dump-ir` shows why a Compose value is unknown, for example `color=unknown (Text color could not be read)`. Diagnostics are unchanged.
- Renamed `IRConformanceDiffVisitor` to `IrConformanceDiffVisitor` and `DiffWrapperFolding` (file and tests) to `WrapperFolding`.
- Moved the CLI packages `alanna.orchestrator`, `alanna.profiler` and `alanna.watch` to `alanna.cli.orchestrator`, `alanna.cli.profiler` and `alanna.cli.watch`.
- Added the shared core-ir helper `withAlpha(argbHex, alpha)`. The Compose parser and `StyleTokenRule` use it instead of their own copies, so a `.copy(alpha = ...)` colour is rounded the same way in both modules.

### Fixed

- A Figma node ID that is deleted or mistyped, which Figma returns as `null` inside a valid file, is reported as a missing node instead of failing to parse, and such a response is no longer written to the cache.
- Figma branch links (`/design/<fileKey>/branch/<branchKey>/...`) load the branch, and a trailing `#fragment` in a Figma link is ignored.
- Figma API requests time out after 10 seconds without a connection or 30 seconds without a response, and report a network error that suggests retrying or using cached designs.

### Removed

- `GradientOrientation.DIAGONAL` is removed from the IR. Neither the Compose nor the Figma pipeline produced it, because gradients that do not run exactly from top to bottom or from left to right are reported as unknown, so no stored IR can contain the value.

## [0.5.0] - 2026-12-08

### Added

- Values written in the code, such as call-site arguments, local values, file constants and enum constants, select a conditional branch when its condition is known.
- Static text alignment checks, read from left to right so `TextAlign.Start` matches a design text aligned left, and a comparison for linear gradients that run exactly from top to bottom or from left to right. Other gradient directions stay unknown.
- Section matching for design frames without Auto Layout: loose layers whose texts belong to one Compose container (for example a picture, heading and body text for one `Column`) are grouped into one comparison section, with the gaps measured from the layer positions. A section inside a `LazyColumn` gets its own header section.
- In a design frame without Auto Layout, a child's distance from the frame edge or from the layer above it is compared with the Compose padding that places the content there. Edges that depend on alignment, a weighted sibling or the content's size are left unchecked.

### Changed

- The start scripts run the JVM with the C1 compiler and the serial garbage collector, which shortens single validations without slowing warm `--watch` runs.
- `LayoutMatchHints` has a new optional `designBounds` map (`DesignBounds` by layer ID), filled by the new `FigmaIrTransformer.collectDesignBounds` for every visible design layer with a readable bounding box, and `ValidationContext` has a new optional `freePositionParent` field. Both default to empty, so existing callers are unaffected.
- `BorderStroke` has a new optional `edges` field with the edges a stroke is drawn on. It defaults to `null`, meaning all four edges, so existing IR and callers are unaffected. Figma layers fill it from `individualStrokeWeights`.

### Fixed

- Resolved named dimensions in their component's declaring file and discovered nested theme objects and split Android string resources.
- Kept navigation regions separate from repeat-template candidates in unordered design matching.
- Recognized a device status band with a full-width vector backdrop, matched system layer names written without spaces such as `HomeIndicator`, and paired bottom navigation rows like top ones.
- Treated empty, unpainted Compose containers as spacers and folded weighted slot boxes in custom navigation bars, including slots that choose their content with a condition.
- Counted loops over `Enum.entries` and `Enum.values()` from the enum's declared constants.
- Wrote redirected standard output and error as UTF-8, so `--json` output stays valid UTF-8 on Windows.
- Moved a bottom navigation shell's own padding onto the projected row instead of refusing the projection.
- Applied a Figma text layer's own `opacity` to its text colour, as Figma draws it.
- Compared a design child that fills a centred row with equal top and bottom padding as a hugging child centred by `verticalAlignment = CenterVertically`. Children with a background or border are still compared as they are.
- Read named arrangement gaps such as `Arrangement.spacedBy(ItemGap)` from declarations in the same file, and treated `Modifier.selectableGroup()` and `Modifier.clearAndSetSemantics {}` as layout-neutral.
- Folded the slots of a custom bar marked as a navigation region while its children are paired, so a changed action label still pairs instead of being reported as a missing accessory.
- Kept a flat trailing design list intact when the design and Compose containers already have the same number of children.
- Compared a divider at the edge of a Compose column, such as `Column { Row(); HorizontalDivider() }`, as the column's border when the paired design frame draws its separator as a stroke on that edge only (read from Figma's `individualStrokeWeights`). A design frame with a full outline keeps the divider as a child, so the difference is still reported. The row now pairs with the frame's child, and the divider thickness is compared with the stroke width.
- Stopped reporting a direction difference between a `Row` and a `Column` that each hold one child. Their alignment is still compared on the same physical axis.
- Compared a text inside a Compose box that only adds side insets, such as `Box(Modifier.padding(horizontal = 37.dp)) { Text(...) }`, as the text itself. A one-line text in a weighted slot box takes the slot's width and horizontal placement. A design frame with equal top and bottom padding around its text is opened in the same way.
- Left out the alignment of a one-line design text that grows with its width (`textAutoResize = WIDTH_AND_HEIGHT`), because the alignment cannot move such a text.
- Accepted a design text that fills its frame against a hugging Compose text that its `Box(contentAlignment = ...)` places at the same position, and a hugging design layer whose measured size equals a fixed Compose size.
- Moved the outer inset of a design container's first or last child onto the container when the Compose container holds that inset itself, e.g. `Row(Modifier.padding(end = 16.dp))`.
- Skipped an alignment comparison on an axis where the design container's only child fills the measured space, and treated a fixed design height equal to the measured parent height as filling the parent.
- Compared the top inset of a section built from loose design layers with the Compose column's top padding, when the section starts with the column's first child. The space before a child is now also found through a `when` branch and through the first child of a wrapper column.
- Read a colour parameter used in `Modifier.background(...)` from its call-site argument, also when the argument names a colour object member such as `AppColors.Blue`. A shape named by a same-file `val` or passed in as a parameter is followed once to its value.
- Kept loose design layers grouped as one section when exactly one text differs from the Compose text, and grouped the remaining loose layers by elimination when the Compose level has one unmatched container and the layers before and after it are already accounted for.
- Paired a design text with a Compose text whose value cannot be read statically when both use the same font size, so the pairing no longer depends on list order alone.
- Left out the top inset of a free-positioned layer that another layer covers from above, moved the space above a padded inner Compose column into the section's top padding, and accepted a fixed design size that equals its parent's inner space against a Compose child that fills the parent.
- Collapsed a design frame or instance without Auto Layout that only holds two or more vector shapes, including a drawn path, into one icon leaf. A fill in the colour of the layer behind it is allowed, and a drawing in several colours gets an unknown tint.
- Paired a design icon or image with the Compose one when each is the only leaf of its kind among the children of a free-positioned frame.
- Mapped a design text that only holds icon-font glyphs from the Unicode Private Use Areas, such as SF Symbols, to an icon leaf with the text colour as tint. A hugging glyph size is left unknown.
- In a design frame without Auto Layout, wrapped a filled inset rectangle or ellipse and the one text or leaf drawn inside it into one container painted like the shape, as in `Box(Modifier.background(color, CircleShape)) { Icon(...) }`. A shape with several layers on top stays a sibling. An ellipse with equal sides is circular.
- Gave a design group without paint the background, shape and border of a first rectangle or ellipse that covers it, and paired two containers when each is the only child of its parent.
- Paired a design text with the Compose text when each is the only text among the children of a free-positioned frame, so a changed font size is reported on the pair.
- When a design list has no measured parent bounds, compared a fixed design width with the Compose width available to the children.
- Accepted a fixed-width, start-aligned design text whose width equals the Compose width available to it against a hugging Compose text, and a fixed design child that reaches the inner end edge of its row against a weighted Compose child.
- Read an empty Compose box that only paints, such as `Box(Modifier.size(25.dp).border(2.dp, color, CircleShape))`, as a shape when it is compared with a design rectangle or ellipse. An optional branch that pairs directly with a design layer is no longer treated as unrelated.
- Stopped counting a name without letters or digits, such as an icon glyph layer named after its own character, as a conflicting label, and used an equal icon tint as evidence when choosing between branches.
- Matched a design card drawn behind the rows of a list with the Compose loop, compared the card's fill with the fill of each loop item, and accepted rows drawn as groups without Auto Layout as loop items. In such a row a padded Compose `Row` is opened against the plain layers, and the only line pairs with the only divider, also when the divider is padded.
- Grouped the plain layers that a padded Compose `Row` pairs with in a design group without Auto Layout into a row section, and compared the row's start and end padding with the distance between those layers and the design card painted behind the loop. An icon glyph narrower than the fixed Compose icon box may sit anywhere in that box, so the padding is accepted within that range. Without bounds the `Row` is still opened, and without a painted card its padding is not compared.

## [0.4.0] - 2026-12-04

### Added
- `--check-for-updates` to check the published Alanna version on demand and report the outcome.

### Changed
- A version tag now publishes the verified release and updates Homebrew and Scoop automatically after both install checks pass.

## [0.3.0] - 2026-12-04

### Added
- A daily update notice for interactive Homebrew and Scoop installs when a newer package is available.

## [0.2.2] - 2026-12-04

### Added
- Tag-triggered release builds with verified ZIPs for macOS and Windows, plus automated Homebrew and Scoop package updates through a pull request.

### Fixed
- Made source-location test paths portable and bundled synthetic Figma fixtures so the standard test suite runs from a clean checkout.

## [0.2.1] - 2026-12-03

### Added
- `distribution/` for running Alanna from inside another repository: `vendor.sh` copies the `installDist` output to `tools/alanna/`, adds root launchers `alanna` and `alanna.bat` that find Java 17+ without shell configuration (`JAVA_HOME`, `/usr/libexec/java_home`, Android Studio's bundled runtime, then `java` on PATH), agent instructions (`AGENTS.md`), a one-page developer quickstart (`QUICKSTART.md`, copied as `ALANNA_QUICKSTART.md`), and LF/executable-bit git settings.
- macOS GitHub Actions workflow checking the launcher without `JAVA_HOME`.
- `README.md`, Apache-2.0 `LICENSE` and `NOTICE`.

### Changed
- Removed references to private thesis material from code comments and CLI help text and added `docs/requirements.md`.
- Real-world Compose test inputs moved from `compose_examples/` to `compose/src/test/resources/realworld/`.
- The latency benchmark (`:cli:benchmarkTest`) now uses the bundled LifeTogether Planning and Shopping screens. The large community stress screen runs only when it is available locally and is skipped otherwise.

### Fixed
- Figma component instances without fill, stroke, radius, effect or clipping are now treated like undecorated frames, so an icon instance such as `Icon/arrow back` unwraps to the Compose `Icon` instead of giving `NODE_TYPE_MISMATCH`. `FigmaInstanceNode` now reads `clipsContent` and `effects`.
- Layer names match Compose names regardless of spaces, hyphens and underscores, so `Top app bar` pairs with `TopAppBar`.
- A standard icon button whose content is a single `Icon` gets the Material 48dp x 48dp touch target instead of `HUG`. Icon buttons with other content keep the previous behaviour.
- The slot spacing inside Material top app bars is reported as unknown instead of 0dp.
- The default vertical padding of `Button`, `ElevatedButton`, `FilledTonalButton`, `OutlinedButton` and `TextButton` is unknown, because Material centres the label in a 40dp minimum height. The horizontal defaults (24dp and 12dp) are still checked.
- Dividers compare by thickness: a Figma LINE uses its stroke weight instead of a 0dp bounding box, and `HorizontalDivider`/`VerticalDivider` read `thickness` (default 1dp).
- Figma JSON that starts with a UTF-8 byte order mark (written by Windows PowerShell 5.1 `Out-File`) is now parsed instead of failing with `Unexpected JSON token at offset 0`.
- A generic Compose container holding a loop, such as `Row { repeat(n) { Box(...) } }`, can pair with a Figma container of any item count instead of being rejected by the child-count check.
- Line spacing in wrapping layouts is compared: a Figma Auto Layout frame with `layoutWrap: WRAP` maps to a flow layout whose line spacing is `counterAxisSpacing` (0dp when omitted), and `FlowRow`/`FlowColumn` without the cross-axis arrangement get Compose's default of 0dp instead of an absent value.
- Icon sizes are compared: an `Icon` without a size modifier gets the Material 24dp x 24dp box, and an icon unwrapped from a Figma icon frame (for example `Icon/info` 20dp x 20dp around a 17dp vector) is compared exactly with the frame size instead of with the range allowed for raw vector glyphs.

## [0.2.0] - 2026-12-03 (First public beta)

Feature-complete beta: comparison engine, validation rules, reporters and watch mode. From this release the project follows Semantic Versioning 2.0.0.

### Added
- Persistent on-save watcher daemon (`--watch`, `FR-14`, `ADR-02`) across `:compose` and `:cli`:
  - Added `PsiAstCache` (bounded in-memory LRU keyed on normalized `Path` with `lastModifiedTime` + byte size freshness validation) and active source file tracking to `KotlinFileParser`.
  - Extended `ValidationPipelineOrchestrator` with opt-in in-memory watch caching (`PsiAstCache` + in-memory Figma IR reuse with `lastModifiedTime` checks on local JSON files) and `watchedSourceFiles` reporting.
  - Added `alanna.watch` (`EventDebouncer` with 150 ms trailing-edge debouncing and single-flight coalescing, dynamic Java NIO `FileSystemWatcher` tracking primary + resolved feature/theme files while filtering editor temp artifacts, and non-crashing `WatchRunner` supporting ANSI terminal clearing, `NO_COLOR` text separators, and clean `--watch --json` streaming).
- Pipeline profiler and `--profile` benchmark flag (`FR-18`, `NFR-01`, `NFR-02`) across `:figma` and `:cli`:
  - Updated `FigmaIngestionService.fetchParsedDocument(target, ...)` to return `FigmaIngestionResult` (`FigmaIngestionSource`, `FigmaIngestionMetrics`), isolating local cache/file/JSON-parsing overhead from external Figma REST API network latency.
  - Added `alanna.profiler` (`PipelineProfiler`, `PipelinePhase`, `PhaseTiming`, `PipelineProfile`, `ProfileTableFormatter`) and instrumented `ValidationPipelineOrchestrator` (`PSI parse`, `Compose IR`, `Figma ingestion`, `Figma IR`, `Conformance diffing`) plus `AlannaCommand` (`Diagnostic reporting`), emitting the formatted ASCII benchmark table to `stderr` when `--profile` is enabled without altering `stdout`.
  - Added deterministic profiler unit tests (`PipelineProfilerTest`, `FigmaIngestionServiceTest`) and a dedicated `@Tag("benchmark")` suite (`PipelineLatencyBenchmarkTest` via `./gradlew :cli:benchmarkTest`) verifying `< 300 ms` cached execution (`NFR-01`) and `< 400 ms` cold local overhead excluding external network time (`NFR-02`).
- CLI integration of `:diff`, standard compiler exit codes (`0`/`1`/`2`), and validation flags in `:cli` (`AlannaCommand`, `ValidationPipelineOrchestrator`, `PipelineOrchestrator`):
  - Separated `PipelineOrchestrator` contracts into `validate(ValidateRequest): ValidationResult` and `dumpIr(DumpIrRequest): DumpIrResult` sharing `IngestionOptions` and `PipelineFailure`, keeping `--dump-ir` cleanly decoupled from `:diff`.
  - Wired `ConformanceDiffEngine` with all four canonical rules (`TopologyRule`, `SpacingToleranceRule`, `SizingConstraintRule`, `StyleTokenRule`) via `CompositeRuleEngine` into `ValidationPipelineOrchestrator.validate(...)`, forwarding `toleranceDp` and pre-diff warnings (`RedundantBoxWrapper`, `SuggestedDimensionToken`) through `ValidationContext`.
  - Added `--tolerance <dp>`, `--format <terminal|json>` (with `--json` shorthand and `-v`/`--verbose` JSON pretty-printing), `--fail-on-warning`, and `--no-color` (plus `NO_COLOR` environment support) in `AlannaCommand`, wired through `ReporterFactory` and enforcing compiler exit codes (`0` = OK / warnings without `--fail-on-warning` / IR dump, `1` = validation error, `2` = fatal pipeline or CLI usage error).
- `JsonAgentReporter`, `DiagnosticReporter`, `ReportFormat`, `ReporterConfig`, and `ReporterFactory` in `:diff` (`alanna.diff.report`): introduces the polymorphic `DiagnosticReporter` strategy interface implemented by both `TerminalConsoleReporter` and `JsonAgentReporter`, type-safe format configuration via `sealed interface ReporterConfig` and `ReportFormat.fromCliName(...)` (prepared for future SARIF v2.1.0 export, `FR-17`), and compact token-efficient JSON output (`{"status":"ok|warning|fail","errors":...,"warnings":...,"diagnostics":[...]}`) omitting `message` whenever structured `expected`/`actual` values are present (`FR-11`).
- `TerminalConsoleReporter` in `:diff` (`alanna.diff.report`) and pre-diff interleaving in `DiagnosticCollector` / `ConformanceDiffEngine`: formats `LayoutDiagnostic` findings in UNIX compiler syntax (`file:line:column: [SEVERITY: RULE_ID] message (Figma: name [id])`) reusing `SourceLocationFormatter` without ANSI codes on the location prefix for clickable Android Studio terminal hyperlinks (`FR-10`, `NFR-04`), applies ANSI red/yellow/green highlighting (`[OK]` status and summary footer) with `ansiEnabled` toggle, preserves canonical diagnostic order via `DiagnosticCollector.addAllInterleaved(...)` (interleaving pre-diff warnings at matching same-file positions without disrupting multi-file tree order), and exposes `report(diagnostics, sink: Appendable)` / `format(diagnostics)`.
- Rule 4 and pre-diff warning mapping in `:diff` (`StyleTokenRule` in `alanna.diff.rules`, `PreDiffDiagnosticMapper` in `alanna.diff.engine`): validates literal and tokenized colors (`ColorValue.Literal` and `ColorValue.TokenRef` via `resolvedHex`/`resolvedDarkHex` plus `alphaOverride` normalized to `#AARRGGBB` under `Locale.ROOT`) across backgrounds, text, icon tints, and borders; checks `fontSizeSp`, `fontWeight`, `CornerRadius` (uniform, per-corner, and pill/circle `isCircular` equivalence), and `BorderStroke`; and maps static code-smells (`HARDCODED_TEXT_DP_WARNING`, `REDUNDANT_BOX_WARNING`, `SUGGESTED_DIMENSION_TOKEN_WARNING`) to `DiagnosticSeverity.WARNING` (`FR-09`, `FR-13`, `FR-15`).
- Rule 3 in `:diff` (`SizingConstraintRule` in `alanna.diff.rules`): validates horizontal/vertical `FILL`, `HUG`, and `FIXED` constraints (interpreting Compose `Absent` via canonical IR semantics as primary-axis `weight` -> `FILL` or implicit `HUG`, and comparing fixed `DimensionValue.valueDp` within `context.toleranceDp`), evaluates `LayoutWeight` value/fill mismatches and warns on unconditional primary-axis `FILL` without `Modifier.weight` in multi-child containers (`ValidationContext.parentSiblingCount`), checks `aspectRatio` within configurable `aspectRatioTolerance`, and emits `HARDCODED_OFFSET_WARNING` for static non-zero coordinate offsets (`FR-07`, `FR-08`).
- Rule 2 in `:diff` (`SpacingToleranceRule` in `alanna.diff.rules`): validates inter-child spacing via `Spacing.gapDp(index)` across `Uniform`, `Variable`, `Token`, and `WithSpacers` (skipping non-scrollable 0–1 child containers to prevent false positives), evaluates all four `PaddingEdge`s via `PaddingValues.effectiveDp(edge)` with edge-specific diagnostics (`PADDING_<EDGE>_MISMATCH`), reconciles `scrollContentInsets` (`SCROLL_INSET_<EDGE>_MISMATCH` or combined with `compose.padding` on scrollable lists when Figma omits `scrollContentInsets`), honors configurable `context.toleranceDp` (`FR-08`), and attaches precise `SpacerContribution`, `spacingLocations`, and `paddingLocations` references (`NFR-03`).
- Rule 1 in `:diff` (`TopologyRule` in `alanna.diff.rules`): validates container direction (`TOPOLOGY_DIRECTION_MISMATCH`, skipping `IrValue.Unknown`), visible child count ranges accounting for `isOptional`, `ChoiceNode`, and `RepeatNode` (`CHILD_COUNT_MISMATCH`), primary and counter alignments (`ALIGNMENT_PRIMARY_MISMATCH`, `ALIGNMENT_COUNTER_MISMATCH`) with swapped-axis suppression, and `FlowLayout` presence plus `lineSpacing` tolerance (`FLOW_LAYOUT_MISMATCH`, `FLOW_LINE_SPACING_MISMATCH`).
- Rule framework in `:diff` (`alanna.diff.rules`): decoupled `LayoutValidationRule` interface, Fail-Fast immutable `CompositeRuleEngine` implementing `NodePairEvaluator` for deterministic polymorphic rule orchestration, Fail-Fast `LayoutDiagnostic` invariants and `LayoutDiagnostic.withNodes(...)` traceability helper (NFR-03), and convenience `ConformanceDiffEngine(nodePairEvaluator)` constructor.
- Dedicated `:diff` conformance engine core (`alanna.diff.engine`): Parr Pattern 13 `IrConformanceDiffVisitor`, `ConformanceDiffEngine`, 3-state `IrValueComparison` (silently skipping `IrValue.Unknown`, including Figma containers lacking Auto Layout), deterministic `ChoiceNode` multi-node/empty branch selection (`ChoiceBranchSelector`), `RepeatNode` template matching with repeat-scoped diagnostic deduplication and known-count checks (`RepeatNodeMatcher`), `ValidationContext`, `DiagnosticCollector`, `LayoutDiagnostic`, and pluggable `NodePairEvaluator` / `ChildAlignmentStrategy` extension seams.
- Compose IR code-smell signals and Icon tinting (`FR-07`, `FR-13`):
  - `ComposeModifierParser` now parses `Modifier.offset(...)` and `Modifier.absoluteOffset(...)` into `SizingConstraints.offset` (`LayoutOffset(x, y)`), distinguishing static dp/token offsets (including negative values and chained accumulation) from dynamic lambda overloads (`IrValue.Unknown("Dynamic lambda offset")`). `RedundantBoxFlatteningPass` preserves boxes with offsets, `SubpixelRoundingPass` rounds offset coordinates, and `AsciiTreePrinter` displays `offset=[x=..., y=...]`.
  - `ComposeTypographyParser` and `TextHandler` now record hardcoded `.dp` text sizes (`.dp`, `.dp.toSp()`, `.dp.value.sp`, and `with(LocalDensity.current) { ... }`) in optional `TextNode.hardcodedFontSizeDp` with an explicit `IrValue.Unknown` reason on `fontSizeSp`, enabling downstream rules to distinguish `FR-13` code-smells from other unknown expressions.
  - `VisualLeafHandler` now extracts `Icon(..., tint = ...)` into `LeafNode.tint` (supporting color literals, literal `.copy(alpha = ...)`, resolved `MaterialTheme.colorScheme.*` tokens, custom references, `Color.Unspecified` as `Absent`, and omitted/`LocalContentColor.current` as `Unknown`), rendered as `tint=...` in `AsciiTreePrinter`.
- Uniform pre-diff warning contract in `:core-ir` (`PreDiffWarning.RedundantBoxWrapper`, `PreDiffWarning.SuggestedDimensionToken`, `IrPassResult`) and `LayoutNode.collectSuggestedTokenWarnings()` with per-node deduplication, wired into `ValidationPipelineOrchestrator` and exposed via `PipelineResult.Success.warnings`.
- Bounded Multi-File AST Inlining for project-internal Composables (`FR-12`): `ExternalComposableResolver` lazily resolves explicit, aliased, and wildcard project imports, intra-package siblings, multi-component package files, and `object`-scoped composables (e.g. `Skeletons.SectionDetail`) using O(1) source-root heuristics and per-run caching. `ComposeIrTransformer` expands resolved sub-components up to cross-file depth `d <= 2` with cross-file cycle protection (`InliningKey`), lambda-slot substitution (`content()`, `content.invoke()`, `subtitle?.invoke()`), call-site modifier merging, and external `SourceLocation` preservation, wired automatically in `ValidationPipelineOrchestrator`.
- MaterialTheme shape tokens (e.g. `MaterialTheme.shapes.large`) are now statically resolved to concrete `CornerRadius` values via project-specific `Shape.kt` discovery in `ThemeFinder` and `ComposeThemeParser`, falling back to standard Material 3 `ShapeDefaults`.
- Compose IR now extracts `Modifier.aspectRatio` into `SizingConstraints.aspectRatio`, supports binary fraction expressions (such as `2f / 3f` and `16f / 9f`) via `ComposeValueParser.extractFloat`, and statically derives the opposite fixed dimension when one dimension is fixed literal dp.
- Compose IR now tracks lazy-list scope across conditional branches (`if`, `when`, `let`), extracting nested `item`, `items`, and `itemsIndexed` templates with their original conditions and declaration ordering.
- Compose IR now identifies wrapping layouts from `FlowRow` and `FlowColumn` and reports line spacing, line placement, and declared limits in JSON and ASCII.

### Fixed
- Match the two rows of a footer form inside a design margin. Keep confirmed shadow layers out of the content count and compare the external gap to the preceding control independently of the form's padding.
- Keep grouped-list matching when an action label changes, using two distinct literal prefixes from interpolated text as evidence when they identify a unique section.
- Match separately positioned Scaffold bottom bars with nested Figma sections on the supported grouped-list layout. When the fixed section and repeated items visibly change order, report `CHILD_ORDER_MISMATCH` and continue checking the matched sections.
- Fixed issue where Figma `BOOLEAN_OPERATION` nodes (and compound vector icons with nested paths and unions) were mapped to nested `STACK` containers, now collapsing them directly into a single canonical `LeafNode(kind = LeafKind.ICON)` with outer bounding constraints and inherited fills.
- Conditional modifier branches containing exclusively layout-neutral modifiers (such as `.then(if (condition) Modifier.clickable { } else Modifier)`) are now recognized as layout-neutral in `ComposeModifierParser`, preserving preceding sizing constraints (such as `fillMaxWidth()`) and container padding instead of invalidating them.
- Fixed issue where `MaterialTheme.shapes.*` tokens in `.clip()`, `Card(shape = ...)`, buttons, chips, and text fields fell back to `Unknown("Clip shape could not be read")` instead of resolving to concrete corner radius values.
- Composable functions with modifier parameters (e.g. `modifier: Modifier = Modifier`) are now recognized as valid modifier receivers in `hasUnreadableModifier`, preserving the component's internal sizing constraints, styling, and padding instead of marking them as unreadable.
- Official Compose window insets (e.g. `imePadding`, `systemBarsPadding`) and scroll modifiers (e.g. `verticalScroll`, `horizontalScroll`) are now recognized as layout-neutral in `ComposeModifierParser`, preventing them from invalidating sizing constraints (such as `fillMaxSize`) or polluting padding with unknown flags.
- Fixed regression where `Modifier.aspectRatio` triggered fail-safe checks in `hasUnreadableModifier`, invalidating valid sizing constraints (e.g. `width(100.dp)`) across modifier chains.

### Changed
- Layout comparison hints travel alongside the layout trees. The Kotlin `LayoutNode` API no longer exposes the Scaffold slot or design-frame hints. Serialized layout dumps retain their existing fields.
- Internal diff traversal can emit a `GroupedContent` alignment step for a Figma frame grouping a Scaffold's list and bottom bar. The layout dumps retain their existing format.
- Breaking internal `:cli` orchestrator API change: `PipelineOrchestrator` and `ValidationPipelineOrchestrator` now separate `validate(ValidateRequest): ValidationResult` from `dumpIr(DumpIrRequest): DumpIrResult` over shared `IngestionOptions` and `PipelineFailure`, and `AlannaCommand` now exits with code `2` (instead of `1`) on fatal syntax, Figma, configuration, or CLI usage errors while reserving exit code `1` for layout validation failures.
- Breaking internal `:diff` API change. `ChildAlignmentStep` includes `TypeMismatch`. The default diff engine aligns concrete children with one-element lookahead and reports `MISSING_NODE_ERROR`, `EXTRA_NODE_WARNING`, and `NODE_TYPE_MISMATCH`.
- Breaking IR output change. Figma `LeafKind.ICON` nodes (`VECTOR` and collapsed `BOOLEAN_OPERATION`) now map their solid vector fill to `LeafNode.tint` instead of `StyleProperties.background` (leaving `style.background` `Absent`), aligning 1:1 with Compose `Icon(..., tint = ...)` and mirroring `TextNode.color`.
- Breaking internal `:core-ir` API change. `LayoutNode.flattenRedundantBoxes()` now returns `IrPassResult(node, warnings)` instead of accepting an `onRedundantBox: (SourceLocation) -> Unit` callback, unifying pre-diff warning collection as pure return values.
- Breaking IR output change. Container direction in `ContainerNode.direction` is now represented as `IrValue<LayoutDirection>`. Explicit directions (`VERTICAL`, `HORIZONTAL`, `STACK`) are wrapped in `IrValue.Known`. Figma frames and groups lacking Auto Layout are mapped to `IrValue.Unknown("Figma container lacks Auto Layout direction")` with `Absent` spacing and padding, preventing un-autolayouted containers from falsely defaulting to `STACK`.
- Breaking IR output change. Compose and Figma preserve unknown layout distances, axis sizing, and visual values. Fixed sizing uses a single `measure` for literals and tokens. Padding keeps contributions per edge, and lazy content padding appears under `scrollContentInsets`.
- Breaking Compose IR output change. Each entry in `ChoiceNode.branches` is now an object with a required `nodes` array. For example, `{"branches":[{"type":"text","text":"Edit","fontSizeSp":14}]}` becomes `{"branches":[{"nodes":[{"type":"text","text":"Edit","fontSizeSp":14}]}]}`. An empty alternative is represented by `{"nodes":[]}`.
- Preserve mutually exclusive UI paths after early returns, group UI emitted by the same condition, and extract UI from safe-call `let` blocks and `AlertDialog` slots.
- Breaking IR output change. Alignment, flow, typography, layout weight, and colors and backgrounds distinguish known, unknown, and absent values in Compose and Figma. Compact JSON labels unknown values with `{"type":"unknown"}` and can omit documented defaults. Verbose JSON labels all three states.
- Read positional Compose alignment, follow one local constant, separate flow item alignment from line placement, and use `reverseLayout` for lazy-list arrangement defaults. ASCII dumps show horizontal and vertical alignment.
- Compose text reports its preview source kind, typography role, explicit line limit, and overflow setting.
- Breaking Compose IR output change. `Modifier.weight` now uses `constraints.weight` with `value` and `fill`. Width and height rules come from their own modifiers.

## [0.1.0] - 2026-11-18 (Internal alpha milestone)

Internal alpha: Figma ingestion, PSI parsing and the canonical IR.

### Added
- Multi-module Gradle architecture (`:core-ir`, `:compose`, `:figma`, `:cli`).
- Canonical immutable Intermediate Representation (`LayoutNode`, `StyleProperties`, `Constraints`) in `:core-ir`.
- Static Kotlin Jetpack Compose AST parser (`KotlinFileParser`) with fail-fast syntax checking via `kotlin-compiler-embeddable` in `:compose`.
- Target composable resolver with convention matching and override support (`TargetComposableResolver`).
- Compose IR transformer with modifier parsing, semantic theme token extraction, and constant folding (`ComposeIrTransformer`).
- Immutable Parr Pattern 15 rewrite passes:
  - Spacer Desugaring (`desugarSpacers`)
  - Redundant Box Flattening (`flattenRedundantBoxes`)
  - Subpixel Rounding (`roundSubpixels`)
- Offline-first Figma REST API client and transparent XDG disk cache manager (`FigmaIngestionService`, `DiskFigmaCache`) in `:figma`.
- Figma URL regex parser (`FigmaTargetParser`) supporting direct browser links (`/design/` and `/file/`), node-id normalization, and offline `.json` test screens.
- Fail-Fast pipeline orchestrator (`ValidationPipelineOrchestrator`) coordinating sequential ingestion and transformation.
- Clikt CLI runner (`AlannaCommand`) supporting hybrid positional and named arguments, `--refresh`, `--no-cache`, and exit codes 0/1.
- Dynamic version synchronization from Gradle build system (`AlannaVersion`).
- Recursive ASCII tree printer (`AsciiTreePrinter`) with box drawing glyphs (`├──`, `└──`) and rich metadata in `:core-ir` (FR-19).
- `--dump-ir` CLI option with selective execution (`all`, `compose`, `figma`) for isolated debugging (FR-19).
- Machine-readable `--json` serializable dump output for AI agents (FR-11, FR-19).
- Data-driven test suites using JUnit 5 `@ParameterizedTest` (`@EnumSource`, `@MethodSource`, `@CsvSource`).
- Compose IR extraction for solid backgrounds, including same-file color constants, static theme values, and explicit alpha overrides.
- Unverified background reasons in Compose IR dumps for unsupported or competing paints.
