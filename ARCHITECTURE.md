# Alanna CLI architecture

Alanna extracts layout information from Jetpack Compose source and Figma or Penpot designs into a shared intermediate representation (IR), and then compares the two. The Compose path reads Kotlin syntax through PSI and can extract a layout without building the target Android project.

## Modules and data flow

| Module                            | Responsibility                                                                                                  | Main entry points                                                               |
|-----------------------------------|-----------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------|
| `:cli` (cli/)                     | Parses command-line arguments, runs the pipeline and writes reports or IR output.                               | `Main.kt`, `CheckCommand.kt`, `ValidationPipelineOrchestrator.kt`               |
| `:compose` (compose/)             | Parses Kotlin, locates the target composable and maps its layout to IR.                                         | `KotlinFileParser.kt`, `TargetComposableResolver.kt`, `ComposeIrTransformer.kt` |
| `:figma` (figma/)                 | Loads Figma node data and converts the selected design to IR.                                                   | `FigmaTargetParser.kt`, `FigmaIngestionService.kt`, `FigmaIrTransformer.kt`     |
| `:penpot` (penpot/)               | Loads Penpot JSON or RPC data and converts the selected board to IR.                                            | `PenpotTargetParser.kt`, `PenpotIngestionService.kt`, `PenpotIrTransformer.kt`  |
| `:design-common` (design-common/) | Shares provider-neutral target contracts, atomic disk caching, OS TLS trust, and value helpers across providers.| `DesignTarget.kt`, `DiskDesignCache.kt`, `SystemTrustManager.kt`, `DesignValues.kt` |
| `:diff` (diff/)                   | Pairs the nodes of the two layout trees, compares each pair and formats the findings.                           | `ConformanceDiffEngine.kt`, `IrConformanceDiffVisitor.kt`, `rules/`             |
| `:core-ir` (core-ir/)             | Defines the shared layout model and provides normalization, building blocks and tree printing.                  | `LayoutNode.kt`, `IrValue.kt`, `transform/`, `AsciiTreePrinter.kt`              |

`:cli` depends on the other modules. `:compose` and `:diff` depend only on `:core-ir`; `:figma` and `:penpot` depend on `:core-ir` and `:design-common`; `:core-ir` depends on none of them. The shared boundary is `LayoutNode`: `:diff` sees two layout trees and knows nothing about Kotlin syntax, Figma's API, or Penpot's API.

`alanna check` runs these steps in order:

1. **Compose** — `KotlinFileParser` parses the source, `TargetComposableResolver` selects the composable and `ComposeIrTransformer` builds the layout tree. The orchestrator then applies spacer desugaring and redundant-box flattening.
2. **Design** — `DesignTargetResolver` auto-detects Figma or Penpot (or respects `--provider`), and the matching `DesignSourceAdapter` (`FigmaDesignAdapter` or `PenpotDesignAdapter`) loads the design and builds the layout tree. The orchestrator removes system UI such as the status bar and applies redundant-box flattening.
3. **Comparison** — `ConformanceDiffEngine` starts `IrConformanceDiffVisitor`, which walks both trees. For each pair of containers it folds wrappers that draw nothing of their own, pairs the children and calls the four rules in `rules/`. The result is a `DiffReport` with the findings and the values that could not be compared.
4. **Report** — `ReporterFactory` writes the result as terminal text or JSON.

`ValidationPipelineOrchestrator` runs steps 1–3. A failure in one step ends the run and is returned as a `PipelineFailure`. An exception that is not caused by the user's files, the design or the network is a `PipelineFailure.InternalError`, which keeps the exception for `--verbose`. With `--dump-ir` it only runs the requested side or sides, without system UI removal and without a comparison.

## Where to start by task

Source paths below start at the linked package directory. Each module's tests live under `src/test/kotlin`.

### CLI and orchestration

Source root [cli/src/main/kotlin/alanna/cli](cli/src/main/kotlin/alanna/cli).

| Task                                                            | Start in                                                             | Relevant tests                                 |
|-----------------------------------------------------------------|----------------------------------------------------------------------|------------------------------------------------|
| Change a flag, argument, or CLI output format of `alanna check` | `CheckCommand.kt`                                                    | `CheckCommandTest.kt`                          |
| Change `alanna fetch`                                           | `FetchCommand.kt`                                                    | `FetchCommandTest.kt`                          |
| Change `alanna cache clear` or `alanna version`                 | `CacheCommand.kt`, `VersionCommand.kt`                               | `CacheCommandTest.kt`, `VersionCommandTest.kt` |
| Add a command or change the root command                        | `AlannaCommand.kt`                                                   | `AlannaCommandTest.kt`                         |
| Change an option or behaviour that all commands share           | `AlannaSubcommand.kt`, `FigmaOptions.kt`                             | the test of each command                       |
| Auto-detect Figma vs. Penpot targets or dispatch to an adapter  | `DesignTargetResolver.kt`, `DesignSourceAdapter.kt`                  | `DesignTargetResolverTest.kt`, `PenpotCliIntegrationTest.kt` |
| Trace which extraction steps run and how failures propagate     | `orchestrator/ValidationPipelineOrchestrator.kt`                     | `ValidationPipelineOrchestratorTest.kt`        |
| Find the inputs and results passed across the pipeline boundary | `orchestrator/ValidationConfig.kt`, `orchestrator/PipelineResult.kt` | `ValidationPipelineOrchestratorTest.kt`        |

### Compose extraction

Source root [compose/src/main/kotlin/alanna/compose](compose/src/main/kotlin/alanna/compose).

`parser/` holds the walk through a composable. Its subfolders hold one responsibility each: `handlers/` (Compose components), `values/` (values and names in Kotlin code), `modifiers/` (modifier chains), `theme/` (theme files and tokens), `material3/` (default values and versions) and `resources/` (Android resource files).

| Task                                                                                                             | Start in                                                                                                            | Relevant tests                                                  |
|------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------|
| Parse a Kotlin file or select the target composable                                                              | `psi/KotlinFileParser.kt`, `psi/TargetComposableResolver.kt`                                                        | `KotlinFileParserTest.kt`, `TargetComposableResolverTest.kt`    |
| Find the project's theme files                                                                                   | `parser/theme/ThemeFinder.kt`                                                                                       | `ThemeFinderTest.kt`                                            |
| Extract colors and shapes from theme declarations                                                                | `parser/theme/ComposeThemeParser.kt`                                                                                | `ComposeThemeParserTest.kt`                                     |
| Interpret modifier chains such as `Modifier.weight(2f)`, or read a value such as `16.dp`                         | `parser/modifiers/ComposeModifierParser.kt`, `parser/values/ComposeValueParser.kt`                                  | `ComposeModifierParserTest.kt`, `ComposeValueParserTest.kt`     |
| Find which modifier chain a call uses, or add a known modifier                                                   | `parser/modifiers/ModifierExpressionFinder.kt`                                                                      | `ComposeModifierParserTest.kt`                                  |
| Follow `if`, `when`, `then(...)` or a project modifier function in a chain, or see why part of it cannot be read | `parser/modifiers/ModifierChainReader.kt`, `parser/modifiers/ModifierValues.kt` (`merge`)                           | `ModifierChainReaderTest.kt`, `ModifierValuesTest.kt`           |
| Read a colour such as `Color(0xFF6750A4)` or `MaterialTheme.colorScheme.primary`                                 | `parser/values/ComposeColorParser.kt`                                                                               | `ComposeColorParserTest.kt`                                     |
| Trace how a composable becomes an IR node                                                                        | `parser/ComposeIrTransformer.kt`, `parser/handlers/ComposableHandlerRegistry.kt`                                    | `ComposeIrTransformerTest.kt`, `RealWorldScreenTest.kt`         |
| Follow how a call to a project composable is replaced with its body                                              | `parser/ComposableInliner.kt`, `parser/ComposableArgumentBinder.kt`                                                 | `ComposableInlinerTest.kt`, `MultiFileInliningTest.kt`          |
| Follow how blocks, `if`, `when` and loops are read, or how a loading branch is recognised                        | `parser/ControlFlowParser.kt`, `parser/RepeatNodeFactory.kt`, `parser/LoadingConditions.kt`                         | `ControlFlowParserTest.kt`                                      |
| Follow how theme tokens are read and folded, or how `strings.xml` is read                                        | `parser/theme/ThemeTokenLoader.kt`, `parser/theme/ThemeTokenFolding.kt`, `parser/resources/StringResourceLoader.kt` | `ThemeTokenIntegrationTest.kt`, `StringResourcesTest.kt`        |
| Follow how call-site modifiers such as `Modifier.padding(8.dp)` are applied to emitted nodes                     | `parser/modifiers/CallSiteModifierApplier.kt`                                                                       | `ComposeIrTransformerTest.kt`                                   |
| Trace how children are extracted or how lazy items are represented                                               | `parser/handlers/HandlerExtractionUtils.kt`, `parser/handlers/LazyListHandler.kt`                                   | `LazyListHandlerTest.kt`                                        |
| Follow how a sheet and its drag handle are read | `parser/handlers/SheetDragHandle.kt`, `parser/handlers/ScaffoldHandler.kt`, `parser/handlers/ModalBottomSheetHandler.kt` | `ScaffoldHandlerTest.kt`, `ModalBottomSheetHandlerTest.kt` |
| Follow text and typography extraction                                                                            | `parser/handlers/TextHandler.kt`, `parser/theme/ComposeTypographyParser.kt`                                         | `TextHandlerTest.kt`                                            |
| Read a Material component such as `Card` or `AssistChip`, or add a new one                                       | the handler in `parser/handlers/`, registered in `ComposableHandlerRegistry.kt`                                     | the test of each handler, `ComposableHandlerRegistryTest.kt`    |
| Follow how a name such as `shape` in `clip(shape)` is resolved to its value                                      | `parser/values/PsiExpressionUtils.kt` (`resolveValue`, `findValue`)                                                 | `CallSiteArgumentTest.kt`, `PsiExpressionUtilsTest.kt`          |
| Follow how a composable in another file is found                                                                 | `parser/ExternalComposableResolver.kt`                                                                              | `ExternalComposableResolverTest.kt`, `MultiFileInliningTest.kt` |
| Find the project's Material 3 version, or change a Material 3 default value                                      | `parser/material3/Material3VersionResolver.kt`, `parser/material3/Material3Defaults.kt`                             | `Material3VersionResolverTest.kt`, `Material3VersionTest.kt`    |

### Figma ingestion and mapping

Source root [figma/src/main/kotlin/alanna/figma](figma/src/main/kotlin/alanna/figma).

| Task                                                             | Start in                                                                             | Relevant tests                                                  |
|------------------------------------------------------------------|--------------------------------------------------------------------------------------|-----------------------------------------------------------------|
| Interpret a Figma URL or local JSON target                       | `target/FigmaTargetParser.kt`                                                        | `FigmaTargetParserTest.kt`                                      |
| Trace where Figma JSON comes from or how it is decoded           | `api/FigmaIngestionService.kt`, `api/FigmaRestClient.kt`, `model/FigmaJsonParser.kt` | `FigmaIngestionServiceTest.kt`                                  |
| Find the cache directory or investigate disk cache behavior      | `cache/FigmaCachePathResolver.kt`, `cache/DiskFigmaCache.kt`                         | `DiskFigmaCacheTest.kt`                                         |
| Follow how tilted layers get their own size | `model/TiltedLayerBounds.kt` | `TiltedLayerBoundsTest.kt` |
| Investigate how Auto Layout, sizing, and alignment map to IR     | `transform/FigmaIrTransformer.kt`, `transform/FigmaConstraintNormalizer.kt`, `transform/FigmaEmptyFrames.kt` | `FigmaIrTransformerTest.kt`, `FigmaConstraintNormalizerTest.kt`, `FigmaEmptyFramesTest.kt` |
| Investigate how fills, strokes, text and vector layers map to IR | `transform/FigmaStyleMapper.kt`, `transform/FigmaVectorMapper.kt`                    | `FigmaIrTransformerTest.kt`                                     |
| Find the section, bounds and shadow hints used for matching      | `transform/FigmaDesignHintsCollector.kt`                                             | `FigmaDesignHintsCollectorTest.kt`                              |

### Penpot ingestion and mapping

Source root [penpot/src/main/kotlin/alanna/penpot](penpot/src/main/kotlin/alanna/penpot).

| Task                                                                    | Start in                                                                                | Relevant tests                                        |
|-------------------------------------------------------------------------|-----------------------------------------------------------------------------------------|-------------------------------------------------------|
| Interpret a Penpot workspace URL or local JSON target                   | `target/PenpotTargetParser.kt`                                                          | `PenpotTargetParserTest.kt`                           |
| Trace Penpot RPC fetching, subtree pruning, or JSON tree reconstruction | `api/PenpotIngestionService.kt`, `api/PenpotRestClient.kt`, `model/PenpotJsonParser.kt` | `PenpotIngestionServiceTest.kt`, `PenpotRestClientTest.kt`, `PenpotJsonParserTest.kt` |
| Find the Penpot cache path or investigate disk cache behavior           | `cache/PenpotCachePathResolver.kt`, `cache/DiskPenpotCache.kt`                          | `DiskPenpotCacheTest.kt`                              |
| Investigate Flex, CSS Grid, sizing, `appliedTokens`, and style mapping  | `transform/PenpotIrTransformer.kt`, `transform/PenpotConstraintNormalizer.kt`, `transform/PenpotStyleMapper.kt` | `PenpotIrTransformerTest.kt` |
| Find the section and bounds hints used for matching                     | `transform/PenpotDesignHintsCollector.kt`                                               | `PenpotIrTransformerTest.kt`                          |

### Comparison

Source root [diff/src/main/kotlin/alanna/diff](diff/src/main/kotlin/alanna/diff).

`engine/` holds the walk through the two trees. Its subfolders hold one responsibility each:

- `preparation/`: prepares two paired containers, so their children can be paired and compared.
- `pairing/`: finds which children belong together.
- `folding/`: removes wrappers before a comparison.
- `scoring/`: measures how much two nodes look alike, and chooses an `if`/`when` branch.

`shared/` holds the findings, their rule ids, the context and small checks on nodes that several folders use.

A folder may only use the folders to its right, so it can be read without the ones that build on it:

`engine` → `preparation` → `pairing` → `folding` → `scoring` → `shared`

`rules/` and `report/` only use `shared/`. `ImportDirectionTest` checks this. When code is needed on both sides of an arrow, move it to the lower folder or to `shared/`.

| Task                                                                         | Start in                                                                                                                                                                                                                                                        | Relevant tests                                                                                                                                          |
|------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------|
| Trace how the two trees are walked                                           | `engine/ConformanceDiffEngine.kt`, `engine/IrConformanceDiffVisitor.kt`                                                                                                                                                                                         | `ConformanceDiffEngineTest.kt`                                                                                                                          |
| Find why a wrapper is folded or kept, or add a fold rule                     | `engine/preparation/ContainerPairPreparation.kt`, `engine/folding/ComposeFolding.kt`, `engine/folding/FigmaFolding.kt`, `engine/folding/WrappedRowFolding.kt` | `FoldRulesTest.kt`, `WrapperFoldingTest.kt`, `FreeLayerFoldingTest.kt`, `WrappedRowFoldingTest.kt` |
| Follow how the visible distance between two neighbours is compared           | `engine/pairing/VisibleGapAlignment.kt`, `rules/SpacingToleranceRule.kt`                                                                                                                                                                                        | `VisibleGapAlignmentTest.kt`, `SpacingToleranceRuleTest.kt`                                                                                             |
| Follow how margins, dividers, icon boxes and grouping frames are folded | `engine/folding/EdgeFolding.kt`, `engine/folding/DividerMarginFolding.kt`, `engine/folding/IconBoxFolding.kt`, `engine/preparation/FigmaGroupingWrapperFolding.kt`, `engine/preparation/ComposeGroupOpening.kt`, `engine/preparation/PlacementLayerOpening.kt`, `engine/preparation/ControlRowOpening.kt` | `WrapperFoldingTest.kt`, `DividerMarginFoldingTest.kt`, `FigmaGroupingWrapperFoldingTest.kt`, `ComposeGroupOpeningTest.kt`, `PlacementLayerOpeningTest.kt`, `ControlRowOpeningTest.kt` |
| Follow how space written in different places is compared, e.g. margin and padding | `engine/preparation/InsetPlacement.kt`, `engine/preparation/ModalControlInsets.kt` | `InsetPlacementTest.kt`, `ModalControlInsetsTest.kt` |
| Follow how the texts of a filled or empty text field are compared | `engine/preparation/TextFieldFitting.kt`, `shared/TextFieldLayout.kt`, `engine/scoring/ChoiceBranchSelector.kt` | `TextFieldFittingTest.kt`, `ChoiceBranchSelectorTest.kt` |
| Find why a tab line, a typed symbol or the root of a screen is compared differently from the design | `engine/folding/TabLineFolding.kt`, `engine/folding/SymbolIcon.kt`, `engine/folding/RootPreparation.kt` | `TabLineFoldingTest.kt`, `SymbolIconTest.kt`, `RootPreparationTest.kt` |
| Find why two children are paired, or reported as missing or extra            | `engine/pairing/ChildAlignmentStrategy.kt`, `engine/pairing/SequentialChildAligner.kt`, `engine/pairing/UnorderedChildAligner.kt`, `engine/pairing/OptionalSiblingFit.kt`, `engine/pairing/DesignSectionGrouping.kt`, `engine/pairing/DesignGroupMatching.kt`, `engine/pairing/SameSizePairing.kt`, `engine/pairing/FreeGroupOpening.kt`, `engine/preparation/SiblingGroupOpening.kt`                                                                                                                               | `ChildAlignmentStrategyTest.kt`, `OptionalNeighbourPairingTest.kt`, `StructuralContainerPairingTest.kt`, `DesignSectionGroupingTest.kt`, `DesignGroupMatchingTest.kt`, `SameSizePairingTest.kt`, `FreeLayerPairingTest.kt`, `SiblingGroupOpeningTest.kt`                                                                                    |
| Follow how the content of a screen and the buttons and overlays on top of it are paired | `engine/pairing/ScaffoldContentAlignment.kt`, `engine/pairing/ScaffoldBodyPairing.kt`, `engine/pairing/HoistedOverlays.kt`, `engine/pairing/OverlayPairing.kt`, `engine/pairing/OpenModalPairing.kt`, `engine/folding/OverlayScrim.kt` | `ScaffoldContentAlignmentTest.kt`, `ScaffoldBodyPairingTest.kt`, `HoistedOverlaysTest.kt`, `OpenModalPairingTest.kt`, `SoleContentPairingTest.kt` |
| Investigate similarity scores and match evidence                             | `engine/scoring/NodeSimilarityScorer.kt`, `engine/scoring/SiblingComparison.kt`, `engine/scoring/SubtreeEvidence.kt`                                                                                                                                            | `NodeSimilarityScorerTest.kt`, `SiblingComparisonTest.kt`                                                                                               |
| Follow how an `if`/`when` branch is chosen, or how a loop is matched         | `engine/scoring/ChoiceBranchSelector.kt`, `engine/pairing/SoleContentBranchChooser.kt`, `engine/pairing/HiddenContentPairing.kt`, `engine/pairing/RepeatNodeMatcher.kt`, `engine/pairing/RepeatListPairing.kt` | `ChoiceBranchSelectorTest.kt`, `SoleContentBranchChooserTest.kt`, `HiddenContentPairingTest.kt`, `RepeatNodeMatcherTest.kt`, `RepeatListPairingTest.kt` |
| Change what a rule knows about the parent, or a tolerance                    | `engine/ChildContext.kt`, `shared/ValidationContext.kt`                                                                                                                                                                                                         | `ValidationContextAndCollectorTest.kt`                                                                                                                  |
| Change how width and height are compared, or accept a size difference        | `rules/AxisSizeComparison.kt`, `rules/SizingConstraintRule.kt`, `rules/SelfAlignment.kt`                                                                                                                                                                        | `AxisSizeComparisonTest.kt`, `SizingConstraintRuleTest.kt`, `SelfAlignmentTest.kt`                                                                      |
| Change how direction, alignment and child count are compared                 | `rules/TopologyRule.kt`                                                                                                                                                                                                                                         | `TopologyRuleTest.kt`                                                                                                                                   |
| Change how gaps and padding are compared                                     | `rules/SpacingToleranceRule.kt`                                                                                                                                                                                                                                 | `SpacingToleranceRuleTest.kt`                                                                                                                           |
| Change how colours, text styles, corners and borders are compared            | `rules/StyleTokenRule.kt`                                                                                                                                                                                                                                       | `StyleTokenRuleTest.kt`, `TextConformanceTest.kt`                                                                                                       |
| Change the terminal or JSON report                                           | `report/TerminalConsoleReporter.kt`, `report/JsonAgentReporter.kt`                                                                                                                                                                                              | `TerminalConsoleReporterTest.kt`, `JsonAgentReporterTest.kt`                                                                                            |

### Shared IR

Source root [core-ir/src/main/kotlin/alanna/core/ir](core-ir/src/main/kotlin/alanna/core/ir).

| Task                                                                                      | Start in                                                                                                            | Relevant tests                                                                                    |
|-------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------|
| Find the shared node types, container roles, value states, or layout and style properties | `LayoutNode.kt`, `IrValue.kt`, `Geometry.kt`, `Style.kt`, `LayoutAxis.kt`                                           |                                                                                                   |
| Investigate spacer desugaring, box flattening, or subpixel rounding                       | `transform/SpacerDesugaringPass.kt`, `transform/RedundantBoxFlatteningPass.kt`, `transform/SubpixelRoundingPass.kt` | `SpacerDesugaringPassTest.kt`, `RedundantBoxFlatteningPassTest.kt`, `SubpixelRoundingPassTest.kt` |
| Change how an IR tree or its source locations appear in text output                       | `dump/AsciiTreePrinter.kt`, `dump/SourceLocationFormatter.kt`                                                       | `AsciiTreePrinterTest.kt`, `SourceLocationFormatterTest.kt`                                       |

## Shared building blocks

Use these before writing a new helper. Each answers a question that several files ask.

| Question                                                                | Use                                                                    | File                                                  |
|-------------------------------------------------------------------------|------------------------------------------------------------------------|-------------------------------------------------------|
| Is a value known, or what is used when it is not set?                   | `knownValue`, `orElse`, `map`, `knownOrUnknown`                        | `core-ir` `IrValue.kt`                                |
| How is the same logic written for width and height?                     | `LayoutAxis` (`sizingOf`, `minBoundOf`, `lengthOf`, `isPrimaryIn`)     | `core-ir` `LayoutAxis.kt`                             |
| What is the fixed size, and does the node fill all the space?           | `fixedDpOrNull`, `isFullFill`                                          | `core-ir` `Geometry.kt`                               |
| What is the padding on one edge, or on both layers together?            | `PaddingValues.plainDp`, `effectiveDp`, `knownOrZero`, `mergeWith`     | `core-ir` `Geometry.kt`                               |
| How are the constraints of two layers merged?                           | `SizingConstraints.orElse`                                             | `core-ir` `Geometry.kt`                               |
| Does a node draw anything of its own?                                   | `StyleProperties.isUnset`                                              | `core-ir` `Style.kt`                                  |
| Is a node a spacer, or does it have a weight?                           | `isSpacer`, `hasPositiveWeight`                                        | `core-ir` `LayoutNode.kt`                             |
| Which value does a name in Kotlin code have?                            | `PsiExpressionUtils.resolveValue`, `findValue`                         | `compose` `PsiExpressionUtils.kt`                     |
| Does a property always have the value it is declared with?              | `PsiExpressionUtils.hasFixedValue`                                     | `compose` `PsiExpressionUtils.kt`                     |
| Is a colour changed with `.copy(alpha = ...)`, and to what?             | `ColorCopy.parse`, `applyAlpha`                                        | `compose` `ColorCopy.kt`                              |
| What are the shape, border, colours, padding or children of a call?     | `HandlerExtractionUtils`                                               | `compose` `HandlerExtractionUtils.kt`                 |
| What does a composable lambda passed to a call draw?                    | `LambdaSlot.evaluate`                                                  | `compose` `TransformContext.kt`                       |
| Does a Figma layer draw an image?                                       | `hasVisibleImage`                                                      | `figma` `FigmaValues.kt`                              |
| Is a number or box from Figma or Penpot valid, or is a leaf tint split? | `DesignValues` (`mapNonNegative`, `validBounds`, `extractLeafTintAndStyle`) | `design-common` `DesignValues.kt`                 |
| How does atomic design JSON caching or OS TLS trust work?               | `DiskDesignCache`, `DesignCachePathResolver`, `SystemTrustManager`     | `design-common` `DiskDesignCache.kt`, `SystemTrustManager.kt` |
| Do two values differ, or can they not be compared?                      | `compareIrValue`, `ValidationContext.compareOrNote`, `noteNotCompared` | `diff` `IrValueComparison.kt`, `ValidationContext.kt` |
| Is a difference large enough to report, or only rounding in the design? | `ValidationContext.isWithinTolerance`, `isWithinDesignRounding`        | `diff` `ValidationContext.kt`                         |
| How is an "expected X, found Y" finding built?                          | `valueMismatch`, `findDpMismatch`                                      | `diff` `RuleComparisonUtils.kt`                       |
| Which id does a finding have?                                           | `RuleIds`                                                              | `diff` `RuleIds.kt`                                   |
| Which Compose children are visible, can a child be hidden, and is a container a plain box?     | `filterVisualComposeNodes`, `mayBeHidden`, `isPlainLayout`, `isPlainStack`            | `diff` `VisualNodes.kt`                               |
| Is a node a divider, or a wrapper around one icon or one child?                      | `isDividerNode`, `isPureDividerWrapper`, `reachesSingleIconLeaf`, `soleContentOf`       | `diff` `WrapperNodes.kt`                              |
| How are two candidates folded before they are scored?                   | `prepareCandidatePair`                                                 | `diff` `WrapperFolding.kt`                            |
| Do two layer names mean the same?                                       | `hasMatchingLabel`                                                     | `diff` `NodeLabels.kt`                                |

For a manual run, see the [README](README.md). Real-world Compose test inputs are in `compose/src/test/resources/realworld/`, and the end-to-end golden project with its Figma design is in `cli/src/test/resources/golden/planning/`. Larger third-party Figma files are kept outside the repository in a Git-ignored `figma_json_examples/` folder and are only used by an optional benchmark case.

To copy a built CLI into another repository (for example a user-test project), use `distribution/vendor.sh`. It places `tools/alanna/`, the Java-finding launchers `alanna` and `alanna.bat`, and agent instructions (`AGENTS.md`) in that repository. `.github/workflows/launcher-macos.yml` checks the launcher on macOS.

## Background

Alanna was built as the design artefact of a bachelor thesis in IT architecture. Identifiers such as `FR-07`, `NFR-01` and `ADR-02` in code comments refer to the [thesis requirements and architecture decisions](docs/requirements.md).
