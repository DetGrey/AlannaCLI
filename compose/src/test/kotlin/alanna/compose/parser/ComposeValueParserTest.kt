package alanna.compose.parser

import alanna.compose.psi.KotlinFileParser
import alanna.compose.psi.PsiEnvironmentManager
import alanna.core.ir.ColorValue
import alanna.core.ir.CornerRadius
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ComposeValueParserTest {

    private lateinit var envManager: PsiEnvironmentManager
    private lateinit var parser: KotlinFileParser

    @BeforeAll
    fun setUp() {
        envManager = PsiEnvironmentManager()
        parser = KotlinFileParser(envManager)
    }

    @AfterAll
    fun tearDown() {
        envManager.close()
    }

    private fun parseFirstCall(tempDir: Path, code: String): KtCallExpression {
        val file = tempDir.resolve("Test.kt")
        Files.writeString(
            file,
            """
            package test
            import androidx.compose.ui.graphics.Color
            import androidx.compose.ui.unit.dp
            import androidx.compose.foundation.shape.RoundedCornerShape
            import androidx.compose.foundation.BorderStroke

            fun TestWrapper() {
                $code
            }
            """.trimIndent()
        )
        val parsed = parser.parseFile(file)
        val fn = parsed.ktFile.declarations.first() as KtNamedFunction
        return fn.bodyBlockExpression?.statements?.first() as KtCallExpression
    }

    @Test
    fun `extracts standard Color constant from dot-qualified expression`(@TempDir tempDir: Path) {
        val call = parseFirstCall(tempDir, "Surface(color = Color.White) {}")
        val colorArg = call.valueArguments.first().getArgumentExpression()
        val color = ComposeValueParser.extractColor(colorArg)

        assertEquals(ColorValue.Literal("#FFFFFFFF"), color)
    }

    @Test
    fun `extracts Color from hex literal and RGB int components`(@TempDir tempDir: Path) {
        val hexCall = parseFirstCall(tempDir, "Surface(color = Color(0xFF1E88E5)) {}")
        val hexArg = hexCall.valueArguments.first().getArgumentExpression()
        val hexColor = ComposeValueParser.extractColor(hexArg)
        assertEquals(ColorValue.Literal("#FF1E88E5"), hexColor)

        val rgbCall = parseFirstCall(tempDir, "Surface(color = Color(255, 0, 0)) {}")
        val rgbArg = rgbCall.valueArguments.first().getArgumentExpression()
        val rgbColor = ComposeValueParser.extractColor(rgbArg)
        assertEquals(ColorValue.Literal("#FFFF0000"), rgbColor)
    }

    @Test
    fun `extracts Color from RGB float components`(@TempDir tempDir: Path) {
        val floatCall = parseFirstCall(tempDir, "Surface(color = Color(0.0f, 1.0f, 0.0f)) {}")
        val floatArg = floatCall.valueArguments.first().getArgumentExpression()
        val floatColor = ComposeValueParser.extractColor(floatArg)
        assertEquals(ColorValue.Literal("#FF00FF00"), floatColor)
    }

    @Test
    fun `extracts CornerRadius from dot-qualified RoundedCornerShape call`(@TempDir tempDir: Path) {
        val call = parseFirstCall(
            tempDir,
            "Card(shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp)) {}"
        )
        val shapeArg = call.valueArguments.first().getArgumentExpression()
        val radius = ComposeValueParser.extractCornerRadius(shapeArg)

        assertNotNull(radius)
        assertEquals(CornerRadius.all(20f), radius)
    }

    @Test
    fun `extracts CircleShape as CornerRadius Circular without magic numbers`(@TempDir tempDir: Path) {
        val call = parseFirstCall(
            tempDir,
            "Surface(shape = CircleShape) {}"
        )
        val shapeArg = call.valueArguments.first().getArgumentExpression()
        val radius = ComposeValueParser.extractCornerRadius(shapeArg)

        assertNotNull(radius)
        assertEquals(CornerRadius.Circular, radius)
        assertTrue(radius?.isCircular == true)
    }

    @Test
    fun `extracts BorderStroke and falls back to TokenRef for semantic theme tokens`(@TempDir tempDir: Path) {
        val call = parseFirstCall(
            tempDir,
            "Card(border = BorderStroke(2.dp, MaterialTheme.colorScheme.outline)) {}"
        )
        val borderArg = call.valueArguments.first().getArgumentExpression()
        val border = ComposeValueParser.extractBorder(borderArg)

        assertNotNull(border)
        assertEquals(2f, border?.widthDp)
        assertTrue(border?.color is ColorValue.TokenRef)
        assertEquals("MaterialTheme.colorScheme.outline", (border?.color as ColorValue.TokenRef).name)
    }
}
