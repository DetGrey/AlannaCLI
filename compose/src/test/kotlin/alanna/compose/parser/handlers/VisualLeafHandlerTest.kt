package alanna.compose.parser.handlers

import alanna.core.ir.IrValue
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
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

    @ParameterizedTest(name = "{0} has no declared sizing axes")
    @CsvSource(
        "Checkbox", "TriStateCheckbox", "RadioButton", "Switch"
    )
    fun `transforms selection controls into LeafNode without a declared sizing rule`(
        calleeName: String,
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
        assertEquals(IrValue.Absent, leaf.constraints.horizontal)
        assertEquals(IrValue.Absent, leaf.constraints.vertical)
    }
}
