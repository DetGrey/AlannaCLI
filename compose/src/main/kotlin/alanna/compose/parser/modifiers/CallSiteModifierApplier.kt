package alanna.compose.parser.modifiers

import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LayoutNode
import alanna.core.ir.LeafNode
import alanna.core.ir.PaddingValues
import alanna.core.ir.SizingConstraints
import alanna.core.ir.SourceLocation
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import alanna.core.ir.orElse

/**
 * Applies the modifiers written at a call site, such as `Modifier.padding(8.dp).weight(1f)`, to the
 * nodes that the called composable emits. Adds a padding wrapper where the padding cannot be stored
 * on the node itself, and keeps or drops transparent wrappers.
 */
internal object CallSiteModifierApplier {
    /**
     * Material Design components (buttons and chips) that are structurally rendered with two nested layers:
     * an outer interactive container shell (providing shape, surface background, and elevation) and an inner
     * layout content row. Used during tree normalization to align Compose AST with Figma master components.
     */
    private val TWO_LAYER_COMPONENTS: Set<String> = setOf(
        "Button",
        "ElevatedButton",
        "FilledTonalButton",
        "OutlinedButton",
        "TextButton",
        "FloatingActionButton",
        "SmallFloatingActionButton",
        "LargeFloatingActionButton",
        "ExtendedFloatingActionButton",
        "AssistChip",
        "FilterChip",
        "InputChip",
        "SuggestionChip"
    )

    /**
     * Rows that paint their own background and pad their content inside it. Padding from the call site lies outside
     * the background, e.g. `ListItem(Modifier.padding(horizontal = 8.dp))`, and is read as margin.
     */
    private val PAINTED_ROWS: Set<String> = setOf("ListItem")

    /**
     * Returns `true` when [modifierValues] carries visual decoration (background, border, or corner radius)
     * that defines an explicit visual container surface.
     *
     * @param modifierValues Parsed Compose modifier properties.
     * @return `true` if background, border, or corner radius is present.
     */
    internal fun hasVisualStyling(modifierValues: ModifierValues): Boolean =
        modifierValues.background != IrValue.Absent ||
            modifierValues.border != IrValue.Absent ||
            modifierValues.cornerRadius != IrValue.Absent

    /**
     * Transparently unwraps [children] from an animation or logical wrapper while preserving layout semantics:
     * forwards [modifierValues] directly onto a single child or each branch of an inner `ChoiceNode`, and keeps a
     * synthetic wrapper container only when multiple direct siblings share concrete visual styling or padding.
     *
     * @param wrapperName Composable name of the unwrapped wrapper, or `null` inside choice branches.
     * @param children Extracted IR children from the wrapper's content lambda.
     * @param modifierValues Parsed modifiers applied to the wrapper call.
     * @param location Source location of the wrapper call.
     * @return Transformed list of child nodes with modifiers applied.
     */
    internal fun unwrapTransparentWrapper(
        wrapperName: String?,
        children: List<LayoutNode>,
        modifierValues: ModifierValues,
        location: SourceLocation
    ): List<LayoutNode> {
        if (children.isEmpty()) return emptyList()
        if (children.size > 1 && (hasVisualStyling(modifierValues) || modifierValues.hasConcretePadding)) {
            val container = ContainerNode(
                direction = IrValue.Known(LayoutDirection.STACK),
                name = wrapperName,
                children = children,
                sourceLocation = location
            )
            return applyModifierToNodes(listOf(container), modifierValues, location)
        }
        return applyModifierToNodes(children, modifierValues, location)
    }

    /**
     * Applies the call's modifiers to the first emitted node.
     * Forwards modifiers into every non-empty choice branch and wraps leaves/two-layer controls that need outer padding.
     *
     * @param nodes Nodes emitted by the called composable or handler.
     * @param modifierValues Modifiers declared on the call site.
     * @param callLocation Source location of the call site.
     * @return Nodes with the call-site modifiers applied.
     */
    internal fun applyModifierToNodes(
        nodes: List<LayoutNode>,
        modifierValues: ModifierValues,
        callLocation: SourceLocation
    ): List<LayoutNode> {
        if (nodes.isEmpty() || modifierValues.isEmpty) return nodes

        val first = nodes.first()
        val rest = nodes.drop(1)

        if (first is ChoiceNode) return listOf(applyToBranches(first, modifierValues, callLocation)) + rest

        // Case 1: Two-Layer Hierarchy for Buttons and Chips with internal padding and outer Modifier.padding
        if (first is ContainerNode && first.name in TWO_LAYER_COMPONENTS
            && first.padding.knownValue()?.isZero != true &&
            (modifierValues.hasPadding || modifierValues.hasMargin)
        ) {
            return listOf(wrapWithModifierPadding(first, modifierValues, callLocation)) + rest
        }

        // Case 2: Option 1A - Synthetic Container Wrapping for LeafNode and TextNode with Modifier.padding
        // A text or leaf has no padding or margin of its own, e.g. `Text(Modifier.padding(8.dp).background(...))`.
        if ((first is LeafNode || first is TextNode) && (modifierValues.hasPadding || modifierValues.hasMargin)) {
            return listOf(wrapWithModifierPadding(first, modifierValues, callLocation)) + rest
        }

        // Case 3: Padding on a row that paints its own background lies outside the background.
        val values = if (first.name in PAINTED_ROWS) paddingAsMargin(modifierValues) else modifierValues
        return listOf(values.applyTo(first)) + rest
    }

    /**
     * Propagates wrapper/call-site modifiers (weight, padding, sizing, styling) to each non-empty branch so whichever
     * branch matches Figma keeps the layout and style of the original wrapper.
     */
    private fun applyToBranches(choice: ChoiceNode, modifiers: ModifierValues, location: SourceLocation): ChoiceNode =
        choice.copy(branches = choice.branches.map { branch ->
            if (branch.nodes.isEmpty()) {
                branch
            } else {
                branch.copy(nodes = unwrapTransparentWrapper(null, branch.nodes, modifiers, location))
            }
        })

    /** Returns [modifiers] with the padding as margin. Values that already have a margin are returned unchanged. */
    private fun paddingAsMargin(modifiers: ModifierValues): ModifierValues =
        if (!modifiers.hasPadding || modifiers.hasMargin) {
            modifiers
        } else {
            modifiers.copy(padding = PaddingValues(), margin = modifiers.padding, paddingLocations = emptyMap())
        }

    /**
     * Creates a stack for modifier padding and keeps layout weight on the wrapper seen by the parent.
     * Padding before the first background, border or clip becomes the stack's margin.
     */
    private fun wrapWithModifierPadding(
        child: LayoutNode,
        modifiers: ModifierValues,
        location: SourceLocation
    ): ContainerNode {
        // The parent lays out the padding wrapper, so it carries the weight and self-alignment for the child.
        val weight = modifiers.weight.orElse(child.constraints.weight)
        val selfAligned = modifiers.hasSelfAlignment || child.constraints.hasSelfAlignment
        val innerNode = modifiers.copy(padding = PaddingValues(), margin = PaddingValues(), hasSelfAlignment = false)
            .applyTo(child, keepWeight = false)
        return ContainerNode(
            direction = IrValue.Known(LayoutDirection.STACK),
            padding = IrValue.Known(modifiers.padding),
            margin = if (modifiers.hasMargin) IrValue.Known(modifiers.margin) else IrValue.Absent,
            children = listOf(innerNode),
            sourceLocation = location,
            constraints = SizingConstraints(weight = weight, hasSelfAlignment = selfAligned),
            isOptional = child.isOptional
        )
    }
}
