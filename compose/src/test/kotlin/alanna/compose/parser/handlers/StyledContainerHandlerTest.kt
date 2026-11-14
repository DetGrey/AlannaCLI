package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.BackgroundStyle
import alanna.core.ir.ColorValue
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path

/**
 * Unit tests for [StyledContainerHandler], verifying visual styling properties extraction
 * (`shape`, `border`, `colors`) on styled container composables.
 */
@ExtendWith(PsiTestExtension::class)
class StyledContainerHandlerTest {

    @Test
    fun `transforms Card with RoundedCornerShape into ContainerNode with CornerRadius`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "CardScreen.kt",
            """
            package test
            import androidx.compose.foundation.shape.RoundedCornerShape
            import androidx.compose.material3.Card
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.unit.dp

            @Composable
            fun CardScreen() {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Text("Inside Card")
                }
            }
            """
        )

        val card = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals("Card", card.name)
        assertEquals(CornerRadius.all(16f), card.style.cornerRadius)
    }

    @ParameterizedTest(name = "default corner radius on {0} is 12dp")
    @ValueSource(strings = ["Card", "ElevatedCard", "OutlinedCard"])
    fun `styled cards apply default 12dp corner radius when shape parameter is omitted`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}DefaultScreen.kt",
            """
            package test
            import androidx.compose.material3.$calleeName
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}DefaultScreen() {
                $calleeName {}
            }
            """
        )

        val card = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals(calleeName, card.name)
        assertEquals(CornerRadius.all(12f), card.style.cornerRadius)
    }

    @Test
    fun `transforms OutlinedCard with default 1dp BorderStroke`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "OutlinedCardScreen.kt",
            """
            package test
            import androidx.compose.material3.OutlinedCard
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun OutlinedCardScreen() {
                OutlinedCard {
                    Text("Outlined")
                }
            }
            """
        )

        val card = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals("OutlinedCard", card.name)
        assertNotNull(card.style.border)
        assertEquals(1f, card.style.border?.widthDp)
        assertEquals(ColorValue.TokenRef("outline"), card.style.border?.color)
    }

    @Test
    fun `transforms Surface with color parameter into ContainerNode with BackgroundStyle Solid`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "SurfaceScreen.kt",
            """
            package test
            import androidx.compose.material3.Surface
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.graphics.Color

            @Composable
            fun SurfaceScreen() {
                Surface(color = Color.White) {
                    Text("White Surface")
                }
            }
            """
        )

        val surface = assertInstanceOf(ContainerNode::class.java, root)
        assertEquals("Surface", surface.name)
        val solid = assertInstanceOf(BackgroundStyle.Solid::class.java, surface.style.background)
        assertNotNull(solid.color)
    }
}
