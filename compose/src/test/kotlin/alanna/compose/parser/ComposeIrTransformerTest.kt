package alanna.compose.parser

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LayoutWeight
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * Unit and integration tests for [ComposeIrTransformer], verifying end-to-end transformation
 * of resolved Compose ASTs into canonical [alanna.core.ir.LayoutNode] trees.
 */
@ExtendWith(PsiTestExtension::class)
class ComposeIrTransformerTest {

    /** Preserves a width only when the sibling extension is verified to leave layout unchanged. */
    @ParameterizedTest
    @CsvSource("toggleable(true, onValueChange = {}); true", "width(200.dp); false", delimiter = ';')
    fun `retains sizing through a sibling modifier extension only when layout neutral`(
        extensionBody: String,
        neutral: Boolean,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        Files.writeString(tempDir.resolve("OfferModifiers.kt"), """
            package test
            import androidx.compose.ui.Modifier
            import androidx.compose.foundation.selection.toggleable
            fun Modifier.offerModifier(): Modifier = $extensionBody
        """.trimIndent())
        val parsed = psi.createAndParse(tempDir, "OfferScreen.kt", """
            package test
            @Composable
            fun OfferScreen() {
                Box(modifier = Modifier.width(120.dp).offerModifier()) {}
            }
        """)
        val transformer = ComposeIrTransformer(externalComposableResolver = ExternalComposableResolver(psi.parser))
        val width = transformer.transform(parsed, psi.resolver.resolve(parsed), material3 = TEST_MATERIAL3).constraints.horizontal

        if (neutral) assertEquals(SizingRule.FIXED(120f), width.knownValue())
        else assertIs<IrValue.Unknown>(width)
    }

    /**
     * Checks that the transformer transforms container primitives into ContainerNode with corresponding direction.
     */
    @ParameterizedTest(name = "transforms {0} primitive into ContainerNode with {1} direction")
    @CsvSource(
        "Column, VERTICAL",
        "Row, HORIZONTAL",
        "Box, STACK"
    )
    fun `transforms container primitives into ContainerNode with corresponding direction`(
        calleeName: String,
        expectedDirection: LayoutDirection,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}Screen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.$calleeName

            @Composable
            fun ${calleeName}Screen() {
                $calleeName {}
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(expectedDirection, container.direction.knownValue())
    }

    /**
     * Checks that the transformer preserves exact SourceLocation file line and column on parsed nodes.
     */
    @Test
    fun `preserves exact SourceLocation file line and column on parsed nodes`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val parsed = psi.createAndParse(
            tempDir,
            "LocationScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun LocationScreen() {
                Column {
                    Text("Headline")
                }
            }
            """
        )
        val resolution = psi.resolver.resolve(parsed)
        val root = psi.transformer.transform(parsed, resolution, material3 = TEST_MATERIAL3)

        val column = assertIs<ContainerNode>(root)
        val textNode = assertIs<TextNode>(column.children.first())
        assertNotNull(textNode.sourceLocation)
        assertEquals(parsed.filePath.toString(), textNode.sourceLocation?.file)
        assertEquals(9, textNode.sourceLocation?.line)
        assertEquals(9, textNode.sourceLocation?.column)
    }

    /**
     * Checks that the transformer filters out non-UI statements from container body.
     */
    @Test
    fun `filters out non-UI statements from container body`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "LogicScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text

            @Composable
            fun LogicScreen() {
                Column {
                    val count = 42
                    Text("Only UI Node")
                }
            }
            """
        )

        val column = assertIs<ContainerNode>(root)
        assertEquals(1, column.children.size)
        val textNode = assertIs<TextNode>(column.children.first())
        assertEquals("Only UI Node", textNode.text)
    }

    /**
     * Checks that the transformer creates generic LeafNode for unknown PascalCase UI calls.
     */
    @Test
    fun `creates generic LeafNode for unknown PascalCase UI calls`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "UnknownUiScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Column

            @Composable
            fun UnknownUiScreen() {
                Column {
                    ExternalAvatarBadge()
                }
            }
            """
        )

        val column = assertIs<ContainerNode>(root)
        assertEquals(1, column.children.size)
        val unknownLeaf = assertIs<LeafNode>(column.children.first())
        assertEquals(LeafKind.GENERIC, unknownLeaf.kind)
        assertEquals("ExternalAvatarBadge", unknownLeaf.name)
    }

    /**
     * Checks that the transformer merges modifiers on container and children into IR tree.
     */
    @Test
    fun `merges modifiers on container and children into IR tree`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ModifierScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.Spacer
            import androidx.compose.foundation.layout.fillMaxWidth
            import androidx.compose.foundation.layout.height
            import androidx.compose.foundation.layout.padding
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @Composable
            fun ModifierScreen() {
                Column(
                    modifier = Modifier
                        .padding(16.dp)
                        .fillMaxWidth()
                ) {
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
            """
        )

        val column = assertIs<ContainerNode>(root)
        assertEquals(PaddingValues.all(16f), column.padding.knownValue())
        assertEquals(SizingRule.FILL(fraction = IrValue.Known(1f)), column.constraints.horizontal.knownValue())

        assertEquals(1, column.children.size)
        val spacer = assertIs<LeafNode>(column.children.first())
        assertEquals(LeafKind.SPACER, spacer.kind)
        assertEquals(SizingRule.FIXED(24f), spacer.constraints.vertical.knownValue())
    }

    /**
     * Checks that the transformer does not overwrite the card fill with a modifier background.
     */
    @Test
    fun `does not overwrite the card fill with a modifier background`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "FilledCardScreen.kt", """
            @Composable
            fun FilledCardScreen() {
                Card(
                    modifier = Modifier.background(Color.Red),
                    colors = CardDefaults.cardColors(containerColor = Color.Blue)
                ) {}
            }
        """)

        assertEquals(IrValue.Unknown("Multiple background paints"), root.style.background)
    }

    /**
     * Checks that the transformer unwraps unstyled logic and animation wrappers transparently without styling.
     */
    @ParameterizedTest(name = "unwraps unstyled wrapper {0} transparently")
    @ValueSource(strings = [
        "AnimatedLoadingContent(isLoading = false)",
        "AnimatedVisibility(visible = true)",
        "BoxWithConstraints"
    ])
    fun `unwraps unstyled logic and animation wrappers transparently without styling`(
        wrapperCall: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "LogicWrapperScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.material3.Text

            @Composable
            fun LogicWrapperScreen() {
                $wrapperCall {
                    Text(text = "Unwrapped text")
                }
            }
            """
        )

        val textNode = assertIs<TextNode>(root)
        assertEquals("Unwrapped text", textNode.text)
    }

    /**
     * Checks that the transformer wraps styled custom wrapper in ContainerNode with stack direction.
     */
    @Test
    fun `wraps styled custom wrapper in ContainerNode with stack direction`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "StyledWrapperScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.padding
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp
            import androidx.compose.material3.Text

            @Composable
            fun StyledWrapperScreen() {
                CustomCard(modifier = Modifier.padding(16.dp)) {
                    Text(text = "Inside custom card")
                }
            }
            """
        )

        val container = assertIs<ContainerNode>(root)
        assertEquals(LayoutDirection.STACK, container.direction.knownValue())
        assertEquals("CustomCard", container.name)
        assertEquals(16f, container.padding.knownValue()!!.topDp)
        assertEquals(1, container.children.size)
        val textNode = assertIs<TextNode>(container.children.first())
        assertEquals("Inside custom card", textNode.text)
    }

    /**
     * Checks that the transformer treats external custom component without lambda as opaque LeafNode.
     */
    @Test
    fun `treats external custom component without lambda as opaque LeafNode`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "LeafScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable

            @Composable
            fun LeafScreen() {
                CustomTopBar(title = "Header")
            }
            """
        )

        val leafNode = assertIs<LeafNode>(root)
        assertEquals("CustomTopBar", leafNode.name)
    }

    /**
     * A gap passed by name, e.g. `Arrangement.spacedBy(ItemGap)` with `private val ItemGap = 12.dp`,
     * is read like a named padding value in rows, columns and lazy lists.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "Column(verticalArrangement = Arrangement.spacedBy(ItemGap)) { Text(\"A\") }",
            "Row(horizontalArrangement = Arrangement.spacedBy(ItemGap)) { Text(\"A\") }",
            "LazyColumn(verticalArrangement = Arrangement.spacedBy(ItemGap)) { item { Text(\"A\") } }"
        ]
    )
    fun `reads a named arrangement gap declared in the file`(
        container: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "GapScreen.kt",
            """
            package test
            import androidx.compose.runtime.Composable
            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.Row
            import androidx.compose.foundation.lazy.LazyColumn
            import androidx.compose.material3.Text
            import androidx.compose.ui.unit.dp

            private val ItemGap = 12.dp

            @Composable
            fun GapScreen() {
                $container
            }
            """
        )

        assertEquals(IrValue.Known(Spacing.Uniform(12f)), assertIs<ContainerNode>(root).spacing)
    }

    /**
     * Checks that the transformer places weight on the padding wrapper that the parent lays out.
     */
    @ParameterizedTest
    @ValueSource(strings = [
        "Text(\"Action\", modifier = Modifier.weight(2f, fill = false).padding(8.dp))",
        "Button(onClick = {}, modifier = Modifier.weight(2f, fill = false).padding(8.dp)) { Text(\"Action\") }"
    ])
    fun `places weight on the padding wrapper that the parent lays out`(
        childCall: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(tempDir, "WeightedScreen.kt", """
            @Composable
            fun WeightedScreen() {
                Row { $childCall }
            }
        """)
        val row = assertIs<ContainerNode>(root)
        val wrapper = assertIs<ContainerNode>(row.children.single())

        assertEquals(IrValue.Known(LayoutWeight(IrValue.Known(2f), IrValue.Known(false))) to IrValue.Absent, wrapper.constraints.weight to wrapper.children.single().constraints.weight)
    }

    /**
     * Checks that the transformer wraps padded TextNode in synthetic STACK ContainerNode preserving padding.
     */
    @Test
    fun `wraps padded TextNode in synthetic STACK ContainerNode preserving padding`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "PaddedTextScreen.kt",
            """
            package test
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp
            import androidx.compose.foundation.layout.padding

            @Composable
            fun PaddedTextScreen() {
                Text("Padded Text", modifier = Modifier.padding(16.dp))
            }
            """
        )

        val wrapper = assertIs<ContainerNode>(root)
        assertEquals(LayoutDirection.STACK, wrapper.direction.knownValue())
        assertEquals(PaddingValues.all(16f), wrapper.padding.knownValue())
        assertEquals(1, wrapper.children.size)
        val text = assertIs<TextNode>(wrapper.children[0])
        assertEquals("Padded Text", text.text)
    }

    /**
     * A text has no margin of its own, so padding before its background becomes the margin of the
     * padding wrapper, while the background stays on the text.
     */
    @Test
    fun `puts padding before a text background on the wrapper's margin`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(
            tempDir,
            "MarginTextScreen.kt",
            """
            package test
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.unit.dp
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.padding

            @Composable
            fun MarginTextScreen() {
                Text("Tag", modifier = Modifier.padding(8.dp).background(Color.White))
            }
            """
        )

        val wrapper = assertIs<ContainerNode>(root)
        assertEquals(
            IrValue.Known(PaddingValues.all(8f)) to IrValue.Known(PaddingValues()),
            wrapper.margin to wrapper.padding
        )
    }

    /**
     * Checks that the transformer creates two layer hierarchy when Button has outer Modifier padding.
     */
    @Test
    fun `creates two layer hierarchy when Button has outer Modifier padding`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "TwoLayerButtonScreen.kt",
            """
            package test
            import androidx.compose.material3.Button
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp
            import androidx.compose.foundation.layout.padding

            @Composable
            fun TwoLayerButtonScreen() {
                Button(
                    onClick = {},
                    modifier = Modifier.padding(16.dp)
                ) {
                    Text("Submit")
                }
            }
            """
        )

        val outer = assertIs<ContainerNode>(root)
        assertEquals(LayoutDirection.STACK, outer.direction.knownValue())
        assertEquals(PaddingValues.all(16f), outer.padding.knownValue())

        assertEquals(1, outer.children.size)
        val button = assertIs<ContainerNode>(outer.children[0])
        assertEquals("Button", button.name)
        assertEquals(IrValue.Known(24f), button.padding.knownValue()?.effectiveDp(PaddingEdge.START))
    }

    /**
     * Checks that a string in the calling module wins over the same key in the `app` module, while
     * keys that only the `app` module defines are still found.
     */
    @Test
    fun `resolves stringResource keys with the calling module before the app module`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        Files.writeString(tempDir.resolve("settings.gradle.kts"), """include(":app", ":feature:checkout")""")
        val featureStrings = tempDir.resolve("feature/checkout/src/main/res/values/strings.xml")
        val appStrings = tempDir.resolve("app/src/main/res/values/strings.xml")
        val screenFile = tempDir.resolve("feature/checkout/src/main/kotlin/com/example/CheckoutScreen.kt")
        listOf(featureStrings, appStrings, screenFile).forEach { Files.createDirectories(it.parent) }
        Files.writeString(
            featureStrings,
            """<resources><string name="screen_title">Feature Checkout</string></resources>"""
        )
        Files.writeString(
            appStrings,
            """
            <resources>
                <string name="screen_title">Default Checkout</string>
                <string name="common_ok">OK</string>
            </resources>
            """.trimIndent()
        )
        Files.writeString(
            screenFile,
            """
            package com.example
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.res.stringResource

            @Composable
            fun CheckoutScreen() {
                Column {
                    Text(stringResource(R.string.screen_title))
                    Text(stringResource(R.string.common_ok))
                }
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val resolution = alanna.compose.psi.TargetComposableResolver().resolve(parsed)
        val root = assertIs<ContainerNode>(ComposeIrTransformer().transform(parsed, resolution, projectRoot = tempDir, material3 = TEST_MATERIAL3))

        assertEquals(listOf("Feature Checkout", "OK"), root.children.map { assertIs<TextNode>(it).text })
    }

    /**
     * Checks that Scaffold content wrapped in AnimatedContent or Crossfade with Modifier.padding(innerPadding)
     * unwraps transparently so the inner ChoiceNode sits directly inside Scaffold.
     */
    @ParameterizedTest(name = "unwraps {0} carrying innerPadding inside Scaffold")
    @ValueSource(strings = ["AnimatedContent", "Crossfade"])
    fun `unwraps animation wrapper carrying Scaffold innerPadding without extra container`(
        wrapperName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "AnimationScaffoldScreen.kt",
            """
            package test
            import androidx.compose.animation.AnimatedContent
            import androidx.compose.animation.Crossfade
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.Scaffold
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier

            @Composable
            fun AnimationScaffoldScreen(isPlanning: Boolean) {
                Scaffold { innerPadding ->
                    $wrapperName(targetState = isPlanning, modifier = Modifier.padding(innerPadding)) { planning ->
                        if (planning) {
                            Column { Text("Plan") }
                        } else {
                            Column { Text("Shop") }
                        }
                    }
                }
            }
            """
        )

        val scaffold = assertIs<ContainerNode>(root)
        val choice = assertIs<ChoiceNode>(scaffold.children.single())
        assertEquals(2, choice.branches.size)
        val firstBranchColumn = assertIs<ContainerNode>(choice.branches[0].nodes.single())
        assertEquals("Column", firstBranchColumn.name)
    }

    /**
     * Checks that concrete modifiers (such as weight and literal dp padding) on AnimatedContent
     * propagate into each non-empty branch of an inner ChoiceNode without keeping an animation shell.
     */
    @Test
    fun `forwards weight and concrete padding from AnimatedContent onto each ChoiceNode branch`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "AnimatedWeightedChoice.kt",
            """
            package test
            import androidx.compose.animation.AnimatedContent
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.Row
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @Composable
            fun AnimatedWeightedChoice(mode: Boolean) {
                Column {
                    AnimatedContent(
                        targetState = mode,
                        modifier = Modifier.weight(1f).padding(16.dp)
                    ) { flag ->
                        if (flag) {
                            Column { Text("A") }
                        } else {
                            Row { Text("B") }
                        }
                    }
                }
            }
            """
        )

        val parentColumn = assertIs<ContainerNode>(root)
        val choice = assertIs<ChoiceNode>(parentColumn.children.single())
        val firstBranch = assertIs<ContainerNode>(choice.branches[0].nodes.single())
        val secondBranch = assertIs<ContainerNode>(choice.branches[1].nodes.single())
        assertEquals(IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true))), firstBranch.constraints.weight)
        assertEquals(IrValue.Known(PaddingValues.all(16f)), firstBranch.padding)
        assertEquals(IrValue.Known(LayoutWeight(IrValue.Known(1f), IrValue.Known(true))), secondBranch.constraints.weight)
        assertEquals(IrValue.Known(PaddingValues.all(16f)), secondBranch.padding)
    }

    /**
     * Checks that an unknown 3rd-party wrapper with only unresolved innerPadding unwraps transparently,
     * while an unknown wrapper with concrete dp padding preserves its ContainerNode.
     */
    @Test
    fun `unwraps unknown wrapper with only innerPadding while preserving concrete padded wrapper`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ThirdPartyWrapperScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.padding
            import androidx.compose.material3.Scaffold
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @Composable
            fun ThirdPartyWrapperScreen() {
                Scaffold { innerPadding ->
                    Column {
                        PullToRefreshBox(modifier = Modifier.padding(innerPadding)) {
                            Column { Text("Unwrapped") }
                        }
                        CustomFrame(modifier = Modifier.padding(16.dp)) {
                            Column { Text("Kept") }
                        }
                    }
                }
            }
            """
        )

        val scaffold = assertIs<ContainerNode>(root)
        val outerColumn = assertIs<ContainerNode>(scaffold.children.single())
        val firstChild = assertIs<ContainerNode>(outerColumn.children[0])
        val secondChild = assertIs<ContainerNode>(outerColumn.children[1])
        assertEquals("Column", firstChild.name)
        assertEquals("CustomFrame", secondChild.name)
        assertEquals(IrValue.Known(PaddingValues.all(16f)), secondChild.padding)
    }

    /**
     * Verifies that a styled anchor Box or an anchor Box whose child defines a conflicting FIXED
     * dimension keeps its Box container when hosting a closed DropdownMenu.
     */
    @ParameterizedTest(name = "keeps Box when {0}")
    @CsvSource(
        delimiter = '|',
        value = [
            "anchor Box has visual styling | Box(Modifier.background(Color.Red)) { Row(Modifier.fillMaxSize()) { Text(\"Pick\") }; DropdownMenu(expanded = open, onDismissRequest = {}) {} }",
            "child defines conflicting FIXED height | Box(Modifier.height(36.dp)) { Row(Modifier.height(24.dp)) { Text(\"Pick\") }; DropdownMenu(expanded = open, onDismissRequest = {}) {} }"
        ]
    )
    fun `preserves dropdown anchor Box when styled or when child defines conflicting fixed size`(
        scenario: String,
        bodyCode: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "PreservedBoxScreen.kt",
            """
            package test
            import androidx.compose.foundation.background
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.Row
            import androidx.compose.foundation.layout.fillMaxSize
            import androidx.compose.foundation.layout.height
            import androidx.compose.material3.DropdownMenu
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.unit.dp

            @Composable
            fun PreservedBoxScreen(open: Boolean) {
                $bodyCode
            }
            """
        )

        val box = assertIs<ContainerNode>(root)
        assertEquals("Box", box.name)
        assertEquals(LayoutDirection.STACK, box.direction.knownValue())
    }

    /**
     * Verifies that `Modifier.menuAnchor(...)` is treated as layout-neutral so following sizing
     * modifiers such as `fillMaxWidth()` are preserved.
     */
    @Test
    fun `preserves fillMaxWidth after Modifier menuAnchor`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(
            tempDir,
            "DropdownAnchorScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.fillMaxWidth
            import androidx.compose.material3.OutlinedTextField
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier

            @Composable
            fun DropdownAnchorScreen() {
                OutlinedTextField(
                    value = "",
                    onValueChange = {},
                    modifier = Modifier.menuAnchor().fillMaxWidth()
                )
            }
            """
        )

        val field = assertIs<ContainerNode>(root)
        assertEquals(IrValue.Known(SizingRule.FILL(IrValue.Known(1f))), field.constraints.horizontal)
    }

    /**
     * Verifies that a composable call annotated with `@Suppress` is still extracted into IR.
     */
    @Test
    fun `extracts composable call annotated with Suppress`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val root = psi.createAndTransform(
            tempDir,
            "AnnotatedCallScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun AnnotatedCallScreen() {
                Column {
                    @Suppress("DEPRECATION")
                    Text("Visible")
                }
            }
            """
        )

        val column = assertIs<ContainerNode>(root)
        val text = assertIs<TextNode>(column.children.single())
        assertEquals("Visible", text.text)
    }

    /**
     * Verifies that a 48dp vector drawable inside `IconButton` is read from `res/drawable` and
     * capped at Material 3's 40dp icon button surface.
     */
    @Test
    fun `caps 48dp drawable Icon inside IconButton to 40dp`(psi: PsiTestEnvironment, @TempDir tempDir: Path) {
        val drawableFile = tempDir.resolve("app/src/main/res/drawable/ic_back.xml")
        Files.createDirectories(drawableFile.parent)
        Files.writeString(
            drawableFile,
            """<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="48dp" android:height="48dp" />"""
        )
        val screenFile = tempDir.resolve("app/src/main/java/test/TopBarScreen.kt")
        Files.createDirectories(screenFile.parent)
        Files.writeString(
            screenFile,
            """
            package test
            import androidx.compose.material3.Icon
            import androidx.compose.material3.IconButton
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.res.painterResource

            @Composable
            fun TopBarScreen() {
                IconButton(onClick = {}) {
                    Icon(painter = painterResource(R.drawable.ic_back), contentDescription = null)
                }
            }
            """.trimIndent()
        )

        val parsed = psi.parser.parseFile(screenFile)
        val root = psi.transformer.transform(parsed, psi.resolver.resolve(parsed), material3 = TEST_MATERIAL3)
        val button = assertIs<ContainerNode>(root)
        val icon = assertIs<LeafNode>(button.children.single())
        assertEquals(IrValue.Known(SizingRule.FIXED(40f)), icon.constraints.horizontal)
        assertEquals(IrValue.Known(SizingRule.FIXED(40f)), icon.constraints.vertical)
    }
}
