package alanna.core.ir

/**
 * Reusable test fixtures and canonical benchmark models for :core-ir testing.
 * Includes TC-01 Top Navigation Bar from A.21 Section 4.3.2.
 */
object IrTestFixtures {

    /**
     * Canonical TC-01 benchmark component (Top Navigation Bar, Discover 1:46).
     */
    val tc01TopNavigationBar: ContainerNode = ContainerNode(
        id = "1:46",
        name = "Top Navigation Bar",
        direction = IrValue.Known(LayoutDirection.HORIZONTAL),
        spacing = IrValue.Known(Spacing.Uniform(127f)),
        alignment = Alignment(
            primary = IrValue.Known(PrimaryAlignment.SPACE_BETWEEN),
            counter = IrValue.Known(CounterAlignment.CENTER)
        ),
        constraints = SizingConstraints(
            horizontal = IrValue.Known(SizingRule.FILL(fraction = IrValue.Known(1f))),
            vertical = IrValue.Known(SizingRule.FIXED(44f))
        ),
        children = listOf(
            TextNode(
                name = "Choose Your Bike Title",
                text = "Choose Your Bike",
                fontSizeSp = IrValue.Known(24f),
                fontWeight = IrValue.Known(700),
                color = IrValue.Known(ColorValue.Literal("#FF1E293B")),
                sourceLocation = SourceLocation(
                    file = "DiscoverScreen.kt",
                    line = 42,
                    column = 9
                )
            ),
            ContainerNode(
                name = "SearchButtonContainer",
                direction = IrValue.Known(LayoutDirection.STACK),
                constraints = SizingConstraints(
                    horizontal = IrValue.Known(SizingRule.FIXED(44f)),
                    vertical = IrValue.Known(SizingRule.FIXED(44f))
                ),
                style = StyleProperties(
                    cornerRadius = IrValue.Known(CornerRadius.all(10f))
                ),
                children = listOf(
                    LeafNode(
                        name = "SearchIcon",
                        kind = LeafKind.ICON
                    )
                )
            )
        )
    )

    /**
     * Creates a text node with configurable typography for IR tests.
     */
    fun sampleText(
        text: String = "Sample Text",
        fontSizeSp: Float = 16f,
        fontWeight: Int = 400,
        color: ColorValue? = null
    ): TextNode = TextNode(
        text = text,
        fontSizeSp = IrValue.Known(fontSizeSp),
        fontWeight = IrValue.Known(fontWeight),
        color = color?.let { IrValue.Known(it) } ?: IrValue.Absent
    )

    /**
     * Creates a leaf node of the requested kind for IR tests.
     */
    fun sampleLeaf(
        name: String = "SampleIcon",
        kind: LeafKind = LeafKind.ICON
    ): LeafNode = LeafNode(
        name = name,
        kind = kind
    )

    /**
     * Creates a choice node from the supplied branch children.
     */
    fun sampleChoice(
        branches: List<ChoiceBranch> = listOf(
            ChoiceBranch(listOf(sampleText("Branch A"))),
            ChoiceBranch(listOf(sampleText("Branch B")))
        )
    ): ChoiceNode = ChoiceNode(
        branches = branches
    )
}
