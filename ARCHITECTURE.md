# Alanna CLI architecture

Alanna extracts layout information from Jetpack Compose source and Figma designs into a shared intermediate representation (IR). The Compose path reads Kotlin syntax through PSI and can extract a layout without building the target Android project.

## Modules and data flow

| Module                | Responsibility                                                                | Main entry points                                                               |
|-----------------------|-------------------------------------------------------------------------------|---------------------------------------------------------------------------------|
| `:cli` (cli/)         | Parses command-line arguments, coordinates extraction and writes IR output.   | `Main.kt`, `CheckCommand.kt`, `ValidationPipelineOrchestrator.kt`               |
| `:compose` (compose/) | Parses Kotlin, locates the target composable and maps its layout to IR.       | `KotlinFileParser.kt`, `TargetComposableResolver.kt`, `ComposeIrTransformer.kt` |
| `:figma` (figma/)     | Loads Figma node data and converts the selected design to IR.                 | `FigmaTargetParser.kt`, `FigmaIngestionService.kt`, `FigmaIrTransformer.kt`     |
| `:core-ir` (core-ir/) | Defines the shared layout model and provides normalization and tree printing. | `LayoutNode.kt`, `IrValue.kt`, `transform/`, `AsciiTreePrinter.kt`              |

`:cli` depends on all three other modules. Both input modules depend on `:core-ir`, which has no dependency on either input module. The shared boundary between the two paths is `LayoutNode`.

- **Compose** — `KotlinFileParser` parses the source, `TargetComposableResolver` selects the composable and `ComposeIrTransformer` builds the layout tree. The orchestrator applies spacer desugaring and redundant-box flattening.
- **Figma** — `FigmaIngestionService` loads the requested design. `FigmaIrTransformer` builds the layout tree and the orchestrator applies redundant-box flattening.

`ValidationPipelineOrchestrator` runs the requested path or both paths. When both are requested, Compose runs first and a Compose failure ends the run before Figma ingestion. The pipeline returns the normalized trees in `PipelineResult.Success`.

## Where to start by task

Source paths below start at the linked package directory. Each module's tests live under `src/test/kotlin`.

### CLI and orchestration

Source root [cli/src/main/kotlin/alanna/cli](cli/src/main/kotlin/alanna/cli).

| Task                                                            | Start in                                                             | Relevant tests                          |
|-----------------------------------------------------------------|----------------------------------------------------------------------|-----------------------------------------|
| Change a flag, argument, or CLI output format of `alanna check` | `CheckCommand.kt`                                                    | `CheckCommandTest.kt`                   |
| Change `alanna fetch`                                           | `FetchCommand.kt`                                                    | `FetchCommandTest.kt`                   |
| Change `alanna cache clear` or `alanna version`                 | `CacheCommand.kt`, `VersionCommand.kt`                               | `CacheCommandTest.kt`, `VersionCommandTest.kt` |
| Add a command or change the root command                        | `AlannaCommand.kt`                                                   | `AlannaCommandTest.kt`                  |
| Change an option or behaviour that all commands share           | `AlannaSubcommand.kt`, `FigmaOptions.kt`                             | the test of each command                |
| Trace which extraction steps run and how failures propagate     | `orchestrator/ValidationPipelineOrchestrator.kt`                     | `ValidationPipelineOrchestratorTest.kt` |
| Find the inputs and results passed across the pipeline boundary | `orchestrator/ValidationConfig.kt`, `orchestrator/PipelineResult.kt` | `ValidationPipelineOrchestratorTest.kt` |

### Compose extraction

Source root [compose/src/main/kotlin/alanna/compose](compose/src/main/kotlin/alanna/compose).

| Task                                                                                     | Start in                                                                         | Relevant tests                                               |
|------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------|--------------------------------------------------------------|
| Parse a Kotlin file or select the target composable                                      | `psi/KotlinFileParser.kt`, `psi/TargetComposableResolver.kt`                     | `KotlinFileParserTest.kt`, `TargetComposableResolverTest.kt` |
| Find the project's theme files                                                           | `parser/ThemeFinder.kt`                                                          | `ThemeFinderTest.kt`                                         |
| Extract colors and shapes from theme declarations                                        | `parser/ComposeThemeParser.kt`                                                   | `ComposeThemeParserTest.kt`                                  |
| Interpret modifier chains such as `Modifier.weight(2f)`, or read a value such as `16.dp` | `parser/ComposeModifierParser.kt`, `parser/ComposeValueParser.kt`                | `ComposeModifierParserTest.kt`, `ComposeValueParserTest.kt`  |
| Find which modifier chain a call uses, or why part of it cannot be read                  | `parser/ModifierExpressionFinder.kt`                                             | `ComposeModifierParserTest.kt`                               |
| Read a colour such as `Color(0xFF6750A4)` or `MaterialTheme.colorScheme.primary`         | `parser/ComposeColorParser.kt`                                                   | `ComposeColorParserTest.kt`                                  |
| Trace how a composable becomes an IR node                                                | `parser/ComposeIrTransformer.kt`, `parser/handlers/ComposableHandlerRegistry.kt` | `ComposeIrTransformerTest.kt`                                |
| Follow how a project composable is inlined, or how theme tokens and loops are folded     | `parser/ComposableArgumentBinder.kt`, `parser/ThemeTokenFolding.kt`, `parser/RepeatNodeFactory.kt` | `ComposeIrTransformerTest.kt`                                |
| Follow how call-site modifiers such as `Modifier.padding(8.dp)` are applied to emitted nodes | `parser/CallSiteModifierApplier.kt`                                              | `ComposeIrTransformerTest.kt`                                |
| Trace how children are extracted or how lazy items are represented                       | `parser/handlers/ChildExtractionUtils.kt`, `parser/handlers/LazyListHandler.kt`  | `ComposeIrTransformerTest.kt`                                |
| Follow text and typography extraction                                                    | `parser/handlers/TextHandler.kt`, `parser/ComposeTypographyParser.kt`            | `ComposeIrTransformerTest.kt`                                |
| Find the project's Material 3 version, or change a Material 3 default value             | `parser/Material3VersionResolver.kt`, `parser/Material3Defaults.kt`              | `Material3VersionResolverTest.kt`, `Material3VersionTest.kt` |

### Figma ingestion and mapping

Source root [figma/src/main/kotlin/alanna/figma](figma/src/main/kotlin/alanna/figma).

| Task                                                         | Start in                                                                             | Relevant tests                                                  |
|--------------------------------------------------------------|--------------------------------------------------------------------------------------|-----------------------------------------------------------------|
| Interpret a Figma URL or local JSON target                   | `target/FigmaTargetParser.kt`                                                        | `FigmaTargetParserTest.kt`                                      |
| Trace where Figma JSON comes from or how it is decoded       | `api/FigmaIngestionService.kt`, `api/FigmaRestClient.kt`, `model/FigmaJsonParser.kt` | `FigmaIngestionServiceTest.kt`                                  |
| Find the cache directory or investigate disk cache behavior  | `cache/FigmaCachePathResolver.kt`, `cache/DiskFigmaCache.kt`                         | `DiskFigmaCacheTest.kt`                                         |
| Investigate how Auto Layout, sizing, and alignment map to IR | `transform/FigmaIrTransformer.kt`, `transform/FigmaConstraintNormalizer.kt`          | `FigmaIrTransformerTest.kt`, `FigmaConstraintNormalizerTest.kt` |
| Investigate how fills, strokes, text and vector layers map to IR | `transform/FigmaStyleMapper.kt`, `transform/FigmaVectorMapper.kt`                    | `FigmaIrTransformerTest.kt`                                     |
| Find the section, bounds and shadow hints used for matching  | `transform/FigmaDesignHintsCollector.kt`                                             | `FigmaDesignHintsCollectorTest.kt`                              |

### Shared IR

Source root [core-ir/src/main/kotlin/alanna/core/ir](core-ir/src/main/kotlin/alanna/core/ir).

| Task                                                                     | Start in                                                                                                            | Relevant tests                                                                                    |
|--------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------|
| Find the shared node types, container roles, value states, or layout and style properties | `LayoutNode.kt`, `IrValue.kt`, `Geometry.kt`, `Style.kt`                                                            |                                                                                                   |
| Investigate spacer desugaring, box flattening, or subpixel rounding      | `transform/SpacerDesugaringPass.kt`, `transform/RedundantBoxFlatteningPass.kt`, `transform/SubpixelRoundingPass.kt` | `SpacerDesugaringPassTest.kt`, `RedundantBoxFlatteningPassTest.kt`, `SubpixelRoundingPassTest.kt` |
| Change how an IR tree or its source locations appear in text output      | `dump/AsciiTreePrinter.kt`, `dump/SourceLocationFormatter.kt`                                                       | `AsciiTreePrinterTest.kt`, `SourceLocationFormatterTest.kt`                                       |

For a manual run, see the [README](README.md). Real-world Compose test inputs are in `compose/src/test/resources/realworld/`, and the end-to-end golden project with its Figma design is in `cli/src/test/resources/golden/planning/`. Larger third-party Figma files are kept outside the repository in a Git-ignored `figma_json_examples/` folder and are only used by an optional benchmark case.

To copy a built CLI into another repository (for example a user-test project), use `distribution/vendor.sh`. It places `tools/alanna/`, the Java-finding launchers `alanna` and `alanna.bat`, and agent instructions (`AGENTS.md`) in that repository. `.github/workflows/launcher-macos.yml` checks the launcher on macOS.

## Background

Alanna was built as the design artefact of a bachelor thesis in IT architecture. Identifiers such as `FR-07`, `NFR-01` and `ADR-02` in code comments refer to the [thesis requirements and architecture decisions](docs/requirements.md).
