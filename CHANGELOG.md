# Changelog

All notable changes to the Alanna CLI project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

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
- Dedicated `:diff` conformance engine core (`alanna.diff.engine`): Parr Pattern 13 `IRConformanceDiffVisitor`, `ConformanceDiffEngine`, 3-state `IrValueComparison` (silently skipping `IrValue.Unknown`, including Figma containers lacking Auto Layout), deterministic `ChoiceNode` multi-node/empty branch selection (`ChoiceBranchSelector`), `RepeatNode` template matching with repeat-scoped diagnostic deduplication and known-count checks (`RepeatNodeMatcher`), `ValidationContext`, `DiagnosticCollector`, `LayoutDiagnostic`, and pluggable `NodePairEvaluator` / `ChildAlignmentStrategy` extension seams.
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
