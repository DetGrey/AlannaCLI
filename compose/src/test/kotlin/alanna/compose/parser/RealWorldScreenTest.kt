package alanna.compose.parser

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.compose.testutils.TEST_MATERIAL3
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.DimensionValue
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingEdge
import alanna.core.ir.PaddingValues
import alanna.core.ir.RepeatNode
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Integration tests that transform whole screens from real projects.
 */
@ExtendWith(PsiTestExtension::class)
class RealWorldScreenTest {

    /**
     * Checks that the transformer transforms real-world LifeTogether FamilyScreen extracting full hierarchy across wrappers and loops.
     */
    @Test
    fun `transforms real-world LifeTogether FamilyScreen extracting full hierarchy across wrappers and loops`(
        psi: PsiTestEnvironment
    ) {
        val lifetogetherPath = realWorldScreen("lt_family.kt")
        val parsed = psi.parser.parseFile(lifetogetherPath)
        val resolution = psi.resolver.resolve(parsed, overrideTargetName = "FamilyScreen")

        val transformer = ComposeIrTransformer()
        val root = transformer.transform(parsed, resolution, material3 = TEST_MATERIAL3)

        // Root is Scaffold container
        val scaffoldContainer = assertIs<ContainerNode>(root)
        assertTrue(scaffoldContainer.children.isNotEmpty())

        // Find the topBar (AppTopBar)
        val topBar = scaffoldContainer.children.first()
        assertIs<LeafNode>(topBar)
        assertEquals("AppTopBar", topBar.name)

        // Content contains the LazyColumn (unwrapped from AnimatedLoadingContent) and the dialog ChoiceNode
        val bodyContent = scaffoldContainer.children.drop(1)
        assertTrue(bodyContent.size >= 2)

        val lazyColumn = assertIs<ContainerNode>(bodyContent.first())
        assertEquals(LayoutDirection.VERTICAL, lazyColumn.direction.knownValue())
        assertEquals("LazyColumn", lazyColumn.name)

        // LazyColumn contains 2 items: the main content Column and the bottom Spacer
        assertEquals(2, lazyColumn.children.size)
        val mainColumn = assertIs<ContainerNode>(lazyColumn.children.first())
        assertEquals(LayoutDirection.VERTICAL, mainColumn.direction.knownValue())

        // Main Column contains Box, inlined FamilyTogetherSinceRow, TextHeadingMedium, members.forEach ProfileDetails, Spacers, and SettingsItems
        assertTrue(mainColumn.children.size >= 5)

        // Find image Box and verify the directional token (top = LifeTogetherTokens.spacing.medium). It comes
        // before `.clip(...)` and `.background(...)`, so it is the box's margin.
        val centerBox = assertIs<ContainerNode>(mainColumn.children.first())
        val topEndBox = assertIs<ContainerNode>(centerBox.children.first())
        val imageBox = assertIs<ContainerNode>(topEndBox.children.first())
        val imageMargin = assertIs<PaddingValues>(imageBox.margin.knownValue())
        assertEquals(0f, imageMargin.topDp)
        val topPaddingToken = assertIs<DimensionValue.TokenRef>(
            imageMargin.contributions.getValue(PaddingEdge.TOP).single().knownValue()
        )
        assertEquals("medium", topPaddingToken.name)
        assertEquals(16f, topPaddingToken.suggestedDp)

        // Dialog handling is extracted as a ChoiceNode
        val dialogChoice = assertIs<ChoiceNode>(bodyContent[1])
        assertTrue(dialogChoice.branches.isNotEmpty())
    }

    /**
     * Checks that the transformer transforms real-world LifeTogether SettingsScreen preserving the optional admin section in LazyColumn.
     */
    @Test
    fun `transforms real-world LifeTogether SettingsScreen preserving optional admin section in LazyColumn`(
        psi: PsiTestEnvironment
    ) {
        val settingsPath = realWorldScreen("lt_settings.kt")
        val parsed = psi.parser.parseFile(settingsPath)
        val resolution = psi.resolver.resolve(parsed, overrideTargetName = "SettingsScreen")

        val transformer = ComposeIrTransformer()
        val root = transformer.transform(parsed, resolution, material3 = TEST_MATERIAL3)

        // Root is synthetic vertical Container wrapping Scaffold and ActionSheet ChoiceNode
        val rootContainer = assertIs<ContainerNode>(root)
        val scaffold = assertIs<ContainerNode>(rootContainer.children.first())

        // TopBar is AppTopBar
        val topBar = scaffold.children.first()
        assertIs<LeafNode>(topBar)
        assertEquals("AppTopBar", topBar.name)

        // LazyColumn is unwrapped from AnimatedLoadingContent in content lambda
        val lazyColumn = assertIs<ContainerNode>(scaffold.children[1])
        assertEquals("LazyColumn", lazyColumn.name)
        assertEquals(LayoutDirection.VERTICAL, lazyColumn.direction.knownValue())

        // LazyColumn outer padding preserves small token across all edges alongside innerPadding parameter
        val lazyPadding = assertIs<PaddingValues>(lazyColumn.padding.knownValue())
        assertEquals(0f, lazyPadding.topDp)
        assertEquals(0f, lazyPadding.bottomDp)
        assertEquals(0f, lazyPadding.startDp)
        assertEquals(0f, lazyPadding.endDp)
        for (edge in listOf(PaddingEdge.TOP, PaddingEdge.BOTTOM, PaddingEdge.START, PaddingEdge.END)) {
            val edgeContributions = lazyPadding.contributions.getValue(edge)
            assertTrue(edgeContributions.any { it is IrValue.Unknown })
            val token = assertIs<DimensionValue.TokenRef>(
                edgeContributions.last().knownValue()
            )
            assertEquals("small", token.name)
            assertEquals(8f, token.suggestedDp)
        }

        // LazyColumn scrollContentInsets preserves bottom token from contentPadding = PaddingValues(...)
        val scrollInsets = assertIs<PaddingValues>(lazyColumn.scrollContentInsets.knownValue())
        assertEquals(0f, scrollInsets.bottomDp)
        val bottomInsetToken = assertIs<DimensionValue.TokenRef>(
            scrollInsets.contributions.getValue(PaddingEdge.BOTTOM).single().knownValue()
        )
        assertEquals("bottomInsetMedium", bottomInsetToken.name)

        // LazyColumn contains 3 sections: profile/family, admin (conditional), and about
        assertEquals(3, lazyColumn.children.size)

        // Section 0: Profile/Family settings (non-optional)
        val profileSection = assertIs<ContainerNode>(lazyColumn.children[0])
        assertFalse(profileSection.isOptional)

        // Section 1: Admin section from `if (content.isAdmin) { item { Column { ... } } }`
        val adminSection = assertIs<ContainerNode>(lazyColumn.children[1])
        assertTrue(adminSection.isOptional)
        assertEquals("Column", adminSection.name)
        val adminHeading = assertIs<LeafNode>(adminSection.children[0])
        assertEquals("TextHeadingMedium", adminHeading.name)

        // Section 2: About / version / User ID section (non-optional)
        val aboutSection = assertIs<ContainerNode>(lazyColumn.children[2])
        assertFalse(aboutSection.isOptional)
    }

    /**
     * Checks that the transformer transforms real-world LifeTogether SignupScreen extracting symmetric vertical padding tokens.
     */
    @Test
    fun `transforms real-world LifeTogether SignupScreen extracting symmetric vertical padding tokens`(
        psi: PsiTestEnvironment
    ) {
        val signupPath = realWorldScreen("lt_signup.kt")
        val parsed = psi.parser.parseFile(signupPath)
        val resolution = psi.resolver.resolve(parsed, overrideTargetName = "SignupScreen")

        val transformer = ComposeIrTransformer()
        val root = transformer.transform(parsed, resolution, material3 = TEST_MATERIAL3)

        // Root is Scaffold
        val scaffold = assertIs<ContainerNode>(root)
        val topBar = scaffold.children.first()
        assertIs<LeafNode>(topBar)
        assertEquals("AppTopBar", topBar.name)

        val lazyColumn = assertIs<ContainerNode>(scaffold.children[1])
        assertEquals("LazyColumn", lazyColumn.name)

        // LazyColumn contains 1 item: the form Column
        val formColumn = assertIs<ContainerNode>(lazyColumn.children.single())
        assertEquals("Column", formColumn.name)

        val formPadding = assertIs<PaddingValues>(formColumn.padding.knownValue())
        assertEquals(0f, formPadding.topDp)
        assertEquals(0f, formPadding.bottomDp)
        assertEquals(0f, formPadding.startDp)
        assertEquals(0f, formPadding.endDp)

        for (edge in listOf(PaddingEdge.TOP, PaddingEdge.BOTTOM)) {
            val token = assertIs<DimensionValue.TokenRef>(
                formPadding.contributions.getValue(edge).single().knownValue()
            )
            assertEquals("xLarge", token.name)
            assertEquals(32f, token.suggestedDp)
        }
    }

    /**
     * Checks that the transformer transforms real-world a-bookshelf BookshelfScreen preserving conditional and choice lazy items in original order.
     */
    @Test
    fun `transforms real-world a-bookshelf BookshelfScreen preserving conditional and choice lazy items in original order`(
        psi: PsiTestEnvironment
    ) {
        val bookshelfPath = realWorldScreen("ab_bookshelf.kt")
        val parsed = psi.parser.parseFile(bookshelfPath)
        val resolution = psi.resolver.resolve(parsed, overrideTargetName = "BookshelfScreen")

        val transformer = ComposeIrTransformer()
        val root = transformer.transform(parsed, resolution, material3 = TEST_MATERIAL3)

        // Root is synthetic vertical Container wrapping LazyColumn and BookshelfFilterSheet
        val rootContainer = assertIs<ContainerNode>(root)
        assertEquals(LayoutDirection.VERTICAL, rootContainer.direction.knownValue())
        assertEquals(2, rootContainer.children.size)

        // LazyColumn unwrapped from MainScreenContainer
        val lazyColumn = assertIs<ContainerNode>(rootContainer.children[0])
        assertEquals("LazyColumn", lazyColumn.name)
        assertEquals(LayoutDirection.VERTICAL, lazyColumn.direction.knownValue())

        // LazyColumn contains 7 items in original declaration order
        assertEquals(7, lazyColumn.children.size)

        // 0: PageHeader (item, non-optional)
        val pageHeader = assertIs<LeafNode>(lazyColumn.children[0])
        assertEquals("PageHeader", pageHeader.name)
        assertFalse(pageHeader.isOptional)

        // 1: SearchAndFiltersBar (item, non-optional)
        val searchBar = assertIs<LeafNode>(lazyColumn.children[1])
        assertEquals("SearchAndFiltersBar", searchBar.name)
        assertFalse(searchBar.isOptional)

        // 2: WaitingUpdateSection (conditional item without else -> isOptional)
        val waitingSection = assertIs<LeafNode>(lazyColumn.children[2])
        assertEquals("WaitingUpdateSection", waitingSection.name)
        assertTrue(waitingSection.isOptional)

        // 3: Loading Box (conditional item without else -> isOptional)
        val loadingBox = assertIs<ContainerNode>(lazyColumn.children[3])
        assertEquals("Box", loadingBox.name)
        assertTrue(loadingBox.isOptional)

        // 4: Books found count (conditional item without else -> isOptional)
        val countText = assertIs<TextNode>(lazyColumn.children[4])
        assertTrue(countText.isOptional)

        // 5: Choice between empty state Box and BookCard template (if-else -> ChoiceNode)
        val booksChoice = assertIs<ChoiceNode>(lazyColumn.children[5])
        assertFalse(booksChoice.isOptional)
        assertEquals(2, booksChoice.branches.size)

        val emptyBox = assertIs<ContainerNode>(booksChoice.branches[0].nodes.single())
        assertEquals("Box", emptyBox.name)

        val repeatNode = assertIs<RepeatNode>(booksChoice.branches[1].nodes.single())
        assertIs<IrValue.Unknown>(repeatNode.count)
        val bookCard = assertIs<LeafNode>(repeatNode.nodes.single())
        assertEquals("BookCard", bookCard.name)

        // 6: PaginationRow (conditional item without else -> isOptional)
        val pagination = assertIs<LeafNode>(lazyColumn.children[6])
        assertEquals("PaginationRow", pagination.name)
        assertTrue(pagination.isOptional)

        // BookshelfFilterSheet outside the LazyColumn
        val filterSheet = assertIs<LeafNode>(rootContainer.children[1])
        assertEquals("BookshelfFilterSheet", filterSheet.name)
        assertTrue(filterSheet.isOptional)
    }

    /**
     * Checks that the transformer transforms real-world a-bookshelf BookDetailScreen preserving repeats in FlowRow and stats grid.
     */
    @Test
    fun `transforms real-world a-bookshelf BookDetailScreen preserving repeats in FlowRow and stats grid`(
        psi: PsiTestEnvironment
    ) {
        val detailPath = realWorldScreen("ab_bookdetails.kt")
        val parsed = psi.parser.parseFile(detailPath)
        val resolution = psi.resolver.resolve(parsed, overrideTargetName = "BookDetailScreen")

        val transformer = ComposeIrTransformer()
        val root = transformer.transform(parsed, resolution, material3 = TEST_MATERIAL3)

        fun findNodes(node: LayoutNode, predicate: (LayoutNode) -> Boolean): List<LayoutNode> {
            val result = mutableListOf<LayoutNode>()
            if (predicate(node)) result.add(node)
            when (node) {
                is ContainerNode -> result.addAll(node.children.flatMap { findNodes(it, predicate) })
                is ChoiceNode -> result.addAll(node.branches.flatMap { branch -> branch.nodes.flatMap { findNodes(it, predicate) } })
                is RepeatNode -> result.addAll(node.nodes.flatMap { findNodes(it, predicate) })
                else -> {}
            }
            return result
        }

        val allRepeats = findNodes(root) { it is RepeatNode }.filterIsInstance<RepeatNode>()
        assertTrue(allRepeats.isNotEmpty())

        // 1. Genres FlowRow repeat containing SuggestionChip template
        val genresRepeat = allRepeats.first { repeat ->
            repeat.nodes.any { child ->
                (child is ContainerNode && child.name == "SuggestionChip") ||
                    (child is LeafNode && child.name == "SuggestionChip")
            }
        }
        assertIs<IrValue.Unknown>(genresRepeat.count)
        assertEquals(1, genresRepeat.nodes.size)

        // 2. Stats grid for-loop repeat containing Row template
        val statsGridRepeat = allRepeats.first { repeat ->
            repeat.nodes.any { child ->
                child is ContainerNode && (child.name == "Row" || child.direction.knownValue() == LayoutDirection.HORIZONTAL)
            }
        }
        assertIs<IrValue.Unknown>(statsGridRepeat.count)
        assertEquals(1, statsGridRepeat.nodes.size)
        val statRow = assertIs<ContainerNode>(statsGridRepeat.nodes.single())
        assertTrue(statRow.children.isNotEmpty())
    }
}

/**
 * Resolves a real-world Compose screen stored in `src/test/resources/realworld/`.
 *
 * @param fileName file name of the screen, e.g. `lt_family.kt`.
 * @return path to the screen on the test classpath.
 */
private fun realWorldScreen(fileName: String): Path {
    val resource = requireNotNull(RealWorldScreenTest::class.java.getResource("/realworld/$fileName")) {
        "Missing test resource realworld/$fileName"
    }
    return Path.of(resource.toURI())
}
