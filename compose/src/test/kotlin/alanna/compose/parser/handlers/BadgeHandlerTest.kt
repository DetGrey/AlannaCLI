package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.Alignment
import alanna.core.ir.ContainerNode
import alanna.core.ir.CornerRadius
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafNode
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [BadgeHandler], verifying transformation of `BadgedBox` (stack container)
 * and `Badge` (pill/circular container) into canonical IR representations.
 */
@ExtendWith(PsiTestExtension::class)
class BadgeHandlerTest {

    /**
     * Checks that the handler transforms BadgedBox into STACK container with content and badge slot.
     */
    @Test
    fun `transforms BadgedBox into STACK container with content and badge slot`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "BadgedBoxScreen.kt",
            """
            package test
            import androidx.compose.material3.Badge
            import androidx.compose.material3.BadgedBox
            import androidx.compose.material3.Icon
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun BadgedBoxScreen() {
                BadgedBox(
                    badge = {
                        Badge {
                            Text("8")
                        }
                    }
                ) {
                    Icon()
                }
            }
            """
        )

        val badgedBox = assertIs<ContainerNode>(root)
        assertEquals("BadgedBox", badgedBox.name)
        assertEquals(LayoutDirection.STACK, badgedBox.direction.knownValue())
        assertEquals(2, badgedBox.children.size)

        // 1. Primary content: Icon
        val content = assertIs<LeafNode>(badgedBox.children[0])
        assertEquals("Icon", content.name)

        // 2. Overlay badge: Badge container
        val badge = assertIs<ContainerNode>(badgedBox.children[1])
        assertEquals("Badge", badge.name)
        assertEquals(LayoutDirection.HORIZONTAL, badge.direction.knownValue())
        assertEquals(Alignment(primary = IrValue.Known(PrimaryAlignment.CENTER), counter = IrValue.Known(CounterAlignment.CENTER)), badge.alignment)
        assertEquals(CornerRadius.Circular, badge.style.cornerRadius.knownValue())

        // Badge indicator text
        assertEquals(1, badge.children.size)
        val text = assertIs<TextNode>(badge.children[0])
        assertEquals("8", text.text)
    }

    /**
     * Checks that the handler handles empty Badge without indicator content.
     */
    @Test
    fun `handles empty Badge without indicator content`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "EmptyBadgeScreen.kt",
            """
            package test
            import androidx.compose.material3.Badge
            import androidx.compose.runtime.Composable

            @Composable
            fun EmptyBadgeScreen() {
                Badge()
            }
            """
        )

        val badge = assertIs<ContainerNode>(root)
        assertEquals("Badge", badge.name)
        assertTrue(badge.children.isEmpty())
        assertEquals(CornerRadius.Circular, badge.style.cornerRadius.knownValue())
    }

    /**
     * Checks that the handler transforms BadgedBox with only primary content when badge slot is omitted.
     */
    @Test
    fun `transforms BadgedBox with only primary content when badge slot is omitted`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ContentOnlyBadgedBoxScreen.kt",
            """
            package test
            import androidx.compose.material3.BadgedBox
            import androidx.compose.material3.Icon
            import androidx.compose.runtime.Composable

            @Composable
            fun ContentOnlyBadgedBoxScreen() {
                BadgedBox {
                    Icon()
                }
            }
            """
        )

        val badgedBox = assertIs<ContainerNode>(root)
        assertEquals("BadgedBox", badgedBox.name)
        assertEquals(LayoutDirection.STACK, badgedBox.direction.knownValue())
        assertEquals(1, badgedBox.children.size)

        val content = assertIs<LeafNode>(badgedBox.children[0])
        assertEquals("Icon", content.name)
    }
}
