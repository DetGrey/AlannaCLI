package alanna.compose.parser.handlers

import alanna.compose.parser.material3.Material3Defaults
import alanna.compose.parser.material3.Material3Version
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * Unit tests for [StyledContainerHandler], verifying visual styling properties extraction
 * (`shape`, `border`, `colors`) on styled container composables.
 */
@ExtendWith(PsiTestExtension::class)
class StyledContainerHandlerTest {

    private val handler = StyledContainerHandler()

    /**
     * Checks that the handler transforms Card with RoundedCornerShape into ContainerNode with CornerRadius.
     */
    @Test
    fun `transforms Card with RoundedCornerShape into ContainerNode with CornerRadius`(
        psi: PsiTestEnvironment
    ) {
        val root = psi.handleCall(handler, "Card(shape = RoundedCornerShape(16.dp)) {}").single()

        val card = assertIs<ContainerNode>(root)
        assertEquals("Card", card.name)
        assertEquals(CornerRadius.all(16f), card.style.cornerRadius.knownValue())
    }

    /**
     * Checks that the handler styled cards apply default 12dp corner radius when shape parameter is omitted.
     */
    @ParameterizedTest(name = "default corner radius on {0} is 12dp")
    @ValueSource(strings = ["Card", "ElevatedCard", "OutlinedCard"])
    fun `styled cards apply default 12dp corner radius when shape parameter is omitted`(
        calleeName: String,
        psi: PsiTestEnvironment
    ) {
        val root = psi.handleCall(handler, "$calleeName {}").single()

        val card = assertIs<ContainerNode>(root)
        assertEquals(calleeName, card.name)
        assertEquals(CornerRadius.all(12f), card.style.cornerRadius.knownValue())
    }

    /**
     * Checks that the handler transforms OutlinedCard with the default border of 1dp `outlineVariant`,
     * also in Material 3 1.3, where outlined buttons and chips use `outline`.
     */
    @ParameterizedTest(name = "transforms OutlinedCard with default 1dp outlineVariant border in Material 3 {0}")
    @ValueSource(strings = ["1.3", "1.4", "1.5"])
    fun `transforms OutlinedCard with default 1dp BorderStroke`(
        version: String,
        psi: PsiTestEnvironment
    ) {
        val material3 = Material3Defaults.forVersion(Material3Version.parse(version))

        val root = psi.handleCall(handler, "OutlinedCard {}", material3 = material3).single()

        val card = assertIs<ContainerNode>(root)
        assertEquals("OutlinedCard", card.name)
        assertNotNull(card.style.border.knownValue())
        assertEquals(1f, card.style.border.knownValue()?.widthDp?.knownValue())
        assertEquals(ColorValue.TokenRef("outlineVariant"), card.style.border.knownValue()?.color?.knownValue())
    }

    /**
     * Checks that the handler transforms Surface with color parameter into ContainerNode with BackgroundStyle Solid.
     */
    @Test
    fun `transforms Surface with color parameter into ContainerNode with BackgroundStyle Solid`(
        psi: PsiTestEnvironment
    ) {
        val root = psi.handleCall(handler, "Surface(color = Color.White) {}").single()

        val surface = assertIs<ContainerNode>(root)
        assertEquals("Surface", surface.name)
        val solid = assertIs<BackgroundStyle.Solid>((surface.style.background as IrValue.Known).value)
        assertNotNull(solid.color)
    }

    /**
     * Checks that every card and surface call gets the surface role.
     */
    @ParameterizedTest
    @ValueSource(strings = ["Card", "ElevatedCard", "OutlinedCard", "Surface"])
    fun `gives cards and surfaces the SURFACE role`(calleeName: String, psi: PsiTestEnvironment) {
        val container = assertIs<ContainerNode>(psi.handleCall(handler, "$calleeName {}").single())

        assertEquals(ContainerRole.SURFACE, container.role)
    }
}
