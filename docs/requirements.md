# Requirements and architecture decisions

These are the requirements and architecture decisions from the bachelor thesis for which Alanna was built.

## Functional requirements

| ID | Title | Requirement | Priority |
| --- | --- | --- | --- |
| FR-01 | Static Compose syntax analysis | Parse Kotlin Compose source before compilation and identify `Column`, `Row`, `Box`, `Text`, and `Spacer` without a Gradle build, emulator, or preview. | Must Have |
| FR-02 | Modifier and value extraction | Extract layout modifiers for padding, sizing, fill, weight, and background, evaluating direct literals and simple single-level constants such as `Spacing.medium`. | Must Have |
| FR-03 | Figma Auto Layout ingestion | Extract layout direction, item spacing, edge padding, RGBA colors, and text sizes from Figma REST API nodes. | Must Have |
| FR-04 | Offline Figma caching | Cache Figma JSON nodes on disk for repeated offline validation and provide a flag to fetch fresh data explicitly. | Must Have |
| FR-05 | Figma target selection | Accept a Figma browser URL, `--node-id` and `--file` arguments, or a local `figma.config.json` without modifying source code. | Must Have |
| FR-06 | Shared layout representation | Convert both the Figma Auto Layout tree and the Compose syntax tree into a shared, source-independent intermediate representation (IR). | Must Have |
| FR-07 | Sizing and constraints | Compare Figma `FILL`, `HUG`, and `FIXED` sizing with the corresponding Compose modifiers and warn about hard-coded offsets. | Must Have |
| FR-08 | Spacing and padding tolerance | Compare padding and item spacing with a configurable tolerance of 0.9 dp by default, so subpixel rounding below 1 dp matches and a difference of 1 dp is reported. | Must Have |
| FR-09 | Raw style validation | Compare Compose background colors, text colors, and font sizes with the raw values on Figma nodes. | Must Have |
| FR-10 | Terminal diagnostics | Report the expected Figma value and the actual Compose value in compiler-style diagnostics with source locations that can be opened from the Android Studio terminal. | Must Have |
| FR-11 | Machine-readable diagnostics | Provide a `--json` flag that emits structured diagnostics for coding agents to parse and use when correcting layout differences. | Must Have |
| FR-12 | Multi-file syntax tree inlining | Find local composables across feature files and imports and insert their syntax trees into the combined layout tree without full compiler symbol resolution. | Should Have |
| FR-13 | AI-generated code smells | Detect redundant wrapper containers in AI-generated code and fixed `dp` text sizes used in place of scalable `sp` values. | Should Have |
| FR-14 | On-save validation | Provide a `--watch` mode that watches source files and runs validation when they are saved. | Should Have |
| FR-15 | Semantic design token mapping | Use a local `tokens.json` file to map Figma variable or style names to Compose color and typography tokens. | Should Have |
| FR-16 | Static overflow checks | Evaluate the IR at two or three standard screen widths to warn about horizontal overflow without rendering, with a possible height check for missing scrolling. | Could Have |
| FR-17 | SARIF export | Provide `--format sarif` to export diagnostics in SARIF v2.1.0 for compatible IDE viewers and GitHub Code Scanning. | Could Have |
| FR-18 | Pipeline profiling | Provide a `--profile` flag that reports per-stage timings in milliseconds for parsing, cache ingestion, IR transformations, comparison, and reporting. | Could Have |
| FR-19 | IR inspection | Provide a `--dump-ir` flag that outputs raw and normalized Compose and Figma layout trees as structured text or JSON. | Could Have |
| FR-20 | Simple linear gradients | Compare two-stop horizontal and vertical Compose background gradients with Figma `GRADIENT_LINEAR` fills using a ±20° angle tolerance. | Could Have |

## Non-functional requirements

| ID | Title | Requirement |
| --- | --- | --- |
| NFR-01 | Cached execution time | With the Figma design cached locally, complete parsing, IR conversion, comparison, and diagnostic output in under 300 ms for source files up to 500 lines. |
| NFR-02 | Cold Figma-cache API overhead | On a first fetch (cold Figma disk cache in a running/warmed JVM, not cold JVM startup), complete local ingestion, JSON parsing, disk caching, and validation in under 400 ms of local CPU time, excluding external network transport. |
| NFR-03 | Actionable diagnostics | Include the expected value, actual value, and exact source line for every reported layout difference. |
| NFR-04 | Developer context | Let developers trigger and inspect validation from their primary development window through the Android Studio terminal or through agent automation. |
| NFR-05 | Build isolation | Run as an external tool with no Gradle configuration changes, no added APK bytes, and no delay to existing CI/CD builds. |
| NFR-06 | Deterministic output | Produce identical comparison output across 100 consecutive runs with the same Compose source and Figma node input. |
| NFR-07 | False-positive control | Use configurable tolerances (0.9 dp by default) and achieve at least 95% precision on standardized Auto Layout designs. |

NFR-01 and NFR-02 measure Alanna's own work in a running process, for example in `--watch` mode or after a warm-up run in the same JVM. Starting a new JVM, with class loading and JIT warm-up, is not covered. A run in a new process is reported separately as a start-up cost (local total and wall time), without an NFR budget.

## Architecture decisions

| ID | Title | Decision | Main reason |
| --- | --- | --- | --- |
| ADR-01 | Static syntax analysis | Compare Compose syntax trees with Figma Auto Layout geometry before compilation, without rendering screenshots. | Structural analysis avoids build and rendering latency and can point to the source of a difference. |
| ADR-02 | Standalone CLI with two output modes | Provide compiler-style terminal diagnostics, structured JSON for agents, and debounced on-save validation. Define a reporter interface so formats such as SARIF can be added. | Developers and agents can run validation from their existing workflow without integrating with the Android build. |
| ADR-03 | User-scoped offline Figma cache | Cache Figma JSON in the user's operating-system cache directory, refresh it explicitly, and report when cached data is older than 24 hours. Support cache cleanup and a mode that keeps the design data in memory only. | Reusing local snapshots reduces network latency and rate-limit pressure, supports repeatable offline runs, and keeps cached data outside the project. |
| ADR-04 | Kotlin PSI, Clikt, and kotlinx.serialization | Use Kotlin on JVM 17 or 21, Kotlin compiler PSI to parse source syntax, Clikt for the CLI, and kotlinx.serialization for JSON. | These tools support Compose syntax and the Android development environment with low local processing overhead. |
| ADR-05 | Shared layout representation | Convert Figma JSON and Compose syntax into a neutral layout IR that carries geometry, raw styles, and token references. Normalize Compose constructs such as spacers and redundant wrappers before comparison. | A shared representation keeps validation independent of the source formats and reduces false positives from equivalent layouts expressed differently. |
