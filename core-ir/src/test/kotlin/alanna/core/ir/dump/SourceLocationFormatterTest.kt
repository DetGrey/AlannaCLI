package alanna.core.ir.dump

import alanna.core.ir.SourceLocation
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals

class SourceLocationFormatterTest {

    @Test
    @DisplayName("formats compiler prefix and bracketed strings using relative path when inside baseDir")
    fun formatsRelativePathWhenInsideBaseDir() {
        val baseDir = Path.of("C:/Projects/MyApp")
        val location = SourceLocation(
            file = "C:\\Projects\\MyApp\\app\\src\\main\\Screen.kt",
            line = 10,
            column = 5
        )

        assertEquals("app/src/main/Screen.kt", SourceLocationFormatter.formatDisplayPath(location.file, baseDir))
        assertEquals("app/src/main/Screen.kt:10:5: ", location.toCompilerPrefix(baseDir))
        assertEquals("[app/src/main/Screen.kt:10:5]", location.toBracketedString(baseDir))
    }

    @Test
    @DisplayName("preserves path when file is outside baseDir and normalizes backslashes to forward slashes")
    fun preservesPathWhenOutsideBaseDir() {
        val baseDir = Path.of("C:/Projects/AppA")
        val location = SourceLocation(
            file = "D:\\Libraries\\Component.kt",
            line = 42,
            column = 1
        )

        assertEquals("D:/Libraries/Component.kt:42:1: ", location.toCompilerPrefix(baseDir))
        assertEquals("[D:/Libraries/Component.kt:42:1]", location.toBracketedString(baseDir))
    }

    @Test
    @DisplayName("handles already relative path cleanly")
    fun handlesAlreadyRelativePath() {
        val location = SourceLocation(
            file = "src/main/Screen.kt",
            line = 1,
            column = 1
        )

        assertEquals("src/main/Screen.kt:1:1: ", location.toCompilerPrefix())
        assertEquals("[src/main/Screen.kt:1:1]", location.toBracketedString())
    }
}
