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
    fun `writes flow limits as objects and omits a limit that was not declared`() {
        val flow = FlowLayout(lineSpacing = Spacing.Uniform(4f), lineArrangement = null, maxLines = FlowLimit(null))
        val node = ContainerNode(direction = LayoutDirection.HORIZONTAL, flow = flow)
        val encoded = json.encodeToString<LayoutNode>(node)
        val expected = """
            {"type":"container","direction":"HORIZONTAL","flow":{
              "lineSpacing":{"type":"uniform","valueDp":4.0},"lineArrangement":null,"maxLines":{"value":null}
            }}
        """.trimIndent()

        assertEquals(json.parseToJsonElement(expected), json.parseToJsonElement(encoded))
        assertEquals(node, json.decodeFromString<LayoutNode>(encoded))
    }

    @Test
    fun `serializes a declared weight with both arguments even when one is unknown`() {
        val constraints = SizingConstraints(weight = LayoutWeight(value = null, fill = false))
        val expected = """{"weight":{"value":null,"fill":false}}"""

        assertEquals(json.parseToJsonElement(expected), json.parseToJsonElement(json.encodeToString(constraints)))
        assertEquals(constraints, json.decodeFromString<SizingConstraints>(expected))
    }

    @Test
    fun `text typography preserves explicit unknown values and the legacy default weight`() {
        val unknown = TextNode(text = "saveChanges", fontSizeSp = null, fontWeight = null)
        val encoded = json.encodeToString<LayoutNode>(unknown)
        assertEquals(
            json.parseToJsonElement("""{"type":"text","text":"saveChanges","fontSizeSp":null,"fontWeight":null}"""),
            json.parseToJsonElement(encoded)
        )
        assertEquals(unknown, json.decodeFromString<LayoutNode>(encoded))

        // Old JSON that leaves out weight still reads as 400. Writing null means the weight is unknown.
        val legacy = json.decodeFromString<LayoutNode>("""{"type":"text","text":"Save","fontSizeSp":14.0}""")
        assertEquals(400, assertIs<TextNode>(legacy).fontWeight)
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
        val wire = """
            {"type":"choice","branches":[
              {"nodes":[{"type":"text","text":"Heading","fontSizeSp":14.0},
                        {"type":"text","text":"Form","fontSizeSp":14.0}]},
              {"nodes":[]}
            ]}
        """.trimIndent()
        val expected = IrTestFixtures.sampleChoice(
            listOf(
                ChoiceBranch(listOf(TextNode("Heading", 14f), TextNode("Form", 14f))),
                ChoiceBranch(emptyList())
            )
        )

        assertEquals(expected, json.decodeFromString<LayoutNode>(wire))
        assertEquals(json.parseToJsonElement(wire), json.parseToJsonElement(json.encodeToString<LayoutNode>(expected)))
    }

    @Test
    fun `ChoiceNode preserves complex nested container hierarchies in branches`() {
        val containerBranch = ContainerNode(
            direction = LayoutDirection.VERTICAL,
            children = listOf(IrTestFixtures.sampleText("Inside Container Branch"))
        )
        val leafBranch = IrTestFixtures.sampleLeaf(name = "AlternativeLeaf")
        val choice = ChoiceNode(
            branches = listOf(ChoiceBranch(listOf(containerBranch)), ChoiceBranch(listOf(leafBranch)))
        )

        val jsonOutput = json.encodeToString<LayoutNode>(choice)
        val deserialized = json.decodeFromString<LayoutNode>(jsonOutput)

        assertEquals(choice, deserialized)
        assertIs<ChoiceNode>(deserialized)
        assertEquals(2, deserialized.branches.size)
        assertIs<ContainerNode>(deserialized.branches[0].nodes.single())
        assertIs<LeafNode>(deserialized.branches[1].nodes.single())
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
