package alanna.compose.parser

import alanna.compose.psi.KotlinSyntaxException
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * Isolated unit tests for [ExternalComposableResolver] and [ExternalComposableLookupSession],
 * verifying syntactic import resolution, sibling discovery, package-directory fallback,
 * object-scoped composables, caching, and safe error fallbacks (FR-12).
 */
@ExtendWith(PsiTestExtension::class)
class ExternalComposableResolverTest {

    /**
     * Verifies that explicit project imports resolve across all standard Android and Kotlin source roots.
     */
    @ParameterizedTest(name = "resolves explicit import under source root '{0}'")
    @ValueSource(
        strings = [
            "",
            "app/src/main/java",
            "app/src/main/kotlin",
            "src/main/java",
            "src/main/kotlin"
        ]
    )
    fun `resolves explicit import across standard project source roots`(
        sourceRootRelative: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val baseRoot = if (sourceRootRelative.isEmpty()) tempDir else tempDir.resolve(sourceRootRelative)
        val componentsDir = baseRoot.resolve("com/example/ui/components")
        val featureDir = baseRoot.resolve("com/example/ui/feature")
        Files.createDirectories(componentsDir)
        Files.createDirectories(featureDir)

        val componentFile = componentsDir.resolve("CoverImage.kt")
        Files.writeString(
            componentFile,
            """
            package com.example.ui.components
            import androidx.compose.runtime.Composable
            import androidx.compose.material3.Text

            @Composable
            fun CoverImage() {
                Text("Cover")
            }
            """.trimIndent()
        )

        val screenFile = featureDir.resolve("DetailScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui.feature
            import androidx.compose.runtime.Composable
            import com.example.ui.components.CoverImage

            @Composable
            fun DetailScreen() {
                CoverImage()
            }
            """.trimIndent()
        )

        val parsedScreen = psi.parser.parseFile(screenFile)
        val session = ExternalComposableResolver(psi.parser).openSession(projectRoot = tempDir)
        val resolved = session.resolve("CoverImage", parsedScreen)

        assertNotNull(resolved)
        assertEquals("CoverImage", resolved.function.name)
        assertEquals(componentFile.toAbsolutePath().normalize(), resolved.parsedFile.filePath)
    }

    /**
     * Verifies that standard library and 3rd-party import prefixes are filtered out in O(1) without resolving files.
     */
    @ParameterizedTest(name = "filters out 3rd-party import '{0}'")
    @ValueSource(
        strings = [
            "androidx.compose.material3.Checkbox",
            "android.widget.TextView",
            "kotlin.collections.List",
            "kotlinx.coroutines.CoroutineScope",
            "java.util.Date",
            "javax.inject.Inject",
            "com.google.accompanist.SystemUiController"
        ]
    )
    fun `filters out standard library and third-party import prefixes`(
        fqImport: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val calleeName = fqImport.substringAfterLast('.')
        val screenFile = tempDir.resolve("Screen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui
            import androidx.compose.runtime.Composable
            import $fqImport

            @Composable
            fun Screen() {
                $calleeName()
            }
            """.trimIndent()
        )
        // Create a decoy sibling with the same name to confirm explicit 3rd-party import short-circuits
        Files.writeString(
            tempDir.resolve("$calleeName.kt"),
            """
            package com.example.ui
            import androidx.compose.runtime.Composable

            @Composable
            fun $calleeName() {}
            """.trimIndent()
        )

        val parsedScreen = psi.parser.parseFile(screenFile)
        val session = ExternalComposableResolver(psi.parser).openSession(projectRoot = tempDir)

        assertNull(session.resolve(calleeName, parsedScreen))
    }

    /**
     * Verifies that aliased imports resolve the underlying composable function name from its declaring file.
     */
    @Test
    fun `resolves aliased project import to original composable declaration`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val uiDir = tempDir.resolve("src/main/kotlin/com/example/ui")
        Files.createDirectories(uiDir)
        Files.writeString(
            uiDir.resolve("HeaderCard.kt"),
            """
            package com.example.ui
            import androidx.compose.runtime.Composable
            import androidx.compose.material3.Text

            @Composable
            fun HeaderCard() {
                Text("Aliased")
            }
            """.trimIndent()
        )
        val screenFile = uiDir.resolve("MainScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui
            import androidx.compose.runtime.Composable
            import com.example.ui.HeaderCard as TopBanner

            @Composable
            fun MainScreen() {
                TopBanner()
            }
            """.trimIndent()
        )

        val parsedScreen = psi.parser.parseFile(screenFile)
        val session = ExternalComposableResolver(psi.parser).openSession(projectRoot = tempDir)
        val resolved = session.resolve("TopBanner", parsedScreen)

        assertNotNull(resolved)
        assertEquals("HeaderCard", resolved.function.name)
    }

    /**
     * Verifies that wildcard imports resolve matching composables from the imported package directory.
     */
    @Test
    fun `resolves composable imported through project wildcard import`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val componentsDir = tempDir.resolve("src/main/kotlin/com/example/components")
        val screenDir = tempDir.resolve("src/main/kotlin/com/example/feature")
        Files.createDirectories(componentsDir)
        Files.createDirectories(screenDir)

        Files.writeString(
            componentsDir.resolve("EyebrowText.kt"),
            """
            package com.example.components
            import androidx.compose.runtime.Composable
            import androidx.compose.material3.Text

            @Composable
            fun EyebrowText() {
                Text("EYEBROW")
            }
            """.trimIndent()
        )
        val screenFile = screenDir.resolve("FeatureScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.feature
            import androidx.compose.runtime.Composable
            import com.example.components.*

            @Composable
            fun FeatureScreen() {
                EyebrowText()
            }
            """.trimIndent()
        )

        val parsedScreen = psi.parser.parseFile(screenFile)
        val session = ExternalComposableResolver(psi.parser).openSession(projectRoot = tempDir)
        val resolved = session.resolve("EyebrowText", parsedScreen)

        assertNotNull(resolved)
        assertEquals("EyebrowText", resolved.function.name)
    }

    /**
     * Verifies that intra-package sibling composables are resolved without an explicit import statement.
     */
    @Test
    fun `resolves intra-package sibling composable without explicit import`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val featureDir = tempDir.resolve("com/example/feature")
        Files.createDirectories(featureDir)
        val siblingFile = featureDir.resolve("FeatureCard.kt")
        Files.writeString(
            siblingFile,
            """
            package com.example.feature
            import androidx.compose.runtime.Composable
            import androidx.compose.material3.Text

            @Composable
            fun FeatureCard() {
                Text("Sibling")
            }
            """.trimIndent()
        )
        val screenFile = featureDir.resolve("FeatureScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.feature
            import androidx.compose.runtime.Composable

            @Composable
            fun FeatureScreen() {
                FeatureCard()
            }
            """.trimIndent()
        )

        val parsedScreen = psi.parser.parseFile(screenFile)
        val session = ExternalComposableResolver(psi.parser).openSession(projectRoot = tempDir)
        val resolved = session.resolve("FeatureCard", parsedScreen)

        assertNotNull(resolved)
        assertEquals("FeatureCard", resolved.function.name)
        assertEquals(siblingFile.toAbsolutePath().normalize(), resolved.parsedFile.filePath)
    }

    /**
     * Verifies that composables declared in a shared multi-component file (e.g. Badges.kt)
     * are resolved via the non-recursive package-directory fallback and cached across lookups.
     */
    @Test
    fun `resolves multiple composables from shared package file and caches parsed AST`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val componentsDir = tempDir.resolve("app/src/main/java/com/example/ui/components")
        val screenDir = tempDir.resolve("app/src/main/java/com/example/ui/detail")
        Files.createDirectories(componentsDir)
        Files.createDirectories(screenDir)

        val badgesFile = componentsDir.resolve("Badges.kt")
        Files.writeString(
            badgesFile,
            """
            package com.example.ui.components
            import androidx.compose.runtime.Composable
            import androidx.compose.material3.Text

            @Composable
            fun ScoreBadge() {
                Text("9.5")
            }

            @Composable
            fun StatusBadge() {
                Text("Reading")
            }
            """.trimIndent()
        )
        val screenFile = screenDir.resolve("BookDetailScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui.detail
            import androidx.compose.runtime.Composable
            import com.example.ui.components.ScoreBadge
            import com.example.ui.components.StatusBadge

            @Composable
            fun BookDetailScreen() {
                ScoreBadge()
                StatusBadge()
            }
            """.trimIndent()
        )

        val parsedScreen = psi.parser.parseFile(screenFile)
        val session = ExternalComposableResolver(psi.parser).openSession(projectRoot = tempDir)

        val score = session.resolve("ScoreBadge", parsedScreen)
        val status = session.resolve("StatusBadge", parsedScreen)

        assertNotNull(score)
        assertNotNull(status)
        assertEquals("ScoreBadge", score.function.name)
        assertEquals("StatusBadge", status.function.name)
        // Both lookups reuse the exact same cached ParsedKotlinFile instance without re-parsing
        assertSame(score.parsedFile, status.parsedFile)
    }

    /**
     * Verifies that extension composables (e.g. `fun ColumnScope.ScopedBadge()`) declared in a shared
     * package file are resolved without relying on regex signature matching.
     */
    @Test
    fun `resolves extension composable declared in shared package file`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val componentsDir = tempDir.resolve("src/main/kotlin/com/example/ui/components")
        val featureDir = tempDir.resolve("src/main/kotlin/com/example/ui/feature")
        Files.createDirectories(componentsDir)
        Files.createDirectories(featureDir)

        Files.writeString(
            componentsDir.resolve("ScopedComponents.kt"),
            """
            package com.example.ui.components
            import androidx.compose.foundation.layout.ColumnScope
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ColumnScope.ScopedBadge() {
                Text("Scoped")
            }
            """.trimIndent()
        )
        val screenFile = featureDir.resolve("FeatureScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui.feature
            import androidx.compose.foundation.layout.Column
            import androidx.compose.runtime.Composable
            import com.example.ui.components.ScopedBadge

            @Composable
            fun FeatureScreen() {
                Column { ScopedBadge() }
            }
            """.trimIndent()
        )

        val parsedScreen = psi.parser.parseFile(screenFile)
        val session = ExternalComposableResolver(psi.parser).openSession(projectRoot = tempDir)
        val resolved = session.resolve("ScopedBadge", parsedScreen)

        assertNotNull(resolved)
        assertEquals("ScopedBadge", resolved.function.name)
    }

    /**
     * Verifies that object-scoped composables such as `Skeletons.SectionDetail` resolve from imported object files.
     */
    @Test
    fun `resolves object-scoped composable from imported Kotlin object file`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val skeletonDir = tempDir.resolve("app/src/main/java/com/example/ui/skeleton")
        val featureDir = tempDir.resolve("app/src/main/java/com/example/ui/family")
        Files.createDirectories(skeletonDir)
        Files.createDirectories(featureDir)

        Files.writeString(
            skeletonDir.resolve("Skeletons.kt"),
            """
            package com.example.ui.skeleton
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Box

            object Skeletons {
                @Composable
                fun SectionDetail() {
                    Box {}
                }
            }
            """.trimIndent()
        )
        val screenFile = featureDir.resolve("FamilyScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui.family
            import androidx.compose.runtime.Composable
            import com.example.ui.skeleton.Skeletons

            @Composable
            fun FamilyScreen() {
                Skeletons.SectionDetail()
            }
            """.trimIndent()
        )

        val parsedScreen = psi.parser.parseFile(screenFile)
        val session = ExternalComposableResolver(psi.parser).openSession(projectRoot = tempDir)
        val resolved = session.resolve(
            calleeName = "SectionDetail",
            callingFile = parsedScreen,
            receiverName = "Skeletons"
        )

        assertNotNull(resolved)
        assertEquals("SectionDetail", resolved.function.name)
    }

    /**
     * Verifies that overloaded composables are disambiguated using call-site named arguments.
     */
    @Test
    fun `disambiguates overloaded composables by call-site named arguments`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val dir = tempDir.resolve("com/example/ui")
        Files.createDirectories(dir)

        Files.writeString(
            dir.resolve("ActionBadge.kt"),
            """
            package com.example.ui
            import androidx.compose.runtime.Composable
            import androidx.compose.material3.Text

            @Composable
            fun ActionBadge(label: String) {
                Text(label)
            }

            @Composable
            fun ActionBadge(count: Int, highlighted: Boolean) {
                Text("Count")
            }
            """.trimIndent()
        )
        val screenFile = dir.resolve("Screen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui
            import androidx.compose.runtime.Composable

            @Composable
            fun Screen() {
                ActionBadge(count = 3, highlighted = true)
            }
            """.trimIndent()
        )

        val parsedScreen = psi.parser.parseFile(screenFile)
        val session = ExternalComposableResolver(psi.parser).openSession(projectRoot = tempDir)
        val resolved = session.resolve(
            calleeName = "ActionBadge",
            callingFile = parsedScreen,
            namedArguments = setOf("count", "highlighted")
        )

        assertNotNull(resolved)
        assertEquals(listOf("count", "highlighted"), resolved.function.valueParameters.map { it.name })
    }

    /**
     * Verifies safe fallback returning null when an external file is missing, non-composable or private.
     */
    @ParameterizedTest(name = "returns null for external case '{0}'")
    @ValueSource(strings = ["missing", "non_composable", "private_composable"])
    fun `returns null safely for unresolvable external files`(
        scenario: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val dir = tempDir.resolve("com/example/ui")
        Files.createDirectories(dir)

        when (scenario) {
            "non_composable" -> Files.writeString(
                dir.resolve("ExternalItem.kt"),
                """
                package com.example.ui
                data class ExternalItem(val id: Int)
                """.trimIndent()
            )
            "private_composable" -> Files.writeString(
                dir.resolve("ExternalItem.kt"),
                """
                package com.example.ui
                import androidx.compose.runtime.Composable
                @Composable
                private fun ExternalItem() {}
                """.trimIndent()
            )
            "missing" -> {
                // Intentionally do not write ExternalItem.kt
            }
        }

        val screenFile = dir.resolve("Screen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui
            import androidx.compose.runtime.Composable

            @Composable
            fun Screen() {
                ExternalItem()
            }
            """.trimIndent()
        )

        val parsedScreen = psi.parser.parseFile(screenFile)
        val session = ExternalComposableResolver(psi.parser).openSession(projectRoot = tempDir)

        assertNull(session.resolve("ExternalItem", parsedScreen))
    }

    /**
     * Verifies that a broken file stops the lookup when it declares the composable that is called.
     */
    @ParameterizedTest(name = "{0}: {1}")
    @CsvSource(delimiter = '|', textBlock = """
        ExternalItem.kt | fun ExternalItem( {
        ExternalItem.kt | fu ExternalItem() {}
        Items.kt        | fun ExternalItem( {
        Items.kt        | fun <T> ExternalItem(item: T {
        Items.kt        | @Composable internal fun ExternalItem( {""")
    fun `reports syntax errors in the file that declares the composable`(
        fileName: String,
        declaration: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val screen = psi.parser.parseFile(writeScreenWithSibling(tempDir, fileName, declaration))
        val session = ExternalComposableResolver(psi.parser).openSession(projectRoot = tempDir)

        val error = assertFailsWith<KotlinSyntaxException> { session.resolve("ExternalItem", screen) }

        assertEquals(fileName, Path.of(error.errors.first().location.file).fileName.toString())
    }

    /**
     * Verifies that a broken file is skipped when it only looks like it declares the composable.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = [
        "fun ExternalItemRow( {",
        "private fun ExternalItem( {",
        "fun Other() { ExternalItem( }",
        "object Items {\n    fun ExternalItem( {"
    ])
    fun `skips a broken file that does not declare the composable`(
        declaration: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val screen = psi.parser.parseFile(writeScreenWithSibling(tempDir, "Items.kt", declaration))
        val session = ExternalComposableResolver(psi.parser).openSession(projectRoot = tempDir)

        assertNull(session.resolve("ExternalItem", screen))
    }

    /**
     * Verifies that a broken file found first for another name still stops the lookup of a composable
     * it declares.
     */
    @Test
    fun `reports a broken file again when a later call uses it`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val screen = psi.parser.parseFile(writeScreenWithSibling(tempDir, "Items.kt", "fun ExternalItemRow( {"))
        val session = ExternalComposableResolver(psi.parser).openSession(projectRoot = tempDir)
        assertNull(session.resolve("ExternalItem", screen))

        assertFailsWith<KotlinSyntaxException> { session.resolve("ExternalItemRow", screen) }
    }

    /**
     * Writes a screen that calls `ExternalItem` and a file with [declaration] in the same package.
     *
     * @return Path of the screen.
     */
    private fun writeScreenWithSibling(root: Path, fileName: String, declaration: String): Path {
        val dir = Files.createDirectories(root.resolve("com/example/ui"))
        Files.writeString(dir.resolve(fileName), "package com.example.ui\n@Composable\n$declaration")
        return Files.writeString(
            dir.resolve("Screen.kt"),
            "package com.example.ui\n@Composable\nfun Screen() { ExternalItem() }"
        )
    }

    /**
     * Verifies that a feature module with its own `build.gradle.kts` resolves shared composables
     * from a sibling `:core:ui` module declared in `settings.gradle.kts` without explicit `projectRoot`.
     */
    @Test
    fun `resolves sibling core module composable across feature module boundary without explicit projectRoot`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        Files.writeString(
            tempDir.resolve("settings.gradle.kts"),
            """include(":feature:detail", ":core:ui")"""
        )
        Files.createDirectories(tempDir.resolve("feature/detail/src/main/kotlin/com/example/detail"))
        Files.writeString(tempDir.resolve("feature/detail/build.gradle.kts"), "// feature build")

        val coreDir = tempDir.resolve("core/ui/src/main/kotlin/com/example/core/ui")
        Files.createDirectories(coreDir)
        Files.writeString(coreDir.parent.parent.parent.parent.parent.resolve("build.gradle.kts"), "// core build")
        val topBarFile = coreDir.resolve("BikeTopBar.kt")
        Files.writeString(
            topBarFile,
            """
            package com.example.core.ui
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun BikeTopBar() {
                Text("Catalog")
            }
            """.trimIndent()
        )

        val screenFile = tempDir.resolve("feature/detail/src/main/kotlin/com/example/detail/DetailScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.detail
            import androidx.compose.runtime.Composable
            import com.example.core.ui.BikeTopBar

            @Composable
            fun DetailScreen() {
                BikeTopBar()
            }
            """.trimIndent()
        )

        val parsedScreen = psi.parser.parseFile(screenFile)
        val session = ExternalComposableResolver(psi.parser).openSession(projectRoot = null)
        val resolved = session.resolve("BikeTopBar", parsedScreen)

        assertNotNull(resolved)
        assertEquals("BikeTopBar", resolved.function.name)
        assertEquals(topBarFile.toAbsolutePath().normalize(), resolved.parsedFile.filePath)
    }

    /**
     * Verifies that explicit imports targeting an `object`-scoped composable member
     * (e.g. `import pkg.GroceryDesign.GroceryPill`) fall back to object member lookup.
     */
    @Test
    fun `resolves explicitly imported object-scoped composable member`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val designDir = tempDir.resolve("src/main/kotlin/com/example/ui")
        Files.createDirectories(designDir)
        val componentsFile = designDir.resolve("GroceryDesignComponents.kt")
        Files.writeString(
            componentsFile,
            """
            package com.example.ui
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            object GroceryDesign {
                @Composable
                fun GroceryPill(label: String, onClick: () -> Unit) {
                    Text(label)
                }
            }
            """.trimIndent()
        )
        val screenFile = designDir.resolve("PlanningScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui
            import androidx.compose.runtime.Composable
            import com.example.ui.GroceryDesign.GroceryPill

            @Composable
            fun PlanningScreen() {
                GroceryPill("Add") {}
            }
            """.trimIndent()
        )

        val parsedScreen = psi.parser.parseFile(screenFile)
        val session = ExternalComposableResolver(psi.parser).openSession(projectRoot = tempDir)
        val resolved = session.resolve("GroceryPill", parsedScreen)

        assertNotNull(resolved)
        assertEquals("GroceryPill", resolved.function.name)
        assertEquals(componentsFile.toAbsolutePath().normalize(), resolved.parsedFile.filePath)
    }

    /**
     * Verifies that an explicitly imported top-level `Modifier` extension is resolved across
     * sibling Gradle modules.
     */
    @Test
    fun `resolves explicitly imported modifier extension across modules`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        Files.writeString(tempDir.resolve("settings.gradle.kts"), """include(":feature:home", ":core")""")
        Files.createDirectories(tempDir.resolve("feature/home/src/main/kotlin/com/example/home"))
        Files.writeString(tempDir.resolve("feature/home/build.gradle.kts"), "// feature")

        val coreDir = Files.createDirectories(tempDir.resolve("core/src/main/kotlin/com/example/core"))
        Files.writeString(tempDir.resolve("core/build.gradle.kts"), "// core")
        Files.writeString(
            coreDir.resolve("Backdrop.kt"),
            """
            package com.example.core
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.draw.drawBehind

            fun Modifier.backdropArt(): Modifier = drawBehind { }
            """.trimIndent()
        )
        val screenFile = tempDir.resolve("feature/home/src/main/kotlin/com/example/home/HomeScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.home
            import androidx.compose.ui.Modifier
            import com.example.core.backdropArt

            fun HomeScreen() {}
            """.trimIndent()
        )

        val parsedScreen = psi.parser.parseFile(screenFile)
        val session = ExternalComposableResolver(psi.parser).openSession(projectRoot = null)
        val resolved = session.resolveModifierExtension("backdropArt", parsedScreen)

        assertNotNull(resolved)
        assertEquals("backdropArt", resolved.function.name)
    }
}
