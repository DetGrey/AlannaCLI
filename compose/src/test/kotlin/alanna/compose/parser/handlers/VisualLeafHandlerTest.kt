package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.SizingRule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path

/**
 * Unit tests for [VisualLeafHandler], verifying transformation of visual leaf composables
 * and selection controls into canonical [LeafNode] IR representations.
 */
@ExtendWith(PsiTestExtension::class)
class VisualLeafHandlerTest {

    @ParameterizedTest(name = "transforms {0} into LeafNode with LeafKind {1}")
    @CsvSource(
        "Icon, ICON",
        "Image, IMAGE",
        "Spacer, SPACER",
        "Divider, DIVIDER",
        "HorizontalDivider, DIVIDER",
        "VerticalDivider, DIVIDER"
    )
    fun `transforms visual leaf composables into LeafNode with corresponding kind`(
        calleeName: String,
        expectedKind: LeafKind,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}Screen.kt",
            """
            package test
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}Screen() {
                $calleeName()
            }
            """
        )

        val leaf = assertInstanceOf(LeafNode::class.java, root)
        assertEquals(expectedKind, leaf.kind)
        assertEquals(calleeName, leaf.name)

        when (expectedKind) {
            LeafKind.ICON -> assertTrue(leaf.isIcon)
            LeafKind.IMAGE -> assertTrue(leaf.isImage)
            LeafKind.SPACER -> assertTrue(leaf.isSpacer)
            LeafKind.DIVIDER -> assertTrue(leaf.isDivider)
            else -> {}
        }
    }

    @ParameterizedTest(name = "transforms selection control {0} into LeafNode with fixed size {1}x{2}")
    @CsvSource(
        "Checkbox, 24.0, 24.0",
        "TriStateCheckbox, 24.0, 24.0",
        "RadioButton, 24.0, 24.0",
        "Switch, 52.0, 32.0"
    )
    fun `transforms selection controls into LeafNode with fixed sizing constraints`(
        calleeName: String,
        expectedWidth: Float,
        expectedHeight: Float,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}Screen.kt",
            """
            package test
            import androidx.compose.material3.$calleeName
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}Screen() {
                $calleeName()
            }
            """
        )

        val leaf = assertInstanceOf(LeafNode::class.java, root)
        assertEquals(LeafKind.ICON, leaf.kind)
        assertEquals(calleeName, leaf.name)
        assertEquals(SizingRule.FIXED(expectedWidth), leaf.constraints.horizontal)
        assertEquals(SizingRule.FIXED(expectedHeight), leaf.constraints.vertical)
    }
}
