package alanna.compose.parser.values

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.IrValue
import org.jetbrains.kotlin.psi.KtExpression
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Unit tests for [ColorCopy], the shared rule for `.copy(alpha = ...)` on a colour.
 */
@ExtendWith(PsiTestExtension::class)
class ColorCopyTest {

    private fun PsiTestEnvironment.parseColor(code: String): KtExpression =
        parseCall("Text(color = $code)").valueArguments.single().getArgumentExpression()!!

    @ParameterizedTest
    @ValueSource(strings = ["blue.copy(alpha = 0.5f)", "blue.copy(0.5f)", "(blue.copy(alpha = 1f / 2f))"])
    fun `parses the new alpha and the colour before the copy`(code: String, psi: PsiTestEnvironment) {
        val copy = assertNotNull(ColorCopy.parse(psi.parseColor(code)))

        assertEquals("blue" to IrValue.Known(0.5f), copy.base.text to copy.alpha)
    }

    @Test
    fun `parses an alpha that is named in the code`(psi: PsiTestEnvironment) {
        val locals = mapOf("faded" to psi.parseColor("0.5f"))

        assertEquals(IrValue.Known(0.5f), ColorCopy.parse(psi.parseColor("blue.copy(alpha = faded)"), locals)?.alpha)
    }

    @Test
    fun `a copy without arguments keeps the colour`(psi: PsiTestEnvironment) {
        assertEquals("#FF0000FF", ColorCopy.parse(psi.parseColor("blue.copy()"))?.applyAlpha("#FF0000FF") { _, _ -> "changed" })
    }

    @ParameterizedTest
    @ValueSource(strings = ["blue.copy(alpha = 2f)", "blue.copy(alpha = fade())"])
    fun `an unreadable alpha is unknown but changes no other channel`(code: String, psi: PsiTestEnvironment) {
        val copy = assertNotNull(ColorCopy.parse(psi.parseColor(code)))

        assertIs<IrValue.Unknown>(copy.alpha)
        assertEquals(false, copy.changesOtherChannels)
    }

    @ParameterizedTest
    @ValueSource(strings = ["blue.copy(red = 1f)", "blue.copy(alpha = 0.5f, red = 1f)"])
    fun `a copy that sets another channel cannot be applied`(code: String, psi: PsiTestEnvironment) {
        val copy = assertNotNull(ColorCopy.parse(psi.parseColor(code)))

        assertEquals(true, copy.changesOtherChannels)
        assertNull(copy.applyAlpha("#FF0000FF") { _, _ -> "changed" })
    }

    @ParameterizedTest
    @ValueSource(strings = ["blue", "Palette.blue", "blue.darken(0.5f)"])
    fun `other colour expressions are no copies`(code: String, psi: PsiTestEnvironment) {
        assertNull(ColorCopy.parse(psi.parseColor(code)))
    }
}
