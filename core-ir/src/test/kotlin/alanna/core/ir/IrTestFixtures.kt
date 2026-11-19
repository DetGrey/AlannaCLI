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
        direction = LayoutDirection.HORIZONTAL,
        spacing = Spacing.Uniform(127f),
        alignment = Alignment(
            primary = PrimaryAlignment.SPACE_BETWEEN,
            counter = CounterAlignment.CENTER
        ),
        constraints = SizingConstraints(
            horizontal = SizingRule.FILL(weight = 1f),
            vertical = SizingRule.FIXED(44f)
        ),
        children = listOf(
            TextNode(
                name = "Choose Your Bike Title",
                text = "Choose Your Bike",
                fontSizeSp = 24f,
                fontWeight = 700,
                color = ColorValue.Literal("#FF1E293B"),
                sourceLocation = SourceLocation(
                    file = "DiscoverScreen.kt",
                    line = 42,
                    column = 9
                )
            ),
            ContainerNode(
                name = "SearchButtonContainer",
                direction = LayoutDirection.STACK,
                constraints = SizingConstraints(
                    horizontal = SizingRule.FIXED(44f),
                    vertical = SizingRule.FIXED(44f)
                ),
                style = StyleProperties(
                    cornerRadius = CornerRadius.all(10f)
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

    fun sampleText(
        text: String = "Sample Text",
        fontSizeSp: Float = 16f,
        fontWeight: Int = 400,
        color: ColorValue? = null
    ): TextNode = TextNode(
        text = text,
        fontSizeSp = fontSizeSp,
        fontWeight = fontWeight,
        color = color
    )

    fun sampleLeaf(
        name: String = "SampleIcon",
        kind: LeafKind = LeafKind.ICON
    ): LeafNode = LeafNode(
        name = name,
        kind = kind
    )

    fun sampleChoice(
        branches: List<ChoiceBranch> = listOf(
            ChoiceBranch(listOf(sampleText("Branch A"))),
            ChoiceBranch(listOf(sampleText("Branch B")))
        )
    ): ChoiceNode = ChoiceNode(
        branches = branches
    )
}
