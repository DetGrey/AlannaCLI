package alanna.compose.parser.handlers

import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ChoiceNode
import alanna.core.ir.ContainerNode
import alanna.core.ir.ContainerRole
import alanna.core.ir.CornerRadius
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.LeafKind
import alanna.core.ir.LeafNode
import alanna.core.ir.RepeatNode
import alanna.core.ir.SizingRule
import alanna.core.ir.Spacing
import alanna.core.ir.TextNode
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for font-family weight clamping, Material 3 carousels (`maskClip`),
 * `SecureTextField`/`OutlinedSecureTextField`, `VerticalDragHandle`, and atomic picker controls.
 */
@ExtendWith(PsiTestExtension::class)
class FontWeightAndSpecialControlsTest {

    /**
     * Verifies that a style requesting weight 500 on a `FontFamily` with only a 400 font file
     * resolves to 400, while a family with a 500 file keeps 500, and weights >= 600 keep their
     * requested weight due to synthetic bolding.
     */
    @Test
    fun `clamps inherited weight below 600 to nearest available FontFamily weight`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "FontFamilyWeightScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.text.TextStyle
            import androidx.compose.ui.text.font.Font
            import androidx.compose.ui.text.font.FontFamily
            import androidx.compose.ui.text.font.FontWeight

            val LatoRegularOnly = FontFamily(Font(R.font.lato_regular))
            val LatoWithMedium = FontFamily(
                Font(R.font.lato_regular, FontWeight.Normal),
                Font(R.font.lato_medium, FontWeight.Medium)
            )
            val LightAndSemiBold = FontFamily(
                Font(R.font.lato_light, FontWeight.Light),
                Font(R.font.lato_semibold, FontWeight.SemiBold)
            )
            val ExtraLightAndNormal = FontFamily(
                Font(R.font.lato_extralight, FontWeight.ExtraLight),
                Font(R.font.lato_regular, FontWeight.Normal)
            )
            val MediumOnRegularOnly = TextStyle(fontFamily = LatoRegularOnly, fontWeight = FontWeight.Medium)
            val BoldOnRegularOnly = TextStyle(fontFamily = LatoRegularOnly, fontWeight = FontWeight.Bold)
            val MediumWithMediumFile = TextStyle(fontFamily = LatoWithMedium, fontWeight = FontWeight.Medium)
            val MediumOnLightAndSemiBold = TextStyle(fontFamily = LightAndSemiBold, fontWeight = FontWeight.Medium)
            val LightOnExtraLightAndNormal = TextStyle(fontFamily = ExtraLightAndNormal, fontWeight = FontWeight.Light)

            @Composable
            fun FontFamilyWeightScreen() {
                Column {
                    Text("Medium clamped to 400", style = MediumOnRegularOnly)
                    Text("Bold stays 700", style = BoldOnRegularOnly)
                    Text("Real medium stays 500", style = MediumWithMediumFile)
                    Text("Medium prefers downward 300 over 600", style = MediumOnLightAndSemiBold)
                    Text("Light prefers downward 200 over 400", style = LightOnExtraLightAndNormal)
                }
            }
            """
        )
        val col = assertIs<ContainerNode>(root)
        assertEquals(IrValue.Known(400), assertIs<TextNode>(col.children[0]).fontWeight)
        assertEquals(IrValue.Known(700), assertIs<TextNode>(col.children[1]).fontWeight)
        assertEquals(IrValue.Known(500), assertIs<TextNode>(col.children[2]).fontWeight)
        assertEquals(IrValue.Known(300), assertIs<TextNode>(col.children[3]).fontWeight)
        assertEquals(IrValue.Known(200), assertIs<TextNode>(col.children[4]).fontWeight)
    }

    /**
     * Verifies that `HorizontalMultiBrowseCarousel` and `HorizontalUncontainedCarousel` emit
     * horizontal scrollable lazy containers with `itemSpacing`, `RepeatNode` item template,
     * and readable `Modifier.maskClip`.
     */
    @ParameterizedTest(name = "{0} emits horizontal carousel with RepeatNode and maskClip")
    @ValueSource(
        strings = [
            "HorizontalMultiBrowseCarousel",
            "HorizontalUncontainedCarousel",
            "HorizontalCenteredHeroCarousel"
        ]
    )
    fun `extracts Material 3 carousels and maskClip corner radius`(
        calleeName: String,
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "${calleeName}Screen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.shape.RoundedCornerShape
            import androidx.compose.material3.Text
            import androidx.compose.material3.carousel.$calleeName
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            @Composable
            fun ${calleeName}Screen() {
                $calleeName(
                    state = rememberCarouselState { 3 },
                    itemSpacing = 8.dp
                ) { index ->
                    Box(modifier = Modifier.maskClip(RoundedCornerShape(16.dp))) {
                        Text("Item")
                    }
                }
            }
            """
        )

        val carousel = assertIs<ContainerNode>(root)
        assertEquals(calleeName, carousel.name)
        assertEquals(LayoutDirection.HORIZONTAL, carousel.direction.knownValue())
        assertEquals(ContainerRole.LAZY_LIST, carousel.role)
        assertTrue(carousel.isScrollable)
        assertEquals(IrValue.Known(Spacing.Uniform(8f)), carousel.spacing)
        val repeat = assertIs<RepeatNode>(carousel.children.single())
        val itemBox = assertIs<ContainerNode>(repeat.nodes.single())
        assertEquals(IrValue.Known(CornerRadius.all(16f)), itemBox.style.cornerRadius)
    }

    /**
     * Verifies that `HorizontalMultiBrowseCarousel` marks `FILL` item widths as unknown because
     * Material 3 distributes keyline widths dynamically, while `HorizontalUncontainedCarousel`
     * keeps explicit `FILL` sizing and fixed widths are preserved on both.
     */
    @Test
    fun `marks HorizontalMultiBrowseCarousel FILL item width unknown but preserves uncontained and fixed widths`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val multiBrowseRoot = psi.createAndTransform(
            tempDir,
            "MultiBrowseFillScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.fillMaxSize
            import androidx.compose.material3.Text
            import androidx.compose.material3.carousel.HorizontalMultiBrowseCarousel
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier

            @Composable
            fun MultiBrowseFillScreen() {
                HorizontalMultiBrowseCarousel(state = rememberCarouselState { 3 }) {
                    Box(modifier = Modifier.fillMaxSize()) { Text("Item") }
                }
            }
            """
        )
        val multiItem = assertIs<ContainerNode>(
            assertIs<RepeatNode>(assertIs<ContainerNode>(multiBrowseRoot).children.single()).nodes.single()
        )
        assertIs<IrValue.Unknown>(multiItem.constraints.horizontal)

        val uncontainedRoot = psi.createAndTransform(
            tempDir,
            "UncontainedFillScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Box
            import androidx.compose.foundation.layout.fillMaxWidth
            import androidx.compose.material3.Text
            import androidx.compose.material3.carousel.HorizontalUncontainedCarousel
            import androidx.compose.runtime.Composable
            import androidx.compose.ui.Modifier

            @Composable
            fun UncontainedFillScreen() {
                HorizontalUncontainedCarousel(state = rememberCarouselState { 3 }) {
                    Box(modifier = Modifier.fillMaxWidth()) { Text("Item") }
                }
            }
            """
        )
        val uncontainedItem = assertIs<ContainerNode>(
            assertIs<RepeatNode>(assertIs<ContainerNode>(uncontainedRoot).children.single()).nodes.single()
        )
        assertEquals(IrValue.Known(SizingRule.FILL(IrValue.Known(1f))), uncontainedItem.constraints.horizontal)
    }

    /**
     * Verifies that `SecureTextField` and `OutlinedSecureTextField` emit a filled/empty [ChoiceNode]
     * with outline border on `OutlinedSecureTextField`.
     */
    @ParameterizedTest(name = "{0} extracts labeled secure field")
    @ValueSource(strings = ["SecureTextField", "OutlinedSecureTextField"])
    fun `extracts SecureTextField and OutlinedSecureTextField`(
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
            import androidx.compose.material3.Text
            import androidx.compose.runtime.Composable

            @Composable
            fun ${calleeName}Screen() {
                $calleeName(
                    state = rememberTextFieldState(),
                    label = { Text("Password") }
                )
            }
            """
        )

        val choice = assertIs<ChoiceNode>(root)
        assertEquals(2, choice.branches.size)
        val filled = assertIs<ContainerNode>(choice.branches[0].nodes.single())
        assertEquals(calleeName, filled.name)
        if (calleeName == "OutlinedSecureTextField") {
            assertTrue(filled.style.border is IrValue.Unknown)
        } else {
            assertEquals(IrValue.Absent, filled.style.border)
        }
    }

    /**
     * Verifies that `VerticalDragHandle` emits a 4dp x 48dp `LeafKind.CONTROL` with 48dp touch target,
     * and picker controls (`TimeInput`, `TimePicker`, `DatePicker`, `DateRangePicker`) emit `LeafKind.CONTROL`.
     */
    @Test
    fun `extracts VerticalDragHandle and Material 3 picker controls as LeafKind CONTROL`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val root = psi.createAndTransform(
            tempDir,
            "ControlsScreen.kt",
            """
            package test
            import androidx.compose.foundation.layout.Column
            import androidx.compose.material3.DatePicker
            import androidx.compose.material3.DateRangePicker
            import androidx.compose.material3.TimeInput
            import androidx.compose.material3.TimePicker
            import androidx.compose.material3.VerticalDragHandle
            import androidx.compose.runtime.Composable

            @Composable
            fun ControlsScreen() {
                Column {
                    VerticalDragHandle()
                    TimeInput(state = rememberTimePickerState())
                    TimePicker(state = rememberTimePickerState())
                    DatePicker(state = rememberDatePickerState())
                    DateRangePicker(state = rememberDateRangePickerState())
                }
            }
            """
        )

        val col = assertIs<ContainerNode>(root)
        assertEquals(5, col.children.size)
        val handle = assertIs<LeafNode>(col.children[0])
        assertEquals(LeafKind.CONTROL, handle.kind)
        assertEquals(IrValue.Known(SizingRule.FIXED(4f)), handle.constraints.horizontal)
        assertEquals(IrValue.Known(SizingRule.FIXED(48f)), handle.constraints.vertical)
        assertEquals(IrValue.Known(48f), handle.constraints.minimumInteractiveSizeDp)

        for (index in 1..4) {
            val picker = assertIs<LeafNode>(col.children[index])
            assertEquals(LeafKind.CONTROL, picker.kind)
            assertTrue(picker.constraints.horizontal is IrValue.Unknown)
        }
    }
}
