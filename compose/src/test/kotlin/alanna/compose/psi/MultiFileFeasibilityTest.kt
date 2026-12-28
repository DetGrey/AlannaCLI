package alanna.compose.psi

import alanna.compose.parser.ComposeIrTransformer
import alanna.compose.parser.ExternalComposableResolver
import alanna.compose.parser.theme.ComposeThemeParser
import alanna.compose.parser.theme.ThemeFinder
import alanna.compose.parser.values.PsiExpressionUtils
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Feasibility spike and latency benchmarking test suite for Multi-File AST Inlining (FR-12)
 * and semantic design token discovery (FR-15).
 *
 * Verifies that scanning project imports and intra-package neighbor files without full compiler
 * symbol resolution executes within the budgeted threshold (<= 100 ms) allocated from NFR-01
 * (< 300 ms cached total pipeline).
 *
 * Tagged with [Tag("feasibility")] to be excluded from standard fast unit test runs and
 * executed specifically via `:compose:feasibilityTest` or `--tests "MultiFileFeasibilityTest"`.
 */
@Tag("feasibility")
@ExtendWith(PsiTestExtension::class)
class MultiFileFeasibilityTest {

    companion object {
        private const val WARMUP_ITERATIONS = 20
        private const val MEASUREMENT_ITERATIONS = 50
        private const val MAX_LATENCY_BUDGET_MS = 100.0

        private val IGNORED_IMPORT_PREFIXES = listOf(
            "androidx.",
            "android.",
            "kotlin.",
            "kotlinx.",
            "java.",
            "javax.",
            "com.google."
        )

        /**
         * Resolves project-internal imported files from [ktFile] relative to [projectRoot].
         * Filters out standard libraries and 3rd-party dependencies.
         */
        fun resolveProjectImports(ktFile: KtFile, projectRoot: Path): List<Path> {
            val resolvedPaths = linkedSetOf<Path>()
            for (importDirective in ktFile.importDirectives) {
                val importPath = importDirective.importPath?.pathStr ?: continue
                if (IGNORED_IMPORT_PREFIXES.any { importPath.startsWith(it) }) continue
                if (importPath.endsWith(".*")) continue

                val relativePath = importPath.replace('.', File.separatorChar) + ".kt"
                val candidateLocations = listOf(
                    projectRoot.resolve(relativePath),
                    projectRoot.resolve("app").resolve("src").resolve("main").resolve("java").resolve(relativePath),
                    projectRoot.resolve("app").resolve("src").resolve("main").resolve("kotlin").resolve(relativePath),
                    projectRoot.resolve("src").resolve("main").resolve("java").resolve(relativePath),
                    projectRoot.resolve("src").resolve("main").resolve("kotlin").resolve(relativePath)
                )

                val matchedFile = candidateLocations.firstOrNull { Files.isRegularFile(it) }
                if (matchedFile != null) {
                    resolvedPaths.add(matchedFile)
                }
            }
            return resolvedPaths.toList()
        }

        /**
         * Resolves intra-package sibling Kotlin files in the same directory for composable calls
         * that do not have an explicit import statement.
         */
        fun resolveSiblingComposableFiles(parsedFile: ParsedKotlinFile): List<Path> {
            val parentDir = parsedFile.filePath.parent ?: return emptyList()
            if (!Files.isDirectory(parentDir)) return emptyList()

            val calls = PsiTreeUtil.findChildrenOfType(parsedFile.ktFile, KtCallExpression::class.java)
            val declaredFunctionNames = parsedFile.ktFile.declarations
                .filterIsInstance<KtNamedFunction>()
                .mapNotNull { it.name }
                .toSet()

            val resolvedSiblings = linkedSetOf<Path>()
            for (call in calls) {
                val calleeName = PsiExpressionUtils.extractIdentifierName(call) ?: continue
                if (!calleeName.first().isUpperCase()) continue
                if (calleeName in declaredFunctionNames) continue

                val siblingPath = parentDir.resolve("$calleeName.kt")
                if (Files.isRegularFile(siblingPath) && siblingPath != parsedFile.filePath) {
                    resolvedSiblings.add(siblingPath)
                }
            }
            return resolvedSiblings.toList()
        }

        /**
         * Calculates statistical metrics from raw nanosecond measurements.
         */
        fun calculateStats(measurementsNanos: List<Long>): BenchmarkStats {
            val sortedMs = measurementsNanos.map { it / 1_000_000.0 }.sorted()
            val mean = sortedMs.average()
            val median = if (sortedMs.size % 2 == 1) {
                sortedMs[sortedMs.size / 2]
            } else {
                (sortedMs[sortedMs.size / 2 - 1] + sortedMs[sortedMs.size / 2]) / 2.0
            }
            val p95Index = (sortedMs.size * 0.95).toInt().coerceAtMost(sortedMs.lastIndex)
            val p95 = sortedMs[p95Index]
            val min = sortedMs.first()
            val max = sortedMs.last()
            return BenchmarkStats(
                meanMs = mean,
                medianMs = median,
                p95Ms = p95,
                minMs = min,
                maxMs = max,
                iterations = sortedMs.size
            )
        }
    }

    data class BenchmarkStats(
        val meanMs: Double,
        val medianMs: Double,
        val p95Ms: Double,
        val minMs: Double,
        val maxMs: Double,
        val iterations: Int
    )

    /**
     * Filters third-party library imports and resolves local project imports.
     */
    @Test
    @DisplayName("Unit: Filters third-party library imports and resolves local project imports")
    fun `resolves local project imports and filters third-party dependencies`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val srcDir = tempDir.resolve("src").resolve("main").resolve("java").resolve("com").resolve("example").resolve("ui")
        Files.createDirectories(srcDir)

        val headerCardFile = srcDir.resolve("HeaderCard.kt")
        Files.writeString(
            headerCardFile,
            """
            package com.example.ui
            import androidx.compose.runtime.Composable
            import androidx.compose.material3.Text
            @Composable
            fun HeaderCard() { Text("Header") }
            """.trimIndent()
        )

        val screenFile = srcDir.resolve("MainScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui
            import androidx.compose.material3.Text
            import androidx.compose.foundation.layout.Box
            import kotlin.collections.List
            import java.util.Date
            import com.example.ui.HeaderCard
            import androidx.compose.runtime.Composable
            @Composable
            fun MainScreen() { HeaderCard() }
            """.trimIndent()
        )

        val parsedScreen = psi.parser.parseFile(screenFile)
        val resolved = resolveProjectImports(parsedScreen.ktFile, tempDir)

        assertTrue(resolved.contains(headerCardFile), "Expected HeaderCard.kt to be resolved")
        assertFalse(resolved.any { it.toString().contains("Text") }, "Should not resolve androidx classes to files")
        assertFalse(resolved.any { it.toString().contains("Date") }, "Should not resolve java classes to files")
    }

    /**
     * Resolves intra-package sibling composables without imports.
     */
    @Test
    @DisplayName("Unit: Resolves intra-package sibling composables without imports")
    fun `resolves intra-package sibling composables without explicit import statements`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val packageDir = tempDir.resolve("com").resolve("example").resolve("feature")
        Files.createDirectories(packageDir)

        val siblingFile = packageDir.resolve("FeatureCard.kt")
        Files.writeString(
            siblingFile,
            """
            package com.example.feature
            import androidx.compose.runtime.Composable
            import androidx.compose.material3.Text
            @Composable
            fun FeatureCard() { Text("Feature") }
            """.trimIndent()
        )

        val mainScreenFile = packageDir.resolve("FeatureScreen.kt")
        Files.writeString(
            mainScreenFile,
            """
            package com.example.feature
            import androidx.compose.runtime.Composable
            @Composable
            fun FeatureScreen() {
                FeatureCard()
            }
            """.trimIndent()
        )

        val parsedScreen = psi.parser.parseFile(mainScreenFile)
        val siblings = resolveSiblingComposableFiles(parsedScreen)

        assertTrue(siblings.contains(siblingFile), "Expected sibling FeatureCard.kt to be resolved")
    }

    /**
     * Benchmark 1: Synthetic scaling linearity across 1 to 5 Compose files (~150 lines each).
     */
    @Test
    @DisplayName("Benchmark 1: Synthetic scaling linearity across 1 to 5 Compose files (~150 lines each)")
    fun `benchmark synthetic scaling linearity across 1 to 5 compose files`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val srcDir = tempDir.resolve("src").resolve("main").resolve("java").resolve("com").resolve("example").resolve("benchmark")
        Files.createDirectories(srcDir)

        // Generate 5 synthetic Compose files of ~150 lines each
        val generatedFiles = mutableListOf<Path>()
        for (i in 1..5) {
            val file = srcDir.resolve("BenchmarkComponent$i.kt")
            val content = generateSyntheticComposeFile(i)
            Files.writeString(file, content)
            generatedFiles.add(file)
        }

        println("\n==========================================================================================")
        println(" BENCHMARK 1: Synthetic Multi-File Scaling Linearity (1 to 5 files, ~150 LOC each)")
        println(" Warmup: $WARMUP_ITERATIONS runs | Measurement: $MEASUREMENT_ITERATIONS runs | Budget: <= $MAX_LATENCY_BUDGET_MS ms")
        println("==========================================================================================")
        println(String.format("| %-6s | %-12s | %-12s | %-12s | %-10s | %-10s |", "Files", "Mean (ms)", "P50 (ms)", "P95 (ms)", "Min (ms)", "Max (ms)"))
        println("|--------|--------------|--------------|--------------|------------|------------|")

        for (fileCount in 1..5) {
            val targetFiles = generatedFiles.take(fileCount)

            // Warmup iterations
            repeat(WARMUP_ITERATIONS) {
                for (target in targetFiles) {
                    psi.parser.parseFile(target)
                }
            }

            // Measurement iterations
            val measurements = ArrayList<Long>(MEASUREMENT_ITERATIONS)
            repeat(MEASUREMENT_ITERATIONS) {
                val start = System.nanoTime()
                for (target in targetFiles) {
                    val parsed = psi.parser.parseFile(target)
                    // Syntactically resolve calls to simulate multi-file AST traversal
                    PsiTreeUtil.findChildrenOfType(parsed.ktFile, KtCallExpression::class.java)
                }
                val duration = System.nanoTime() - start
                measurements.add(duration)
            }

            val stats = calculateStats(measurements)
            println(String.format(
                "| %-6d | %10.2f ms | %10.2f ms | %10.2f ms | %8.2f ms | %8.2f ms |",
                fileCount,
                stats.meanMs,
                stats.medianMs,
                stats.p95Ms,
                stats.minMs,
                stats.maxMs
            ))

            // Assert each scale step conforms to the allotted budget
            assertTrue(
                stats.p95Ms <= MAX_LATENCY_BUDGET_MS,
                "Parsing $fileCount files (P95: ${stats.p95Ms} ms) exceeded budget of $MAX_LATENCY_BUDGET_MS ms"
            )
        }
        println("==========================================================================================\n")
    }

    /**
     * Benchmark 2: Theme discovery and token extraction latency across 3 search strategies.
     */
    @Test
    @DisplayName("Benchmark 2: Theme discovery and token extraction latency across 3 search strategies")
    fun `benchmark theme discovery and token extraction across search strategies`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val rootDir = tempDir.resolve("project")
        val themeDir = rootDir.resolve("app").resolve("src").resolve("main").resolve("java").resolve("com").resolve("example").resolve("ui").resolve("theme")
        Files.createDirectories(themeDir)

        val themeFile = themeDir.resolve("Theme.kt")
        Files.writeString(
            themeFile,
            """
            package com.example.ui.theme
            import androidx.compose.material3.lightColorScheme
            import androidx.compose.material3.darkColorScheme
            import androidx.compose.ui.graphics.Color
            val Purple80 = Color(0xFFD0BCFF)
            val PurpleGrey80 = Color(0xFFCCC2DC)
            val LightColors = lightColorScheme(
                primary = Purple80,
                secondary = PurpleGrey80,
                background = Color(0xFFFFFBFE)
            )
            val DarkColors = darkColorScheme(
                primary = Purple80,
                background = Color(0xFF1C1B1F)
            )
            """.trimIndent()
        )

        val featureDir = rootDir.resolve("app").resolve("src").resolve("main").resolve("java").resolve("com").resolve("example").resolve("feature")
        Files.createDirectories(featureDir)

        // Scenario 1: Screen with explicit theme import
        val screenWithImport = featureDir.resolve("ScreenWithImport.kt")
        Files.writeString(
            screenWithImport,
            """
            package com.example.feature
            import com.example.ui.theme.Theme
            import androidx.compose.runtime.Composable
            import androidx.compose.material3.Text
            @Composable
            fun ScreenWithImport() { Text("With Import") }
            """.trimIndent()
        )

        // Scenario 2: Screen without import, but in sibling/ancestor structure
        val screenWithProximity = featureDir.resolve("ScreenWithProximity.kt")
        Files.writeString(
            screenWithProximity,
            """
            package com.example.feature
            import androidx.compose.runtime.Composable
            import androidx.compose.material3.Text
            @Composable
            fun ScreenWithProximity() { Text("Proximity") }
            """.trimIndent()
        )

        val finder = ThemeFinder(psi.parser)
        val themeParser = ComposeThemeParser()

        val parsedWithImport = psi.parser.parseFile(screenWithImport)
        val parsedWithProximity = psi.parser.parseFile(screenWithProximity)

        println("\n==========================================================================================")
        println(" BENCHMARK 2: Theme Discovery (ThemeFinder) + Token Extraction (ComposeThemeParser)")
        println(" Warmup: $WARMUP_ITERATIONS runs | Measurement: $MEASUREMENT_ITERATIONS runs | Budget: <= $MAX_LATENCY_BUDGET_MS ms")
        println("==========================================================================================")
        println(String.format("| %-22s | %-12s | %-12s | %-12s | %-10s | %-10s |", "Strategy", "Mean (ms)", "P50 (ms)", "P95 (ms)", "Min (ms)", "Max (ms)"))
        println("|------------------------|--------------|--------------|--------------|------------|------------|")

        val scenarios = listOf(
            "1. Import-based scan" to parsedWithImport,
            "2. Proximity walk" to parsedWithProximity
        )

        for ((strategyName, targetFile) in scenarios) {
            repeat(WARMUP_ITERATIONS) {
                val files = finder.findThemeFiles(targetFile, rootDir)
                themeParser.parse(files, TEST_MATERIAL3)
            }

            val measurements = ArrayList<Long>(MEASUREMENT_ITERATIONS)
            repeat(MEASUREMENT_ITERATIONS) {
                val start = System.nanoTime()
                val files = finder.findThemeFiles(targetFile, rootDir)
                val tokens = themeParser.parse(files, TEST_MATERIAL3)
                val duration = System.nanoTime() - start
                measurements.add(duration)
                assertTrue(tokens.light.isNotEmpty() || tokens.dark.isNotEmpty())
            }

            val stats = calculateStats(measurements)
            println(String.format(
                "| %-22s | %10.2f ms | %10.2f ms | %10.2f ms | %8.2f ms | %8.2f ms |",
                strategyName,
                stats.meanMs,
                stats.medianMs,
                stats.p95Ms,
                stats.minMs,
                stats.maxMs
            ))
            assertTrue(
                stats.p95Ms <= MAX_LATENCY_BUDGET_MS,
                "Theme discovery for $strategyName (P95: ${stats.p95Ms} ms) exceeded budget"
            )
        }
        println("==========================================================================================\n")
    }

    /**
     * Benchmark 3: Real-World Android Screen Multi-File Inlining (lifetogether & a-bookshelf).
     */
    @Test
    @DisplayName("Benchmark 3: Real-World Android Screen Multi-File Inlining (lifetogether & a-bookshelf)")
    fun `benchmark real-world android screen multi-file inlining and token extraction`(
        psi: PsiTestEnvironment
    ) {
        // Read project root strictly from git-ignored local.properties (or system property / env var).
        // If not configured, falls back to internal fixtures without guessing or auto-searching paths.
        val lifeTogetherRoot = resolveProjectRoot(
            propertyName = "benchmark.lifetogether.path",
            systemProperty = "alanna.benchmark.lifetogether",
            envVar = "ALANNA_BENCHMARK_LIFETOGETHER"
        )
        val aBookshelfRoot = resolveProjectRoot(
            propertyName = "benchmark.abookshelf.path",
            systemProperty = "alanna.benchmark.abookshelf",
            envVar = "ALANNA_BENCHMARK_ABOOKSHELF"
        )

        println("\n==========================================================================================")
        println(" BENCHMARK 3: Real-World Multi-File AST Inlining & Theme Parsing")
        println(" Warmup: $WARMUP_ITERATIONS runs | Measurement: $MEASUREMENT_ITERATIONS runs | Budget: <= $MAX_LATENCY_BUDGET_MS ms")
        println("==========================================================================================")
        println(String.format("| %-25s | %-6s | %-12s | %-12s | %-12s | %-10s | %-10s |", "Target Project / Screen", "Files", "Mean (ms)", "P50 (ms)", "P95 (ms)", "Min (ms)", "Max (ms)"))
        println("|---------------------------|--------|--------------|--------------|--------------|------------|------------|")

        if (lifeTogetherRoot != null && Files.isDirectory(lifeTogetherRoot)) {
            benchmarkRealProjectScreen(
                projectName = "lifetogether (FamilyScreen)",
                screenPath = lifeTogetherRoot.resolve("app/src/main/java/com/example/lifetogether/ui/feature/family/FamilyScreen.kt"),
                projectRoot = lifeTogetherRoot,
                psi = psi
            )
        } else {
            benchmarkFallbackExample(
                exampleName = "lifetogether (lt_family.kt fixture)",
                exampleResource = "/realworld/lt_family.kt",
                psi = psi
            )
        }

        if (aBookshelfRoot != null && Files.isDirectory(aBookshelfRoot)) {
            benchmarkRealProjectScreen(
                projectName = "a-bookshelf (BookDetailScreen)",
                screenPath = aBookshelfRoot.resolve("app/src/main/java/com/detgrey/abookshelf/ui/feature/bookdetail/BookDetailScreen.kt"),
                projectRoot = aBookshelfRoot,
                psi = psi
            )
        } else {
            benchmarkFallbackExample(
                exampleName = "a-bookshelf (ab_bookdetails.kt fixture)",
                exampleResource = "/realworld/ab_bookdetails.kt",
                psi = psi
            )
        }
        println("==========================================================================================\n")
    }

    /**
     * Verifies that production end-to-end parsing, bounded multi-file AST inlining (d <= 2),
     * theme discovery, and canonical IR transformation stay under the 100 ms latency budget (NFR-01).
     */
    @Test
    @DisplayName("Benchmark 4: Production end-to-end Multi-File AST Inlining & IR Transformation (<= 100 ms)")
    fun `benchmark production multi-file inlining and IR transformation stays under 100 ms budget`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val baseDir = tempDir.resolve("app/src/main/java/com/example/benchmark")
        val featureDir = baseDir.resolve("feature")
        Files.createDirectories(featureDir)

        for (i in 1..5) {
            Files.writeString(baseDir.resolve("BenchmarkComponent$i.kt"), generateSyntheticComposeFile(i))
        }

        val composedScreen = featureDir.resolve("ComposedBenchmarkScreen.kt")
        Files.writeString(
            composedScreen,
            """
            package com.example.benchmark.feature

            import androidx.compose.foundation.layout.Column
            import androidx.compose.runtime.Composable
            import com.example.benchmark.BenchmarkComponent1
            import com.example.benchmark.BenchmarkComponent2
            import com.example.benchmark.BenchmarkComponent3
            import com.example.benchmark.BenchmarkComponent4
            import com.example.benchmark.BenchmarkComponent5

            @Composable
            fun ComposedBenchmarkScreen() {
                Column {
                    BenchmarkComponent1()
                    BenchmarkComponent2()
                    BenchmarkComponent3()
                    BenchmarkComponent4()
                    BenchmarkComponent5()
                }
            }
            """.trimIndent()
        )

        val transformer = ComposeIrTransformer(
            themeFinder = ThemeFinder(psi.parser),
            externalComposableResolver = ExternalComposableResolver(psi.parser)
        )

        println("\n==========================================================================================")
        println(" BENCHMARK 4: Production End-to-End Multi-File Parsing + Inlining + IR Transformation")
        println(" Warmup: $WARMUP_ITERATIONS runs | Measurement: $MEASUREMENT_ITERATIONS runs | Budget: <= $MAX_LATENCY_BUDGET_MS ms")
        println("==========================================================================================")
        println(String.format("| %-30s | %-12s | %-12s | %-12s | %-10s | %-10s |", "Scenario", "Mean (ms)", "P50 (ms)", "P95 (ms)", "Min (ms)", "Max (ms)"))
        println("|--------------------------------|--------------|--------------|--------------|------------|------------|")

        benchmarkProductionPipeline("Synthetic 6-file screen", composedScreen, tempDir, psi, transformer)

        val lifeTogetherRoot = resolveProjectRoot(
            propertyName = "benchmark.lifetogether.path",
            systemProperty = "alanna.benchmark.lifetogether",
            envVar = "ALANNA_BENCHMARK_LIFETOGETHER"
        )
        if (lifeTogetherRoot != null && Files.isDirectory(lifeTogetherRoot)) {
            benchmarkProductionPipeline(
                scenarioName = "lifetogether (FamilyScreen)",
                screenPath = lifeTogetherRoot.resolve("app/src/main/java/com/example/lifetogether/ui/feature/family/FamilyScreen.kt"),
                projectRoot = lifeTogetherRoot,
                psi = psi,
                transformer = transformer
            )
        }

        val aBookshelfRoot = resolveProjectRoot(
            propertyName = "benchmark.abookshelf.path",
            systemProperty = "alanna.benchmark.abookshelf",
            envVar = "ALANNA_BENCHMARK_ABOOKSHELF"
        )
        if (aBookshelfRoot != null && Files.isDirectory(aBookshelfRoot)) {
            benchmarkProductionPipeline(
                scenarioName = "a-bookshelf (BookDetail)",
                screenPath = aBookshelfRoot.resolve("app/src/main/java/com/detgrey/abookshelf/ui/feature/bookdetail/BookDetailScreen.kt"),
                projectRoot = aBookshelfRoot,
                psi = psi,
                transformer = transformer
            )
        }
        println("==========================================================================================\n")
    }

    /**
     * Measures the full Compose transform with multi-file inlining for one screen and prints the
     * timing statistics after a warm-up.
     */
    private fun benchmarkProductionPipeline(
        scenarioName: String,
        screenPath: Path,
        projectRoot: Path,
        psi: PsiTestEnvironment,
        transformer: ComposeIrTransformer
    ) {
        assertTrue(Files.isRegularFile(screenPath), "Screen file must exist: $screenPath")

        repeat(WARMUP_ITERATIONS) {
            val parsed = psi.parser.parseFile(screenPath)
            val resolution = psi.resolver.resolve(parsed)
            transformer.transform(parsed, resolution, projectRoot = projectRoot, material3 = TEST_MATERIAL3)
        }

        val measurements = ArrayList<Long>(MEASUREMENT_ITERATIONS)
        repeat(MEASUREMENT_ITERATIONS) {
            val start = System.nanoTime()
            val parsed = psi.parser.parseFile(screenPath)
            val resolution = psi.resolver.resolve(parsed)
            val ir = transformer.transform(parsed, resolution, projectRoot = projectRoot, material3 = TEST_MATERIAL3)
            val duration = System.nanoTime() - start
            measurements.add(duration)
            assertTrue(ir.sourceLocation != null || ir is alanna.core.ir.ContainerNode)
        }

        val stats = calculateStats(measurements)
        println(String.format(
            "| %-30s | %10.2f ms | %10.2f ms | %10.2f ms | %8.2f ms | %8.2f ms |",
            scenarioName,
            stats.meanMs,
            stats.medianMs,
            stats.p95Ms,
            stats.minMs,
            stats.maxMs
        ))
        assertTrue(
            stats.p95Ms <= MAX_LATENCY_BUDGET_MS,
            "Production multi-file inlining for $scenarioName (P95: ${stats.p95Ms} ms) exceeded budget of $MAX_LATENCY_BUDGET_MS ms"
        )
    }

    /**
     * Measures import resolution, sibling lookup and theme parsing for one screen of a real
     * project and prints the timing statistics after a warm-up.
     */
    private fun benchmarkRealProjectScreen(
        projectName: String,
        screenPath: Path,
        projectRoot: Path,
        psi: PsiTestEnvironment
    ) {
        assertTrue(Files.isRegularFile(screenPath), "Screen file must exist: $screenPath")
        val finder = ThemeFinder(psi.parser)
        val themeParser = ComposeThemeParser()

        // 1. Initial resolution to inspect discovered sub-files
        val initialParsed = psi.parser.parseFile(screenPath)
        val projectImports = resolveProjectImports(initialParsed.ktFile, projectRoot)
        val siblingFiles = resolveSiblingComposableFiles(initialParsed)
        val allDiscoveredFiles = (listOf(screenPath) + projectImports + siblingFiles).distinct()

        // Warmup runs
        repeat(WARMUP_ITERATIONS) {
            val parsedScreen = psi.parser.parseFile(screenPath)
            val imports = resolveProjectImports(parsedScreen.ktFile, projectRoot)
            val siblings = resolveSiblingComposableFiles(parsedScreen)
            val subFiles = (imports + siblings).distinct()
            for (subFile in subFiles) {
                psi.parser.parseFile(subFile)
            }
            val themeFiles = finder.findThemeFiles(parsedScreen, projectRoot)
            themeParser.parse(themeFiles, TEST_MATERIAL3)
        }

        // Measurement runs
        val measurements = ArrayList<Long>(MEASUREMENT_ITERATIONS)
        repeat(MEASUREMENT_ITERATIONS) {
            val start = System.nanoTime()
            val parsedScreen = psi.parser.parseFile(screenPath)
            val imports = resolveProjectImports(parsedScreen.ktFile, projectRoot)
            val siblings = resolveSiblingComposableFiles(parsedScreen)
            val subFiles = (imports + siblings).distinct()
            for (subFile in subFiles) {
                psi.parser.parseFile(subFile)
            }
            val themeFiles = finder.findThemeFiles(parsedScreen, projectRoot)
            val tokens = themeParser.parse(themeFiles, TEST_MATERIAL3)
            val duration = System.nanoTime() - start
            measurements.add(duration)
            assertTrue(tokens.light.isNotEmpty() || tokens.dark.isNotEmpty() || themeFiles.isNotEmpty())
        }

        val stats = calculateStats(measurements)
        println(String.format(
            "| %-25s | %-6d | %10.2f ms | %10.2f ms | %10.2f ms | %8.2f ms | %8.2f ms |",
            projectName,
            allDiscoveredFiles.size,
            stats.meanMs,
            stats.medianMs,
            stats.p95Ms,
            stats.minMs,
            stats.maxMs
        ))
        println("  -> Discovered ${allDiscoveredFiles.size} files: " + allDiscoveredFiles.joinToString { it.fileName.toString() })

        assertTrue(
            stats.p95Ms <= MAX_LATENCY_BUDGET_MS,
            "Real project benchmark for $projectName (P95: ${stats.p95Ms} ms) exceeded budget of $MAX_LATENCY_BUDGET_MS ms"
        )
    }

    /**
     * Benchmarks single-file parsing of a bundled real-world screen when the full project is not
     * configured locally.
     *
     * @param exampleName label printed in the benchmark table.
     * @param exampleResource classpath path of the screen, e.g. `/realworld/lt_family.kt`.
     * @param psi shared PSI test environment.
     */
    private fun benchmarkFallbackExample(
        exampleName: String,
        exampleResource: String,
        psi: PsiTestEnvironment
    ) {
        val resource = requireNotNull(javaClass.getResource(exampleResource)) {
            "Fixture must exist on the test classpath: $exampleResource"
        }
        val examplePath = Paths.get(resource.toURI())

        repeat(WARMUP_ITERATIONS) {
            psi.parser.parseFile(examplePath)
        }

        val measurements = ArrayList<Long>(MEASUREMENT_ITERATIONS)
        repeat(MEASUREMENT_ITERATIONS) {
            val start = System.nanoTime()
            psi.parser.parseFile(examplePath)
            val duration = System.nanoTime() - start
            measurements.add(duration)
        }

        val stats = calculateStats(measurements)
        println(String.format(
            "| %-25s | %-6d | %10.2f ms | %10.2f ms | %10.2f ms | %8.2f ms | %8.2f ms |",
            exampleName,
            1,
            stats.meanMs,
            stats.medianMs,
            stats.p95Ms,
            stats.minMs,
            stats.maxMs
        ))
    }

    /**
     * Resolves an external Android project root from git-ignored local.properties, or alternatively
     * from JVM system properties or environment variables.
     *
     * Never performs speculative directory walking or path guessing. If not explicitly specified,
     * returns null to trigger safe fallback to internal fixtures.
     */
    private fun resolveProjectRoot(
        propertyName: String,
        systemProperty: String,
        envVar: String
    ): Path? {
        // 1. Check git-ignored local.properties in project directory tree
        var candidateDir: Path? = Paths.get("").toAbsolutePath()
        while (candidateDir != null) {
            val localProps = candidateDir.resolve("local.properties")
            if (Files.isRegularFile(localProps)) {
                val configured = runCatching {
                    val props = java.util.Properties()
                    Files.newInputStream(localProps).use { props.load(it) }
                    props.getProperty(propertyName) ?: props.getProperty(systemProperty)
                }.getOrNull()

                if (!configured.isNullOrBlank()) {
                    val p = Paths.get(configured)
                    if (Files.isDirectory(p)) return p
                }
            }
            candidateDir = candidateDir.parent
        }

        // 2. Check explicit system property or environment variable
        val prop = System.getProperty(systemProperty)
        if (!prop.isNullOrBlank()) {
            val p = Paths.get(prop)
            if (Files.isDirectory(p)) return p
        }
        val env = System.getenv(envVar)
        if (!env.isNullOrBlank()) {
            val p = Paths.get(env)
            if (Files.isDirectory(p)) return p
        }

        return null
    }

    /**
     * Generates a synthetic Compose file of about 150 lines. [index] makes the names unique.
     */
    private fun generateSyntheticComposeFile(index: Int): String {
        return """
        package com.example.benchmark

        import androidx.compose.foundation.background
        import androidx.compose.foundation.clickable
        import androidx.compose.foundation.layout.Arrangement
        import androidx.compose.foundation.layout.Box
        import androidx.compose.foundation.layout.Column
        import androidx.compose.foundation.layout.Row
        import androidx.compose.foundation.layout.Spacer
        import androidx.compose.foundation.layout.fillMaxSize
        import androidx.compose.foundation.layout.fillMaxWidth
        import androidx.compose.foundation.layout.height
        import androidx.compose.foundation.layout.padding
        import androidx.compose.foundation.layout.size
        import androidx.compose.foundation.layout.width
        import androidx.compose.foundation.shape.RoundedCornerShape
        import androidx.compose.material3.Button
        import androidx.compose.material3.Card
        import androidx.compose.material3.CardDefaults
        import androidx.compose.material3.Icon
        import androidx.compose.material3.IconButton
        import androidx.compose.material3.MaterialTheme
        import androidx.compose.material3.Scaffold
        import androidx.compose.material3.Text
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.Alignment
        import androidx.compose.ui.Modifier
        import androidx.compose.ui.draw.clip
        import androidx.compose.ui.graphics.Color
        import androidx.compose.ui.unit.dp

        @Composable
        fun BenchmarkComponent$index(
            modifier: Modifier = Modifier,
            onAction: () -> Unit = {}
        ) {
            Card(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.Start
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Component Title $index",
                            color = Color(0xFF1E293B),
                            modifier = Modifier.weight(1f)
                        )
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .background(Color(0xFFE2E8F0), RoundedCornerShape(16.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(text = "$index", color = Color.DarkGray)
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = "Detailed descriptive subtitle for synthetic component index $index explaining the layout characteristics.",
                        color = Color.Gray,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .background(Color(0xFFF1F5F9), RoundedCornerShape(8.dp))
                                .padding(8.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Text(text = "Metric A: 120", color = Color(0xFF0F172A))
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .background(Color(0xFFF1F5F9), RoundedCornerShape(8.dp))
                                .padding(8.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Text(text = "Metric B: 450", color = Color(0xFF0F172A))
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = onAction,
                            modifier = Modifier
                                .height(40.dp)
                                .padding(horizontal = 8.dp)
                        ) {
                            Text(text = "Confirm Action $index")
                        }
                    }
                }
            }
        }
        """.trimIndent()
    }
}
