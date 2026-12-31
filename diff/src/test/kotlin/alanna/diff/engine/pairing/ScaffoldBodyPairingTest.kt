package alanna.diff.engine.pairing

import alanna.core.ir.ContainerNode
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.diff.engine.pairing.ChildAlignmentStep.MatchedPair
import alanna.diff.engine.pairing.ChildAlignmentStep.UnmatchedCompose
import alanna.diff.engine.pairing.ChildAlignmentStep.UnmatchedFigma
import alanna.diff.testutils.text
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** Tests [pairScaffoldBody] with a screen that has a paired top bar and content that is left over on both sides. */
class ScaffoldBodyPairingTest {

    @Test
    fun `pairs the only containers left as the content`() {
        val steps = listOf(BAR, UnmatchedFigma(CONTENT), UnmatchedCompose(BOX))

        assertEquals(listOf(BAR, MatchedPair(CONTENT, BOX)), pairScaffoldBody(steps))
    }

    /** A dialog lies on top of the screen and is not its content. */
    @Test
    fun `ignores overlays that are left over`() {
        val dialog = UnmatchedCompose(BOX.copy(isOverlay = true))
        val steps = listOf(UnmatchedFigma(CONTENT), UnmatchedCompose(BOX), dialog)

        assertEquals(listOf(MatchedPair(CONTENT, BOX), dialog), pairScaffoldBody(steps))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unclearContent")
    fun `keeps the steps when the content is not clear`(case: String, steps: List<ChildAlignmentStep>) {
        assertSame(steps, pairScaffoldBody(steps), case)
    }

    private companion object {
        private val CONTENT = container(LayoutDirection.VERTICAL)
        private val BOX = container(LayoutDirection.STACK)
        private val BAR = MatchedPair(container(LayoutDirection.HORIZONTAL), container(LayoutDirection.HORIZONTAL))

        private fun container(direction: LayoutDirection) =
            ContainerNode(IrValue.Known(direction), children = listOf(text("First"), text("Second")))

        @JvmStatic
        fun unclearContent(): List<Arguments> = listOf(
            arguments("two design layers", listOf(UnmatchedFigma(CONTENT), UnmatchedFigma(CONTENT), UnmatchedCompose(BOX))),
            arguments("two code containers", listOf(UnmatchedFigma(CONTENT), UnmatchedCompose(BOX), UnmatchedCompose(BOX))),
            arguments("text in the design", listOf(UnmatchedFigma(text("Hint")), UnmatchedCompose(BOX))),
            arguments("text in the code", listOf(UnmatchedFigma(CONTENT), UnmatchedCompose(text("Hint")))),
            arguments("optional container", listOf(UnmatchedFigma(CONTENT), UnmatchedCompose(BOX.copy(isOptional = true)))),
            arguments(
                "another direction",
                listOf(UnmatchedFigma(CONTENT), UnmatchedCompose(container(LayoutDirection.HORIZONTAL)))
            )
        )
    }
}
