package alanna.compose.parser

import alanna.compose.parser.theme.ThemeFinder
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingRule
import alanna.core.ir.TextNode
import alanna.core.ir.ThemeTokensMap
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Integration tests for Multi-File AST Inlining in [ComposeIrTransformer] (FR-12),
 * verifying external component expansion, call-site modifier merging, lambda-slot substitution,
 * Bounded Feature-Level Scope (d <= 2), cycle protection, and theme token folding.
 */
@ExtendWith(PsiTestExtension::class)
class MultiFileInliningTest {

    private fun multiFileTransformer(psi: PsiTestEnvironment): ComposeIrTransformer =
        ComposeIrTransformer(
            themeFinder = ThemeFinder(psi.parser),
            externalComposableResolver = ExternalComposableResolver(psi.parser)
        )

    /**
     * Verifies that an explicitly imported composable is inlined with its external SourceLocation
     * preserved and call-site modifiers merged onto the inlined root node.
     */
    @Test
    fun `inlines imported external composable with external SourceLocation and merged call-site modifiers`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val componentsDir = tempDir.resolve("app/src/main/java/com/example/ui/components")
        val featureDir = tempDir.resolve("app/src/main/java/com/example/ui/bookdetail")
        Files.createDirectories(componentsDir)
        Files.createDirectories(featureDir)

        val coverFile = componentsDir.resolve("CoverImage.kt")
        Files.writeString(
            coverFile,
            """
            package com.example.ui.components

            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.shape.RoundedCornerShape
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.draw.clip
            import androidx.compose.ui.unit.dp

            @Composable
            fun CoverImage(modifier: Modifier = Modifier) {
                Box(modifier = modifier.clip(RoundedCornerShape(8.dp))) {
                    Text("Book Cover")
                }
            }
            """.trimIndent()
        )

        val screenFile = featureDir.resolve("BookDetailScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui.bookdetail

            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.width
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp
            import com.example.ui.components.CoverImage

            @Composable
            fun BookDetailScreen() {
                Column {
                    CoverImage(modifier = Modifier.width(100.dp))
                }
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = psi.resolver.resolve(parsed)
        val root = multiFileTransformer(psi).transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val column = assertIs<ContainerNode>(root)
        assertEquals(1, column.children.size)

        val coverBox = assertIs<ContainerNode>(column.children.single())
        assertEquals(LayoutDirection.STACK, coverBox.direction.knownValue())
        assertEquals(SizingRule.FIXED(100f), coverBox.constraints.horizontal.knownValue())
        assertEquals(CornerRadius.all(8f), coverBox.style.cornerRadius.knownValue())
        assertEquals(coverFile.toAbsolutePath().normalize().toString(), coverBox.sourceLocation?.file)
        assertEquals(13, coverBox.sourceLocation?.line)

        val coverText = assertIs<TextNode>(coverBox.children.single())
        assertEquals("Book Cover", coverText.text)
    }

    /**
     * Verifies that intra-package sibling composables are inlined without requiring explicit imports.
     */
    @Test
    fun `inlines intra-package sibling composable without explicit import`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val featureDir = tempDir.resolve("com/example/feature")
        Files.createDirectories(featureDir)

        Files.writeString(
            featureDir.resolve("ProfileHeader.kt"),
            """
            package com.example.feature
            import androidx.compose.foundation.layout.Row
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ProfileHeader() {
                Row {
                    Text("Jane Doe")
                }
            }
            """.trimIndent()
        )

        val screenFile = featureDir.resolve("ProfileScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.feature
            import androidx.compose.foundation.layout.Column
            import androidx.compose.runtime.Composable

            @Composable
            fun ProfileScreen() {
                Column {
                    ProfileHeader()
                }
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = psi.resolver.resolve(parsed)
        val root = multiFileTransformer(psi).transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val column = assertIs<ContainerNode>(root)
        val headerRow = assertIs<ContainerNode>(column.children.single())
        assertEquals(LayoutDirection.HORIZONTAL, headerRow.direction.knownValue())
        val text = assertIs<TextNode>(headerRow.children.single())
        assertEquals("Jane Doe", text.text)
    }

    /**
     * Verifies that composables in a shared package file (Badges.kt) and object-scoped composables
     * (Skeletons.SectionDetail) are both inlined into the screen IR tree.
     */
    @Test
    fun `inlines shared-file composables and object-scoped composables`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val componentsDir = tempDir.resolve("app/src/main/java/com/example/ui/components")
        val featureDir = tempDir.resolve("app/src/main/java/com/example/ui/feature")
        Files.createDirectories(componentsDir)
        Files.createDirectories(featureDir)

        Files.writeString(
            componentsDir.resolve("Badges.kt"),
            """
            package com.example.ui.components
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun StatusBadge() {
                Text("Completed")
            }
            """.trimIndent()
        )
        Files.writeString(
            componentsDir.resolve("Skeletons.kt"),
            """
            package com.example.ui.components
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.height
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            object Skeletons {
                @Composable
                fun SectionDetail() {
                    Box(modifier = Modifier.height(48.dp)) {}
                }
            }
            """.trimIndent()
        )

        val screenFile = featureDir.resolve("DetailScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui.feature
            import androidx.compose.foundation.layout.Column
            import androidx.compose.runtime.Composable
            import com.example.ui.components.StatusBadge
            import com.example.ui.components.Skeletons

            @Composable
            fun DetailScreen() {
                Column {
                    StatusBadge()
                    Skeletons.SectionDetail()
                }
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = psi.resolver.resolve(parsed)
        val root = multiFileTransformer(psi).transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val column = assertIs<ContainerNode>(root)
        assertEquals(2, column.children.size)

        val badgeText = assertIs<TextNode>(column.children[0])
        assertEquals("Completed", badgeText.text)

        val skeletonBox = assertIs<ContainerNode>(column.children[1])
        assertEquals(SizingRule.FIXED(48f), skeletonBox.constraints.vertical.knownValue())
    }

    /**
     * Verifies that trailing lambda slots passed to an external wrapper composable are substituted
     * inside the wrapper's layout while keeping the caller's SourceLocation on slot children.
     */
    @Test
    fun `substitutes trailing lambda slot in external wrapper composable and preserves caller SourceLocation`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val dir = tempDir.resolve("com/example/ui")
        Files.createDirectories(dir)

        Files.writeString(
            dir.resolve("SectionCard.kt"),
            """
            package com.example.ui
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.Card
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @Composable
            fun SectionCard(content: @Composable () -> Unit) {
                Card {
                    Column(modifier = Modifier.padding(16.dp)) {
                        content()
                    }
                }
            }
            """.trimIndent()
        )

        val screenFile = dir.resolve("HomeScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun HomeScreen() {
                SectionCard {
                    Text("Inside Card")
                }
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = psi.resolver.resolve(parsed)
        val root = multiFileTransformer(psi).transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val card = assertIs<ContainerNode>(root)
        assertEquals("Card", card.name)
        val innerColumn = assertIs<ContainerNode>(card.children.single())
        assertEquals(PaddingValues.all(16f), innerColumn.padding.knownValue())

        val slotText = assertIs<TextNode>(innerColumn.children.single())
        assertEquals("Inside Card", slotText.text)
        assertEquals(screenFile.toString(), slotText.sourceLocation?.file)
    }

    /**
     * Verifies that multi-slot state wrappers (named loadingContent + trailing content)
     * and nullable slot invocations (`subtitle?.invoke()`) expand both branches cleanly.
     */
    @Test
    fun `substitutes multiple named and nullable lambda slots in external state wrapper`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val dir = tempDir.resolve("com/example/ui")
        Files.createDirectories(dir)

        Files.writeString(
            dir.resolve("AnimatedLoadingContent.kt"),
            """
            package com.example.ui
            import androidx.compose.foundation.layout.Column
            import androidx.compose.runtime.Composable

            @Composable
            fun AnimatedLoadingContent(
                isLoading: Boolean,
                loadingContent: @Composable () -> Unit,
                subtitle: (@Composable () -> Unit)? = null,
                content: @Composable () -> Unit
            ) {
                if (isLoading) {
                    loadingContent()
                } else {
                    Column {
                        subtitle?.invoke()
                        content()
                    }
                }
            }
            """.trimIndent()
        )

        val screenFile = dir.resolve("FamilyScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun FamilyScreen(isLoading: Boolean) {
                AnimatedLoadingContent(
                    isLoading = isLoading,
                    loadingContent = { Text("Loading") },
                    subtitle = { Text("Subtitle") }
                ) {
                    Text("Main Content")
                }
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = psi.resolver.resolve(parsed)
        val root = multiFileTransformer(psi).transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val choice = assertIs<ChoiceNode>(root)
        assertEquals(2, choice.branches.size)

        val loadingText = assertIs<TextNode>(choice.branches[0].nodes.single())
        assertEquals("Loading", loadingText.text)

        val contentColumn = assertIs<ContainerNode>(choice.branches[1].nodes.single())
        assertEquals(2, contentColumn.children.size)
        val subtitleText = assertIs<TextNode>(contentColumn.children[0])
        assertEquals("Subtitle", subtitleText.text)
        assertTrue(subtitleText.isOptional)
        val mainText = assertIs<TextNode>(contentColumn.children[1])
        assertEquals("Main Content", mainText.text)
    }

    /**
     * Verifies slot forwarding across nested wrappers and the safety net preserving trailing lambda children
     * when a wrapper never invokes its trailing slot.
     */
    @Test
    fun `preserves children when forwarding slots and when wrapper omits slot invocation`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val dir = tempDir.resolve("com/example/ui")
        Files.createDirectories(dir)

        Files.writeString(
            dir.resolve("InnerBox.kt"),
            """
            package com.example.ui
            import androidx.compose.foundation.layout.Box
            import androidx.compose.runtime.Composable

            @Composable
            fun InnerBox(body: @Composable () -> Unit) {
                Box { body() }
            }
            """.trimIndent()
        )
        Files.writeString(
            dir.resolve("OuterWrapper.kt"),
            """
            package com.example.ui
            import androidx.compose.runtime.Composable

            @Composable
            fun OuterWrapper(content: @Composable () -> Unit) {
                InnerBox(body = content)
            }
            """.trimIndent()
        )
        Files.writeString(
            dir.resolve("OpaqueWrapper.kt"),
            """
            package com.example.ui
            import androidx.compose.runtime.Composable

            @Composable
            fun OpaqueWrapper(content: @Composable () -> Unit) {
                // Intentionally does not call content()
            }
            """.trimIndent()
        )

        val screenFile = dir.resolve("Screen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.ui
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun Screen() {
                Column {
                    OuterWrapper { Text("Forwarded") }
                    OpaqueWrapper { Text("SafetyNet") }
                }
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = psi.resolver.resolve(parsed)
        val root = multiFileTransformer(psi).transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val column = assertIs<ContainerNode>(root)
        assertEquals(2, column.children.size)

        val forwardedBox = assertIs<ContainerNode>(column.children[0])
        assertEquals("Forwarded", assertIs<TextNode>(forwardedBox.children.single()).text)

        val safetyNetText = assertIs<TextNode>(column.children[1])
        assertEquals("SafetyNet", safetyNetText.text)
    }

    /**
     * Verifies Bounded Feature-Level Scope (d <= 3): cross-file hops expand at depth 1, 2, and 3,
     * stop at depth 4 with a generic leaf placeholder, while intra-file helpers do not consume depth.
     */
    @Test
    fun `enforces cross-file depth limit of 3 without charging intra-file helpers`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val dir = tempDir.resolve("com/example/feature")
        Files.createDirectories(dir)

        // Depth 4 file (must NOT be inlined when reached from Depth 3)
        Files.writeString(
            dir.resolve("DepthFourLeaf.kt"),
            """
            package com.example.feature
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun DepthFourLeaf() {
                Text("ShouldNotBeInlined")
            }
            """.trimIndent()
        )
        // Depth 3 file (inlined; its local helper is expanded, but its call to DepthFourLeaf stops)
        Files.writeString(
            dir.resolve("DepthThreeCard.kt"),
            """
            package com.example.feature
            import androidx.compose.foundation.layout.Row
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun DepthThreeCard() {
                Row {
                    LocalDepthThreeLabel()
                    DepthFourLeaf()
                }
            }

            @Composable
            private fun LocalDepthThreeLabel() {
                Text("Depth3Local")
            }
            """.trimIndent()
        )
        // Depth 2 file
        Files.writeString(
            dir.resolve("DepthTwoCard.kt"),
            """
            package com.example.feature
            import androidx.compose.foundation.layout.Column
            import androidx.compose.runtime.Composable

            @Composable
            fun DepthTwoCard() {
                Column {
                    DepthThreeCard()
                }
            }
            """.trimIndent()
        )
        // Depth 1 file
        Files.writeString(
            dir.resolve("DepthOneSection.kt"),
            """
            package com.example.feature
            import androidx.compose.foundation.layout.Box
            import androidx.compose.runtime.Composable

            @Composable
            fun DepthOneSection() {
                Box {
                    DepthTwoCard()
                }
            }
            """.trimIndent()
        )
        // Depth 0 target screen with an intra-file helper that must not consume cross-file depth
        val screenFile = dir.resolve("RootScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.feature
            import androidx.compose.foundation.layout.Column
            import androidx.compose.runtime.Composable

            @Composable
            fun RootScreen() {
                Column {
                    LocalScreenHelper()
                }
            }

            @Composable
            private fun LocalScreenHelper() {
                DepthOneSection()
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = psi.resolver.resolve(parsed)
        val root = multiFileTransformer(psi).transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val column = assertIs<ContainerNode>(root)
        val depthOneBox = assertIs<ContainerNode>(column.children.single())
        val depthTwoColumn = assertIs<ContainerNode>(depthOneBox.children.single())
        val depthThreeRow = assertIs<ContainerNode>(depthTwoColumn.children.single())
        assertEquals(2, depthThreeRow.children.size)

        // Intra-file helper at depth 3 was expanded
        assertEquals("Depth3Local", assertIs<TextNode>(depthThreeRow.children[0]).text)

        // Depth 4 external call was stopped at boundary and emitted as generic LeafNode
        val depthFourPlaceholder = assertIs<LeafNode>(depthThreeRow.children[1])
        assertEquals(LeafKind.GENERIC, depthFourPlaceholder.kind)
        assertEquals("DepthFourLeaf", depthFourPlaceholder.name)
    }

    /**
     * Verifies cross-file mutual cycle protection while allowing diamond component reuse
     * and identically named private helpers across different files.
     */
    @Test
    fun `detects cross-file recursion cycles without false positives on diamond reuse or private helper names`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val dir = tempDir.resolve("com/example/feature")
        Files.createDirectories(dir)

        Files.writeString(
            dir.resolve("SharedBadge.kt"),
            """
            package com.example.feature
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun SharedBadge() {
                Header()
            }

            @Composable
            private fun Header() {
                Text("BadgeHeader")
            }
            """.trimIndent()
        )
        Files.writeString(
            dir.resolve("CycleB.kt"),
            """
            package com.example.feature
            import androidx.compose.runtime.Composable

            @Composable
            fun CycleB() {
                CycleScreen()
            }
            """.trimIndent()
        )
        val screenFile = dir.resolve("CycleScreen.kt")
        Files.writeString(
            screenFile,
            """
            package com.example.feature
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun CycleScreen() {
                Column {
                    Header()
                    SharedBadge()
                    SharedBadge()
                    CycleB()
                }
            }

            @Composable
            private fun Header() {
                Text("ScreenHeader")
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = psi.resolver.resolve(parsed)
        val root = multiFileTransformer(psi).transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3)

        val column = assertIs<ContainerNode>(root)
        assertEquals(4, column.children.size)

        // Distinct files declaring `private fun Header()` both expand cleanly
        assertEquals("ScreenHeader", assertIs<TextNode>(column.children[0]).text)
        // Diamond reuse of SharedBadge expands both occurrences cleanly
        assertEquals("BadgeHeader", assertIs<TextNode>(column.children[1]).text)
        assertEquals("BadgeHeader", assertIs<TextNode>(column.children[2]).text)
        // Mutual cross-file cycle CycleScreen -> CycleB -> CycleScreen terminates with recursive placeholder
        val cycleLeaf = assertIs<LeafNode>(column.children[3])
        assertEquals(LeafKind.GENERIC, cycleLeaf.kind)
        assertEquals("CycleScreen (recursive)", cycleLeaf.name)
    }

    /**
     * Verifies that theme color tokens are constant-folded inside inlined external composable subtrees.
     */
    @Test
    fun `folds theme tokens inside inlined external composable subtrees`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val dir = tempDir.resolve("com/example/ui")
        Files.createDirectories(dir)

        Files.writeString(
            dir.resolve("ThemedPill.kt"),
            """
            package com.example.ui
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Box
            import androidx.compose.material3.MaterialTheme
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier

            @Composable
            fun ThemedPill() {
                Box(modifier = Modifier.background(MaterialTheme.colorScheme.primary)) {}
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
                ThemedPill()
            }
            """.trimIndent()
        )

        val tokens = ThemeTokensMap(
            light = mapOf("primary" to "#FF6650A4"),
            dark = mapOf("primary" to "#FFD0BCFF")
        )
        val parsed = psi.parser.parseFile(screenFile)
        val resolution = psi.resolver.resolve(parsed)
        val root = multiFileTransformer(psi).transform(
            parsedFile = parsed,
            resolution = resolution,
            themeTokens = tokens,
            projectRoot = tempDir,
            material3 = TEST_MATERIAL3
        )

        val pillBox = assertIs<ContainerNode>(root)
        val bg = assertIs<BackgroundStyle.Solid>(pillBox.style.background.knownValue())
        val token = assertIs<ColorValue.TokenRef>(bg.color)
        assertNotNull(token)
        assertEquals(IrValue.Known("#FF6650A4"), token.resolvedHex)
        assertEquals(IrValue.Known("#FFD0BCFF"), token.resolvedDarkHex)
    }
}
