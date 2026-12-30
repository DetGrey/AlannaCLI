package alanna.cli.profiler

import alanna.cli.orchestrator.IngestionOptions
import alanna.cli.orchestrator.ValidateRequest
import alanna.cli.orchestrator.ValidationPipelineOrchestrator
import alanna.cli.orchestrator.ValidationResult
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.design.DesignIngestionSource
import alanna.diff.report.TerminalConsoleReporter
import alanna.figma.api.FigmaIngestionService
import alanna.figma.api.FigmaRestClient
import alanna.figma.cache.DiskFigmaCache
import alanna.figma.target.FigmaTarget
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * Latency benchmark suite verifying NFR-01 (< 300 ms cached execution for up to 500-line Kotlin
 * files) and NFR-02 (< 400 ms local CPU/I/O overhead during cold Figma-cache API ingestion in a
 * warmed JVM, excluding external network transport time) using multi-file Jetpack Compose feature
 * code and real Figma REST API payloads (FR-18).
 *
 * The LifeTogether screens are bundled as test resources, so the suite runs from any clone. The
 * largest community screen is only available locally in the Git-ignored `figma_json_examples/screens/`
 * folder; its stress case is skipped when that file is missing.
 *
 * Excluded from standard `./gradlew test` runs; execute explicitly via `./gradlew :cli:benchmarkTest`.
 */
@Tag("benchmark")
@ExtendWith(PsiTestExtension::class)
class PipelineLatencyBenchmarkTest(private val psi: PsiTestEnvironment) {

    private data class ProfiledRun(
        val profile: PipelineProfile,
        val diagnosticCount: Int
    )

    /**
     * Verifies NFR-01: full cached validation plus terminal formatting against the real LifeTogether
     * Planning Figma screen (~108 KB) and a ~500-line multi-file Compose feature completes under
     * 300 ms (median over 5 warm iterations).
     */
    @Test
    fun `cached full validation of 500-line multi-file screen against real Figma payload stays under 300 ms`(
        @TempDir tempDir: Path
    ) {
        val projectDir = tempDir.resolve("feature-cached")
        val composeFile = writeRealisticFeatureProject(projectDir)
        val figmaJson = loadFigmaScreen(PRIMARY_SCREEN)
        val figmaSizeKb = figmaJson.toByteArray(StandardCharsets.UTF_8).size / 1024.0
        val lineCount = Files.readAllLines(composeFile).size

        val cache = DiskFigmaCache(tempDir.resolve("disk-cache"))
        cache.put(FILE_KEY, PRIMARY_SCREEN.nodeId, figmaJson)

        val mockEngine = MockEngine { error("Network must not be invoked during cached validation") }
        val ingestionService = FigmaIngestionService(
            restClient = FigmaRestClient(HttpClient(mockEngine), defaultToken = "test-token"),
            diskCache = cache
        )
        val orchestrator = ValidationPipelineOrchestrator(
            environmentManager = psi.envManager,
            figmaIngestionService = ingestionService
        )
        val reporter = TerminalConsoleReporter(baseDir = projectDir, ansiEnabled = false)
        val request = ValidateRequest(
            sourcePath = composeFile,
            target = FigmaTarget.Remote(fileKey = FILE_KEY, nodeId = PRIMARY_SCREEN.nodeId),
            options = IngestionOptions(profile = true)
        )

        try {
            // Warm up JVM/HotSpot JIT and Kotlin PSI prior to measured iterations
            repeat(JVM_WARMUP_ITERATIONS) {
                runProfiledValidation(orchestrator, request, reporter)
            }

            val measuredRuns = (1..MEASURED_ITERATIONS).map {
                runProfiledValidation(orchestrator, request, reporter)
            }.sortedBy { it.profile.localTotalNanos }

            val medianRun = measuredRuns[measuredRuns.size / 2]
            val medianProfile = medianRun.profile
            println(
                "=== Cached Run (Median of $MEASURED_ITERATIONS runs, $lineCount lines + 5 feature files, " +
                    String.format(java.util.Locale.ROOT, "%.1f KB", figmaSizeKb) +
                    " Figma JSON, ${medianRun.diagnosticCount} diagnostics) ==="
            )
            println(ProfileTableFormatter.format(medianProfile))

            assertEquals(DesignIngestionSource.CACHE_HIT, medianProfile.ingestionSource)
            assertEquals(0L, medianProfile.externalNetworkNanos)
            assertTrue(medianRun.diagnosticCount > 0, "Expected real diff diagnostics against $PRIMARY_SCREEN.")
            assertTrue(
                medianProfile.localTotalMillis < 300.0,
                "Expected cached local latency < 300.0 ms, but was ${medianProfile.localTotalMillis} ms."
            )
        } finally {
            ingestionService.close()
        }
    }

    /**
     * Verifies NFR-02: cold Figma-cache remote API ingestion + disk caching + full validation in a
     * warmed JVM keeps local CPU/I/O overhead under 400 ms (median over 5 runs) on the real
     * LifeTogether Planning payload while isolating the simulated 50 ms external network latency.
     */
    @Test
    fun `cold remote API validation of 500-line multi-file screen keeps local overhead under 400 ms excluding network time`(
        @TempDir tempDir: Path
    ) {
        val projectDir = tempDir.resolve("feature-cold")
        val composeFile = writeRealisticFeatureProject(projectDir)
        val figmaJson = loadFigmaScreen(PRIMARY_SCREEN)
        val figmaSizeKb = figmaJson.toByteArray(StandardCharsets.UTF_8).size / 1024.0
        val lineCount = Files.readAllLines(composeFile).size

        val mockEngine = MockEngine {
            delay(SIMULATED_NETWORK_DELAY_MS.milliseconds)
            respond(content = figmaJson, status = HttpStatusCode.OK)
        }
        val sharedRestClient = FigmaRestClient(HttpClient(mockEngine), defaultToken = "test-token")
        val reporter = TerminalConsoleReporter(baseDir = projectDir, ansiEnabled = false)
        val request = ValidateRequest(
            sourcePath = composeFile,
            target = FigmaTarget.Remote(fileKey = FILE_KEY, nodeId = PRIMARY_SCREEN.nodeId),
            options = IngestionOptions(profile = true)
        )

        try {
            // Warm up JVM/HotSpot JIT, Kotlin PSI, and Ktor HttpClient/MockEngine before measuring cold Figma-cache runs
            repeat(JVM_WARMUP_ITERATIONS) { warmupIteration ->
                val warmupService = FigmaIngestionService(
                    restClient = sharedRestClient,
                    diskCache = DiskFigmaCache(tempDir.resolve("warmup-cold-cache-$warmupIteration"))
                )
                val warmupOrchestrator = ValidationPipelineOrchestrator(
                    environmentManager = psi.envManager,
                    figmaIngestionService = warmupService
                )
                runProfiledValidation(warmupOrchestrator, request, reporter)
            }

            val measuredRuns = (1..MEASURED_ITERATIONS).map { iteration ->
                val iterationCache = DiskFigmaCache(tempDir.resolve("cold-cache-$iteration"))
                val iterationService = FigmaIngestionService(
                    restClient = sharedRestClient,
                    diskCache = iterationCache
                )
                val orchestrator = ValidationPipelineOrchestrator(
                    environmentManager = psi.envManager,
                    figmaIngestionService = iterationService
                )
                runProfiledValidation(orchestrator, request, reporter)
            }.sortedBy { it.profile.localTotalNanos }

            val medianRun = measuredRuns[measuredRuns.size / 2]
            val medianProfile = medianRun.profile
            println(
                "=== Cold API Run (Median of $MEASURED_ITERATIONS runs, simulated $SIMULATED_NETWORK_DELAY_MS ms network, " +
                    "$lineCount lines + 5 feature files, " +
                    String.format(java.util.Locale.ROOT, "%.1f KB", figmaSizeKb) +
                    " Figma JSON, ${medianRun.diagnosticCount} diagnostics) ==="
            )
            println(ProfileTableFormatter.format(medianProfile))

            assertEquals(DesignIngestionSource.REMOTE_API, medianProfile.ingestionSource)
            assertTrue(medianRun.diagnosticCount > 0, "Expected real diff diagnostics against $PRIMARY_SCREEN.")
            assertTrue(
                medianProfile.externalNetworkMillis >= 40.0,
                "Expected isolated external network time >= 40.0 ms, but was ${medianProfile.externalNetworkMillis} ms."
            )
            assertTrue(
                medianProfile.localTotalMillis < 400.0,
                "Expected cold local CPU/I/O overhead < 400.0 ms, but was ${medianProfile.localTotalMillis} ms."
            )
        } finally {
            sharedRestClient.close()
        }
    }

    /**
     * Verifies NFR-01 stress cases: cached validation of a ~500-line multi-file Compose feature against
     * large real AutoLayout Figma screens stays under 300 ms (median over 5 warm iterations).
     *
     * @param screen the large Figma screen to validate against; local-only screens are skipped when missing.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("stressScreens")
    fun `cached validation of 500-line multi-file screen against large AutoLayout Figma screen stays under 300 ms`(
        screen: BenchmarkScreen,
        @TempDir tempDir: Path
    ) {
        val projectDir = tempDir.resolve("feature-stress")
        val composeFile = writeRealisticFeatureProject(projectDir)
        val figmaJson = loadFigmaScreen(screen)
        val figmaSizeKb = figmaJson.toByteArray(StandardCharsets.UTF_8).size / 1024.0
        val lineCount = Files.readAllLines(composeFile).size

        val cache = DiskFigmaCache(tempDir.resolve("stress-cache"))
        cache.put(FILE_KEY, screen.nodeId, figmaJson)

        val mockEngine = MockEngine { error("Network must not be invoked during cached stress validation") }
        val ingestionService = FigmaIngestionService(
            restClient = FigmaRestClient(HttpClient(mockEngine), defaultToken = "test-token"),
            diskCache = cache
        )
        val orchestrator = ValidationPipelineOrchestrator(
            environmentManager = psi.envManager,
            figmaIngestionService = ingestionService
        )
        val reporter = TerminalConsoleReporter(baseDir = projectDir, ansiEnabled = false)
        val request = ValidateRequest(
            sourcePath = composeFile,
            target = FigmaTarget.Remote(fileKey = FILE_KEY, nodeId = screen.nodeId),
            options = IngestionOptions(profile = true)
        )

        try {
            runProfiledValidation(orchestrator, request, reporter)

            val measuredRuns = (1..MEASURED_ITERATIONS).map {
                runProfiledValidation(orchestrator, request, reporter)
            }.sortedBy { it.profile.localTotalNanos }

            val medianRun = measuredRuns[measuredRuns.size / 2]
            val medianProfile = medianRun.profile
            println(
                "=== Stress Run (Median of $MEASURED_ITERATIONS runs, $lineCount lines + 5 feature files, " +
                    String.format(java.util.Locale.ROOT, "%.1f KB", figmaSizeKb) +
                    " Figma JSON, ${medianRun.diagnosticCount} diagnostics) ==="
            )
            println(ProfileTableFormatter.format(medianProfile))

            assertEquals(DesignIngestionSource.CACHE_HIT, medianProfile.ingestionSource)
            assertEquals(0L, medianProfile.externalNetworkNanos)
            assertTrue(medianRun.diagnosticCount > 0, "Expected real diff diagnostics against $screen.")
            assertTrue(
                medianProfile.localTotalMillis < 300.0,
                "Expected cached stress latency < 300.0 ms, but was ${medianProfile.localTotalMillis} ms."
            )
        } finally {
            ingestionService.close()
        }
    }

    /**
     * Verifies FR-14 watch-mode latency: when re-validating after editing the primary
     * screen file with `enableInMemoryCache = true`, unmodified feature components, theme files,
     * and the Planning Figma IR stay cached in memory so revalidation finishes under 50 ms.
     */
    @Test
    fun `in-memory watch revalidation of 500-line multi-file screen stays under 50 ms`(
        @TempDir tempDir: Path
    ) {
        val projectDir = tempDir.resolve("feature-watch")
        val composeFile = writeRealisticFeatureProject(projectDir)
        val figmaJson = loadFigmaScreen(PRIMARY_SCREEN)
        val figmaSizeKb = figmaJson.toByteArray(StandardCharsets.UTF_8).size / 1024.0
        val lineCount = Files.readAllLines(composeFile).size

        val cache = DiskFigmaCache(tempDir.resolve("watch-disk-cache"))
        cache.put(FILE_KEY, PRIMARY_SCREEN.nodeId, figmaJson)

        val mockEngine = MockEngine { error("Network must not be invoked during cached watch revalidation") }
        val ingestionService = FigmaIngestionService(
            restClient = FigmaRestClient(HttpClient(mockEngine), defaultToken = "test-token"),
            diskCache = cache
        )
        val orchestrator = ValidationPipelineOrchestrator(
            environmentManager = psi.envManager,
            enableInMemoryCache = true,
            figmaIngestionService = ingestionService
        )
        val reporter = TerminalConsoleReporter(baseDir = projectDir, ansiEnabled = false)
        val request = ValidateRequest(
            sourcePath = composeFile,
            target = FigmaTarget.Remote(fileKey = FILE_KEY, nodeId = PRIMARY_SCREEN.nodeId),
            options = IngestionOptions(profile = true)
        )

        try {
            val baseContent = Files.readString(composeFile)
            // Warm up PsiAstCache, in-memory Figma IR, and HotSpot C2 JIT across steady-state saves.
            for (warmupIteration in 1..WATCH_WARMUP_ITERATIONS) {
                val warmedContent = baseContent.replace(
                    "My Shopping Cart",
                    "My Shopping Cart warmup #$warmupIteration"
                )
                Files.writeString(composeFile, warmedContent)
                runProfiledValidation(orchestrator, request, reporter)
            }

            val measuredRuns = (1..MEASURED_ITERATIONS).map { iteration ->
                // Simulate an on-save edit exclusively in the entry screen file.
                val updatedContent = baseContent.replace(
                    "My Shopping Cart",
                    "My Shopping Cart #$iteration"
                )
                Files.writeString(composeFile, updatedContent)
                runProfiledValidation(orchestrator, request, reporter)
            }.sortedBy { it.profile.localTotalNanos }

            val medianRun = measuredRuns[measuredRuns.size / 2]
            val medianProfile = medianRun.profile
            println(
                "=== Watch Revalidation (Median of $MEASURED_ITERATIONS saves, $lineCount lines + 5 cached feature files, " +
                    String.format(java.util.Locale.ROOT, "%.1f KB", figmaSizeKb) +
                    " in-memory Figma IR, ${medianRun.diagnosticCount} diagnostics) ==="
            )
            println(ProfileTableFormatter.format(medianProfile))

            assertTrue(medianRun.diagnosticCount > 0, "Expected real diff diagnostics in watch revalidation.")
            assertTrue(
                medianProfile.localTotalMillis < 50.0,
                "Expected in-memory watch revalidation < 50.0 ms, but was ${medianProfile.localTotalMillis} ms."
            )
        } finally {
            ingestionService.close()
        }
    }

    private fun runProfiledValidation(
        orchestrator: ValidationPipelineOrchestrator,
        request: ValidateRequest,
        reporter: TerminalConsoleReporter
    ): ProfiledRun {
        val result = orchestrator.validate(request)
        val success = assertIs<ValidationResult.Success>(result)
        val baseProfile = assertNotNull(success.profile)

        val reportStart = System.nanoTime()
        reporter.format(success.diagnostics)
        val reportNanos = (System.nanoTime() - reportStart).coerceAtLeast(0L)
        return ProfiledRun(
            profile = baseProfile.withPhase(PhaseTiming(PipelinePhase.REPORTING, reportNanos)),
            diagnosticCount = success.diagnostics.size
        )
    }

    /**
     * Loads the Figma `/nodes` payload for a benchmark screen.
     *
     * Bundled screens are read from the test classpath. Local-only screens are searched for in the
     * Git-ignored `figma_json_examples/screens/` folder, and the calling test is skipped when the
     * file is not present on this machine.
     *
     * @param screen the benchmark screen to load.
     * @return the raw Figma JSON payload.
     */
    private fun loadFigmaScreen(screen: BenchmarkScreen): String {
        screen.bundledResource?.let { resourcePath ->
            val resource = requireNotNull(javaClass.getResource(resourcePath)) {
                "Missing bundled Figma fixture '$resourcePath'."
            }
            return resource.readText(StandardCharsets.UTF_8)
        }

        val relativeScreenPath = requireNotNull(screen.localScreenPath) {
            "Benchmark screen '$screen' has neither a bundled resource nor a local path."
        }
        val candidates = listOf(
            Path.of("../figma_json_examples/screens/$relativeScreenPath"),
            Path.of("figma_json_examples/screens/$relativeScreenPath"),
            Path.of("AlannaCLI/figma_json_examples/screens/$relativeScreenPath")
        )
        val resolved = candidates.firstOrNull { Files.isRegularFile(it) }
        val checkedPaths = candidates.joinToString { it.toAbsolutePath().normalize().toString() }
        // Local-only community fixtures are not part of the repository, so skip instead of failing.
        assumeTrue(resolved != null) {
            "Skipping '$screen': local Figma fixture '$relativeScreenPath' not found. Checked: $checkedPaths"
        }
        return Files.readString(checkNotNull(resolved), StandardCharsets.UTF_8)
    }

    /**
     * Writes a small multi-file feature project with theme files and a ~500-line entry screen.
     *
     * @return The path of the entry screen file.
     */
    private fun writeRealisticFeatureProject(projectDir: Path): Path {
        Files.createDirectories(projectDir)
        Files.writeString(projectDir.resolve("build.gradle.kts"), "// Benchmark feature project marker\n")

        val sourceRoot = projectDir.resolve("src/main/kotlin/com/example/shop")
        val themeDir = sourceRoot.resolve("ui/theme")
        val componentsDir = sourceRoot.resolve("components")
        Files.createDirectories(themeDir)
        Files.createDirectories(componentsDir)

        Files.writeString(themeDir.resolve("Color.kt"), colorFileContent())
        Files.writeString(themeDir.resolve("Theme.kt"), themeFileContent())
        Files.writeString(componentsDir.resolve("CartItemCard.kt"), cartItemCardContent())
        Files.writeString(componentsDir.resolve("PromoCodeBanner.kt"), promoCodeBannerContent())
        Files.writeString(componentsDir.resolve("OrderSummaryPanel.kt"), orderSummaryPanelContent())

        val screenFile = sourceRoot.resolve("ShoppingBagScreen.kt")
        Files.writeString(screenFile, shoppingBagScreenContent())

        val lineCount = Files.readAllLines(screenFile).size
        assertTrue(
            lineCount in 450..560,
            "Expected ~500-line entry screen in ShoppingBagScreen.kt, got $lineCount lines."
        )
        return screenFile
    }

    private fun colorFileContent(): String = """
        package com.example.shop.ui.theme

        import androidx.compose.ui.graphics.Color

        val ShopBackground = Color(0xFFF6F7FB)
        val ShopSurface = Color(0xFFFFFFFF)
        val ShopPrimary = Color(0xFF37B6E9)
        val ShopOnSurface = Color(0xFF1A1F2B)
        val ShopMuted = Color(0xFF6B7280)
        val ShopBorder = Color(0xFFE5E7EB)
        val ShopAccent = Color(0xFF4B4CED)
    """.trimIndent() + "\n"

    private fun themeFileContent(): String = """
        package com.example.shop.ui.theme

        import androidx.compose.material3.MaterialTheme
        import androidx.compose.material3.darkColorScheme
        import androidx.compose.material3.lightColorScheme
        import androidx.compose.runtime.Composable

        private val LightShopColorScheme = lightColorScheme(
            primary = ShopPrimary,
            secondary = ShopAccent,
            background = ShopBackground,
            surface = ShopSurface,
            onSurface = ShopOnSurface,
            onSurfaceVariant = ShopMuted,
            outline = ShopBorder
        )

        private val DarkShopColorScheme = darkColorScheme(
            primary = ShopPrimary,
            secondary = ShopAccent,
            background = Color(0xFF181C24),
            surface = Color(0xFF222834),
            onSurface = Color(0xFFFFFFFF),
            onSurfaceVariant = ShopMuted,
            outline = ShopBorder
        )

        @Composable
        fun ShopTheme(darkTheme: Boolean = false, content: @Composable () -> Unit) {
            val colors = if (darkTheme) DarkShopColorScheme else LightShopColorScheme
            MaterialTheme(colorScheme = colors, content = content)
        }
    """.trimIndent() + "\n"

    private fun cartItemCardContent(): String = """
        package com.example.shop.components

        import androidx.compose.foundation.background
        import androidx.compose.foundation.border
        import androidx.compose.foundation.layout.Arrangement
        import androidx.compose.foundation.layout.Box
        import androidx.compose.foundation.layout.Column
        import androidx.compose.foundation.layout.Row
        import androidx.compose.foundation.layout.Spacer
        import androidx.compose.foundation.layout.fillMaxWidth
        import androidx.compose.foundation.layout.offset
        import androidx.compose.foundation.layout.padding
        import androidx.compose.foundation.layout.size
        import androidx.compose.foundation.layout.width
        import androidx.compose.foundation.shape.RoundedCornerShape
        import androidx.compose.material3.Icon
        import androidx.compose.material3.MaterialTheme
        import androidx.compose.material3.Text
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.Alignment
        import androidx.compose.ui.Modifier
        import androidx.compose.ui.res.painterResource
        import androidx.compose.ui.text.font.FontWeight
        import androidx.compose.ui.unit.dp
        import androidx.compose.ui.unit.sp

        @Composable
        fun CartItemCard(title: String, priceText: String, quantity: Int) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(16.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outline, shape = RoundedCornerShape(16.dp))
                    .padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .background(MaterialTheme.colorScheme.background, shape = RoundedCornerShape(12.dp))
                        .padding(10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = 1),
                        contentDescription = title,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = title,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = priceText,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.offset(x = 2.dp)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "x" + quantity.toString(),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    """.trimIndent() + "\n"

    private fun promoCodeBannerContent(): String = """
        package com.example.shop.components

        import androidx.compose.foundation.background
        import androidx.compose.foundation.layout.Arrangement
        import androidx.compose.foundation.layout.Row
        import androidx.compose.foundation.layout.fillMaxWidth
        import androidx.compose.foundation.layout.padding
        import androidx.compose.foundation.shape.RoundedCornerShape
        import androidx.compose.material3.Button
        import androidx.compose.material3.MaterialTheme
        import androidx.compose.material3.Text
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.Alignment
        import androidx.compose.ui.Modifier
        import androidx.compose.ui.unit.dp
        import androidx.compose.ui.unit.sp

        @Composable
        fun PromoCodeBanner(codeHint: String) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = codeHint,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Button(onClick = {}) {
                    Text(
                        text = "Apply",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    """.trimIndent() + "\n"

    private fun orderSummaryPanelContent(): String = """
        package com.example.shop.components

        import androidx.compose.foundation.background
        import androidx.compose.foundation.layout.Arrangement
        import androidx.compose.foundation.layout.Column
        import androidx.compose.foundation.layout.Row
        import androidx.compose.foundation.layout.Spacer
        import androidx.compose.foundation.layout.fillMaxWidth
        import androidx.compose.foundation.layout.height
        import androidx.compose.foundation.layout.padding
        import androidx.compose.foundation.shape.RoundedCornerShape
        import androidx.compose.material3.Button
        import androidx.compose.material3.MaterialTheme
        import androidx.compose.material3.Text
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.Alignment
        import androidx.compose.ui.Modifier
        import androidx.compose.ui.text.font.FontWeight
        import androidx.compose.ui.unit.dp
        import androidx.compose.ui.unit.sp

        @Composable
        fun OrderSummaryPanel(hasFreeShipping: Boolean, totalAmount: String) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(16.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Delivery",
                        fontSize = 14.dp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    if (hasFreeShipping) {
                        Text(
                            text = "Free",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else {
                        Text(
                            text = "Standard",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Total",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = totalAmount,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Button(
                    onClick = {},
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Checkout", fontSize = 16.sp)
                }
            }
        }
    """.trimIndent() + "\n"

    /**
     * Builds the source of the ~500-line `ShoppingBagScreen.kt` entry screen used by the benchmark.
     */
    private fun shoppingBagScreenContent(): String = buildString {
        appendLine("package com.example.shop")
        appendLine()
        appendLine("import androidx.compose.foundation.background")
        appendLine("import androidx.compose.foundation.border")
        appendLine("import androidx.compose.foundation.layout.Arrangement")
        appendLine("import androidx.compose.foundation.layout.Box")
        appendLine("import androidx.compose.foundation.layout.Column")
        appendLine("import androidx.compose.foundation.layout.Row")
        appendLine("import androidx.compose.foundation.layout.Spacer")
        appendLine("import androidx.compose.foundation.layout.fillMaxSize")
        appendLine("import androidx.compose.foundation.layout.fillMaxWidth")
        appendLine("import androidx.compose.foundation.layout.height")
        appendLine("import androidx.compose.foundation.layout.padding")
        appendLine("import androidx.compose.foundation.layout.size")
        appendLine("import androidx.compose.foundation.layout.width")
        appendLine("import androidx.compose.foundation.lazy.LazyColumn")
        appendLine("import androidx.compose.foundation.lazy.items")
        appendLine("import androidx.compose.foundation.shape.RoundedCornerShape")
        appendLine("import androidx.compose.material3.Button")
        appendLine("import androidx.compose.material3.Icon")
        appendLine("import androidx.compose.material3.MaterialTheme")
        appendLine("import androidx.compose.material3.Text")
        appendLine("import androidx.compose.runtime.Composable")
        appendLine("import androidx.compose.ui.Alignment")
        appendLine("import androidx.compose.ui.Modifier")
        appendLine("import androidx.compose.ui.res.painterResource")
        appendLine("import androidx.compose.ui.text.font.FontWeight")
        appendLine("import androidx.compose.ui.unit.dp")
        appendLine("import androidx.compose.ui.unit.sp")
        appendLine("import com.example.shop.components.CartItemCard")
        appendLine("import com.example.shop.components.OrderSummaryPanel")
        appendLine("import com.example.shop.components.PromoCodeBanner")
        appendLine("import com.example.shop.ui.theme.*")
        appendLine()
        appendLine("@Composable")
        appendLine("fun ShoppingBagScreen(hasFreeShipping: Boolean = true, promoTier: Int = 1) {")
        appendLine("    Column(")
        appendLine("        modifier = Modifier")
        appendLine("            .fillMaxSize()")
        appendLine("            .background(MaterialTheme.colorScheme.background)")
        appendLine("            .padding(horizontal = 20.dp, vertical = 16.dp),")
        appendLine("        verticalArrangement = Arrangement.spacedBy(14.dp)")
        appendLine("    ) {")
        appendLine("        Row(")
        appendLine("            modifier = Modifier.fillMaxWidth(),")
        appendLine("            horizontalArrangement = Arrangement.spacedBy(12.dp),")
        appendLine("            verticalAlignment = Alignment.CenterVertically")
        appendLine("        ) {")
        appendLine("            Box(")
        appendLine("                modifier = Modifier")
        appendLine("                    .size(40.dp)")
        appendLine("                    .background(MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(10.dp)),")
        appendLine("                contentAlignment = Alignment.Center")
        appendLine("            ) {")
        appendLine("                Icon(")
        appendLine("                    painter = painterResource(id = 2),")
        appendLine("                    contentDescription = \"Back\",")
        appendLine("                    tint = MaterialTheme.colorScheme.onSurface")
        appendLine("                )")
        appendLine("            }")
        appendLine("            Text(")
        appendLine("                text = \"My Shopping Cart\",")
        appendLine("                fontSize = 20.sp,")
        appendLine("                fontWeight = FontWeight.Bold,")
        appendLine("                color = MaterialTheme.colorScheme.onSurface,")
        appendLine("                modifier = Modifier.weight(1f)")
        appendLine("            )")
        appendLine("            when (promoTier) {")
        appendLine("                1 -> Text(\"VIP\", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)")
        appendLine("                else -> Text(\"STD\", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)")
        appendLine("            }")
        appendLine("        }")
        appendLine()
        appendLine("        LazyColumn(")
        appendLine("            modifier = Modifier")
        appendLine("                .fillMaxWidth()")
        appendLine("                .weight(1f),")
        appendLine("            verticalArrangement = Arrangement.spacedBy(12.dp)")
        appendLine("        ) {")
        appendLine("            items(listOf(\"PEUGEOT LR01\", \"PILOT CHROMOLY\", \"SMITH TRADE\")) { itemName ->")
        appendLine("                CartItemCard(title = itemName, priceText = \"USD 1,999.99\", quantity = 1)")
        appendLine("            }")
        appendLine("        }")
        appendLine()
        appendLine("        PromoCodeBanner(codeHint = \"Enter Bike2026\")")
        appendLine()
        appendLine("        // Detailed checkout breakdown & accessory sections")
        for (sectionIndex in 1..DETAIL_SECTION_COUNT) {
            appendLine("        Row(")
            appendLine("            modifier = Modifier")
            appendLine("                .fillMaxWidth()")
            appendLine("                .background(MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(12.dp))")
            appendLine("                .border(1.dp, MaterialTheme.colorScheme.outline, shape = RoundedCornerShape(12.dp))")
            appendLine("                .padding(horizontal = 16.dp, vertical = 12.dp),")
            appendLine("            horizontalArrangement = Arrangement.spacedBy(12.dp),")
            appendLine("            verticalAlignment = Alignment.CenterVertically")
            appendLine("        ) {")
            appendLine("            Icon(")
            appendLine("                painter = painterResource(id = ${sectionIndex + 10}),")
            appendLine("                contentDescription = \"LineItem$sectionIndex\",")
            appendLine("                tint = MaterialTheme.colorScheme.primary")
            appendLine("            )")
            appendLine("            Column(")
            appendLine("                modifier = Modifier.weight(1f),")
            appendLine("                verticalArrangement = Arrangement.spacedBy(4.dp)")
            appendLine("            ) {")
            appendLine("                Text(")
            appendLine("                    text = \"Line detail $sectionIndex\",")
            appendLine("                    fontSize = 15.sp,")
            appendLine("                    fontWeight = FontWeight.Medium,")
            appendLine("                    color = MaterialTheme.colorScheme.onSurface")
            appendLine("                )")
            appendLine("                Text(")
            appendLine("                    text = \"Subtotal specification $sectionIndex\",")
            appendLine("                    fontSize = 13.sp,")
            appendLine("                    color = MaterialTheme.colorScheme.onSurfaceVariant")
            appendLine("                )")
            appendLine("            }")
            appendLine("            Spacer(modifier = Modifier.width(6.dp))")
            appendLine("            Button(onClick = {}) {")
            appendLine("                Text(\"Update $sectionIndex\", fontSize = 13.sp)")
            appendLine("            }")
            appendLine("        }")
        }
        appendLine()
        appendLine("        Spacer(modifier = Modifier.height(8.dp))")
        appendLine("        OrderSummaryPanel(hasFreeShipping = hasFreeShipping, totalAmount = \"USD 6,119.99\")")
        appendLine("    }")
        appendLine("}")
    }

    /**
     * A real Figma screen used as benchmark input.
     *
     * @property label name shown in test output.
     * @property nodeId Figma node id of the screen inside the payload.
     * @property bundledResource classpath path of a fixture stored in the repository, or `null`.
     * @property localScreenPath path below the Git-ignored `figma_json_examples/screens/`, or `null`.
     */
    data class BenchmarkScreen(
        val label: String,
        val nodeId: String,
        val bundledResource: String? = null,
        val localScreenPath: String? = null
    ) {
        /**
         * Returns the label so JUnit shows it as the parameterized test name.
         */
        override fun toString(): String = label
    }

    companion object {
        private const val FILE_KEY: String = "benchKey123"
        private const val DETAIL_SECTION_COUNT: Int = 11
        private const val JVM_WARMUP_ITERATIONS: Int = 5
        private const val MEASURED_ITERATIONS: Int = 5
        private const val WATCH_WARMUP_ITERATIONS: Int = 8
        private const val SIMULATED_NETWORK_DELAY_MS: Long = 50L

        private val PRIMARY_SCREEN = BenchmarkScreen(
            label = "LifeTogether Planning (bundled)",
            nodeId = "1:231",
            bundledResource = "/golden/planning/project/figma_designs/planning.json"
        )

        /**
         * Large screens for the NFR-01 stress case: the bundled LifeTogether Shopping screen (~208 KB)
         * and the local-only community Choose Seats screen (~589 KB).
         *
         * @return the stress-case screens.
         */
        @JvmStatic
        fun stressScreens(): List<BenchmarkScreen> = listOf(
            BenchmarkScreen(
                label = "LifeTogether Shopping (bundled)",
                nodeId = "1:2",
                bundledResource = "/benchmark/lifetogether_shopping_1_2.json"
            ),
            BenchmarkScreen(
                label = "Movies Choose Seats (local only)",
                nodeId = "108:619",
                localScreenPath = "movies/choose_seats_108_619.json"
            )
        )
    }
}
