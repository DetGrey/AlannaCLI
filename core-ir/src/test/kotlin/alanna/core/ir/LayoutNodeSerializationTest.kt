package alanna.core.ir

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LayoutNodeSerializationTest {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    @Test
    fun `TC-01 Top Navigation Bar benchmark round-trip preserves complete hierarchy and polymorphism`() {
        val root: LayoutNode = IrTestFixtures.tc01TopNavigationBar

        // 1. Serialize canonical TC-01 benchmark to JSON
        val jsonOutput = json.encodeToString(root)

        // 2. Verify polymorphic type discriminators in JSON output
        assertTrue(jsonOutput.contains("\"type\": \"container\""))
        assertTrue(jsonOutput.contains("\"type\": \"text\""))
        assertTrue(jsonOutput.contains("\"type\": \"leaf\""))
        assertTrue(jsonOutput.contains("Choose Your Bike"))
        assertTrue(jsonOutput.contains("SearchIcon"))

        // 3. Round-trip deserialization
        val deserialized = json.decodeFromString<LayoutNode>(jsonOutput)
        assertEquals(root, deserialized)

        // 4. Verify deep tree hierarchy and types
        assertIs<ContainerNode>(deserialized)
        assertEquals("1:46", deserialized.id)
        assertEquals("Top Navigation Bar", deserialized.name)
        assertEquals(2, deserialized.children.size)

        val titleChild = deserialized.children[0]
        assertIs<TextNode>(titleChild)
        assertEquals("Choose Your Bike", titleChild.text)
        assertEquals(24f, titleChild.fontSizeSp)
        assertEquals(700, titleChild.fontWeight)
        assertEquals("#FF1E293B", titleChild.color?.hexValue)
        assertEquals("DiscoverScreen.kt", titleChild.sourceLocation?.file)

        val searchButtonContainer = deserialized.children[1]
        assertIs<ContainerNode>(searchButtonContainer)
        assertEquals(LayoutDirection.STACK, searchButtonContainer.direction)
        assertEquals(1, searchButtonContainer.children.size)

        val searchIcon = searchButtonContainer.children[0]
        assertIs<LeafNode>(searchIcon)
        assertTrue(searchIcon.isIcon)
        assertEquals("SearchIcon", searchIcon.name)
    }

    @Test
    fun `ChoiceNode preserves conditional branches and branch order`() {
        val choice = IrTestFixtures.sampleChoice(
            branches = listOf(
                IrTestFixtures.sampleText(text = "Logged In", fontSizeSp = 14f),
                IrTestFixtures.sampleText(text = "Guest User", fontSizeSp = 14f)
            )
        )

        val jsonOutput = json.encodeToString<LayoutNode>(choice)
        assertTrue(jsonOutput.contains("\"type\": \"choice\""))

        val deserialized = json.decodeFromString<LayoutNode>(jsonOutput)
        assertEquals(choice, deserialized)
        assertIs<ChoiceNode>(deserialized)
        assertEquals(2, deserialized.branches.size)
        assertEquals("Logged In", (deserialized.branches[0] as TextNode).text)
        assertEquals("Guest User", (deserialized.branches[1] as TextNode).text)
    }

    @Test
    fun `immutability is guaranteed via copy semantics without mutating original instance`() {
        val original = IrTestFixtures.sampleText(
            text = "Immutable Original",
            fontSizeSp = 16f,
            fontWeight = 400
        )

        val modified = original.copy(
            text = "Modified Copy",
            fontSizeSp = 20f
        )

        // Original remains untouched
        assertEquals("Immutable Original", original.text)
        assertEquals(16f, original.fontSizeSp)

        // Modified instance reflects changes
        assertEquals("Modified Copy", modified.text)
        assertEquals(20f, modified.fontSizeSp)

        assertNotEquals(original, modified)
    }

    @Test
    fun `structural equality and hash code contracts hold on deep hierarchies`() {
        val tree1 = IrTestFixtures.tc01TopNavigationBar
        val tree2 = IrTestFixtures.tc01TopNavigationBar

        assertEquals(tree1, tree2)
        assertEquals(tree1.hashCode(), tree2.hashCode())

        val alteredTree = tree1.copy(id = "different-id")
        assertNotEquals(tree1, alteredTree)
        assertNotEquals(tree1.hashCode(), alteredTree.hashCode())
    }

    @Test
    fun `default values on nodes behave deterministically`() {
        val textNode = TextNode(text = "Default Test", fontSizeSp = 12f)
        assertEquals(400, textNode.fontWeight)
        assertEquals(TextAlign.START, textNode.textAlign)
        assertFalse(textNode.isOptional)
        assertNull(textNode.sourceLocation)
        assertEquals(SizingRule.HUG, textNode.constraints.horizontal)
        assertEquals(SizingRule.HUG, textNode.constraints.vertical)

        val leafNode = LeafNode(name = "Divider", isDivider = true)
        assertTrue(leafNode.isDivider)
        assertFalse(leafNode.isIcon)
        assertFalse(leafNode.isOptional)
        assertNull(leafNode.sourceLocation)
    }
}
