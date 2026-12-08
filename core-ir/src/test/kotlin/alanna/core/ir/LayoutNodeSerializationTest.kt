package alanna.core.ir

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class LayoutNodeSerializationTest {

    /**
     * Checks that contributions and known, absent, and unknown values survive either dump format.
     */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `round trips partially known layout and style`(verbose: Boolean) {
        val format = if (verbose) Json { encodeDefaults = true } else json
        val node = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
            spacing = IrValue.Known(Spacing.WithSpacers(IrValue.Unknown(), listOf(listOf(SpacerContribution(8f))))),
            padding = IrValue.Known(PaddingValues(topDp = 4f,
                contributions = mapOf(PaddingEdge.TOP to listOf(IrValue.Unknown())))),
            constraints = SizingConstraints(horizontal = IrValue.Known(SizingRule.FIXED(0f))),
            style = StyleProperties(border = IrValue.Known(BorderStroke(
                IrValue.Unknown(), IrValue.Known(ColorValue.Literal("#FFFF0000"))
            )))
        )
        val encoded = format.encodeToString<LayoutNode>(node)

        assertEquals(node, format.decodeFromString<LayoutNode>(encoded))
    }

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    /**
     * Checks that the IR serializer writes flow limits as an unknown marker and omits a limit that was not declared.
     */
    @Test
    fun `writes flow limits as an unknown marker and omits a limit that was not declared`() {
        val flow = FlowLayout(IrValue.Known(Spacing.Uniform(4f)), IrValue.Unknown(), maxLines = IrValue.Unknown())
        val node = ContainerNode(direction = IrValue.Known(LayoutDirection.HORIZONTAL), flow = flow)
        val encoded = json.encodeToString<LayoutNode>(node)
        val expected = """
            {"type":"container","direction":"HORIZONTAL","flow":{
              "lineSpacing":{"type":"uniform","valueDp":4.0},"lineArrangement":{"type":"unknown"},"maxLines":{"type":"unknown"}
            }}
        """.trimIndent()

        assertEquals(json.parseToJsonElement(expected), json.parseToJsonElement(encoded))
        assertEquals(node, json.decodeFromString<LayoutNode>(encoded))
    }

    /**
     * Checks that a container role is written as its enum name and read back, and that older IR without a role reads as `null`.
     */
    @Test
    fun `container role round trips and older IR without a role reads as null`() {
        val node = ContainerNode(direction = IrValue.Known(LayoutDirection.VERTICAL), role = ContainerRole.SCAFFOLD)
        val encoded = json.encodeToString<LayoutNode>(node)
        val older = json.decodeFromString<LayoutNode>("""{"type":"container","direction":"VERTICAL"}""")

        assertEquals("SCAFFOLD", json.parseToJsonElement(encoded).jsonObject["role"]?.jsonPrimitive?.content)
        assertEquals(node, json.decodeFromString<LayoutNode>(encoded))
        assertEquals(null, assertIs<ContainerNode>(older).role)
    }

    /**
     * Checks that the IR serializer serializes a declared weight with both arguments even when one is unknown.
     */
    @Test
    fun `serializes a declared weight with both arguments even when one is unknown`() {
        val constraints = SizingConstraints(weight = IrValue.Known(LayoutWeight(IrValue.Unknown(), IrValue.Known(false))))
        val expected = """{"weight":{"value":{"type":"unknown"},"fill":false}}"""

        assertEquals(json.parseToJsonElement(expected), json.parseToJsonElement(json.encodeToString(constraints)))
        assertEquals(constraints, json.decodeFromString<SizingConstraints>(expected))
    }

    /**
     * Checks that explicit unknown typography survives a round trip and omitted weight uses its documented default.
     */
    @Test
    fun `text typography preserves explicit unknown values and the legacy default weight`() {
        val unknown = TextNode(text = "saveChanges", fontSizeSp = IrValue.Unknown(), fontWeight = IrValue.Unknown())
        val encoded = json.encodeToString<LayoutNode>(unknown)
        assertEquals(
            json.parseToJsonElement("""{"type":"text","text":"saveChanges","fontSizeSp":{"type":"unknown"},"fontWeight":{"type":"unknown"}}"""),
            json.parseToJsonElement(encoded)
        )
        assertEquals(unknown, json.decodeFromString<LayoutNode>(encoded))

        // An omitted weight still reads as the documented default, 400.
        val legacy = json.decodeFromString<LayoutNode>("""{"type":"text","text":"Save","fontSizeSp":14.0}""")
        assertEquals(IrValue.Known(400), assertIs<TextNode>(legacy).fontWeight)
    }

    /**
     * Checks that the navigation bar benchmark round-trips with its hierarchy and node types intact.
     */
    @Test
    fun `Top Navigation Bar benchmark round-trip preserves complete hierarchy and polymorphism`() {
        val root: LayoutNode = IrTestFixtures.tc01TopNavigationBar

        // 1. Serialize canonical benchmark to JSON
        val jsonOutput = json.encodeToString(root)

        // 2. Round-trip deserialization
        val deserialized = json.decodeFromString<LayoutNode>(jsonOutput)
        assertEquals(root, deserialized)

        // 3. Verify deep tree hierarchy and types
        assertIs<ContainerNode>(deserialized)
        assertEquals("1:46", deserialized.id)
        assertEquals("Top Navigation Bar", deserialized.name)
        assertEquals(2, deserialized.children.size)

        val titleChild = deserialized.children[0]
        assertIs<TextNode>(titleChild)
        assertEquals("Choose Your Bike", titleChild.text)
        assertEquals(IrValue.Known(24f), titleChild.fontSizeSp)
        assertEquals(IrValue.Known(700), titleChild.fontWeight)
        assertEquals(IrValue.Known(ColorValue.Literal("#FF1E293B")), titleChild.color)
        assertEquals("DiscoverScreen.kt", titleChild.sourceLocation?.file)

        val searchButtonContainer = deserialized.children[1]
        assertIs<ContainerNode>(searchButtonContainer)
        assertEquals(IrValue.Known(LayoutDirection.STACK), searchButtonContainer.direction)
        assertEquals(1, searchButtonContainer.children.size)

        val searchIcon = searchButtonContainer.children[0]
        assertIs<LeafNode>(searchIcon)
        assertEquals(LeafKind.ICON, searchIcon.kind)
        assertEquals("SearchIcon", searchIcon.name)
    }

    /**
     * Checks that `ChoiceNode` preserves conditional branches and branch order.
     */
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
                ChoiceBranch(listOf(TextNode("Heading", IrValue.Known(14f)), TextNode("Form", IrValue.Known(14f)))),
                ChoiceBranch(emptyList())
            )
        )

        assertEquals(expected, json.decodeFromString<LayoutNode>(wire))
        assertEquals(json.parseToJsonElement(wire), json.parseToJsonElement(json.encodeToString<LayoutNode>(expected)))
    }

    /**
     * Checks that `ChoiceNode` preserves complex nested container hierarchies in branches.
     */
    @Test
    fun `ChoiceNode preserves complex nested container hierarchies in branches`() {
        val containerBranch = ContainerNode(
            direction = IrValue.Known(LayoutDirection.VERTICAL),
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

    /**
     * Checks that `LeafNode` with LeafKind IMAGE preserves kind across serialization.
     */
    @Test
    fun `LeafNode with LeafKind IMAGE preserves kind across serialization`() {
        val imageLeaf = LeafNode(kind = LeafKind.IMAGE, name = "HeroBanner")
        val jsonOutput = json.encodeToString<LayoutNode>(imageLeaf)
        val encodedObject = json.parseToJsonElement(jsonOutput).jsonObject
        assertEquals("leaf", encodedObject["type"]?.jsonPrimitive?.content)
        assertEquals("IMAGE", encodedObject["kind"]?.jsonPrimitive?.content)

        val deserialized = json.decodeFromString<LayoutNode>(jsonOutput)
        assertEquals(imageLeaf, deserialized)
        assertIs<LeafNode>(deserialized)
        assertEquals(LeafKind.IMAGE, deserialized.kind)
    }

    /**
     * Checks that `RepeatNode` preserves template hierarchy and distinguishes known count, zero count, and unknown count.
     */
    @ParameterizedTest(name = "RepeatNode round-trips with {0}")
    @ValueSource(strings = ["3", "0", "unknown"])
    fun `RepeatNode round-trips with distinct count states`(countVariant: String) {
        val count = when (countVariant) {
            "3" -> IrValue.Known(3)
            "0" -> IrValue.Known(0)
            else -> IrValue.Unknown("Dynamic collection size")
        }
        val templateChild = IrTestFixtures.sampleText("Repeated Item")
        val repeatNode = RepeatNode(
            nodes = listOf(templateChild),
            count = count
        )

        val encoded = json.encodeToString<LayoutNode>(repeatNode)
        assertEquals("repeat", json.parseToJsonElement(encoded).jsonObject["type"]?.jsonPrimitive?.content)

        val deserialized = json.decodeFromString<LayoutNode>(encoded)
        assertEquals(repeatNode, deserialized)
        assertIs<RepeatNode>(deserialized)
        assertEquals(count, deserialized.count)
        assertEquals(1, deserialized.nodes.size)
        assertIs<TextNode>(deserialized.nodes.single())
    }

    /**
     * Checks that ContainerNode with unknown direction round-trips and preserves its diagnostic reason.
     */
    @Test
    fun `container node preserves unknown direction and reason across serialization`() {
        val node = ContainerNode(
            direction = IrValue.Unknown("Figma container lacks Auto Layout direction"),
            spacing = IrValue.Absent,
            padding = IrValue.Absent
        )

        val encoded = json.encodeToString<LayoutNode>(node)
        val direction = json.parseToJsonElement(encoded).jsonObject["direction"]?.jsonObject
        assertEquals("unknown", direction?.get("type")?.jsonPrimitive?.content)
        assertEquals("Figma container lacks Auto Layout direction", direction?.get("reason")?.jsonPrimitive?.content)

        val deserialized = json.decodeFromString<LayoutNode>(encoded)
        assertEquals(node, deserialized)
        assertIs<ContainerNode>(deserialized)
        assertIs<IrValue.Unknown>(deserialized.direction)
        assertEquals("Figma container lacks Auto Layout direction", deserialized.direction.reason)
    }
}
