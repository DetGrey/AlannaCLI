package alanna.core.ir

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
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
    fun `ChoiceNode preserves complex nested container hierarchies in branches`() {
        val containerBranch = ContainerNode(
            direction = LayoutDirection.VERTICAL,
            children = listOf(IrTestFixtures.sampleText("Inside Container Branch"))
        )
        val leafBranch = IrTestFixtures.sampleLeaf(name = "AlternativeLeaf")
        val choice = ChoiceNode(
            branches = listOf(containerBranch, leafBranch)
        )

        val jsonOutput = json.encodeToString<LayoutNode>(choice)
        val deserialized = json.decodeFromString<LayoutNode>(jsonOutput)

        assertEquals(choice, deserialized)
        assertIs<ChoiceNode>(deserialized)
        assertEquals(2, deserialized.branches.size)
        assertIs<ContainerNode>(deserialized.branches[0])
        assertIs<LeafNode>(deserialized.branches[1])
    }

    @Test
    fun `LeafNode with LeafKind IMAGE preserves kind and isImage helper across serialization`() {
        val imageLeaf = LeafNode(kind = LeafKind.IMAGE, name = "HeroBanner")
        val jsonOutput = json.encodeToString<LayoutNode>(imageLeaf)
        assertTrue(jsonOutput.contains("\"type\": \"leaf\""))
        assertTrue(jsonOutput.contains("\"kind\": \"IMAGE\""))

        val deserialized = json.decodeFromString<LayoutNode>(jsonOutput)
        assertEquals(imageLeaf, deserialized)
        assertIs<LeafNode>(deserialized)
        assertEquals(LeafKind.IMAGE, deserialized.kind)
        assertTrue(deserialized.isImage)
    }
}
