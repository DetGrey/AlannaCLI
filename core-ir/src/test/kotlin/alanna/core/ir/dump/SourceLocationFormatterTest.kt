package alanna.core.ir.dump

import alanna.core.ir.SourceLocation
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.assertEquals

class SourceLocationFormatterTest {

    /**
     * Verifies that paths inside the project are relative in diagnostics and inspection output.
     */
    @Test
    fun `formats locations inside the project with a relative path`(@TempDir tempDir: Path) {
        val baseDir = tempDir.resolve("MyApp")
        val location = SourceLocation(
            file = baseDir.resolve(Path.of("app", "src", "main", "Screen.kt")).toString(),
            line = 10,
            column = 5
        )

        assertEquals("app/src/main/Screen.kt", SourceLocationFormatter.formatDisplayPath(location.file, baseDir))
        assertEquals("app/src/main/Screen.kt:10:5: ", location.toCompilerPrefix(baseDir))
        assertEquals("[app/src/main/Screen.kt:10:5]", location.toBracketedString(baseDir))
    }

    /**
     * Verifies that locations outside the project keep their absolute path with forward slashes.
     */
    @Test
    fun `formats locations outside the project with an absolute path`(@TempDir tempDir: Path) {
        val baseDir = tempDir.resolve("MyApp")
        val location = SourceLocation(
            file = tempDir.resolve(Path.of("Libraries", "Component.kt")).toString(),
            line = 42,
            column = 1
        )

        val expectedPath = "${tempDir.toString().replace('\\', '/')}/Libraries/Component.kt"
        assertEquals("$expectedPath:42:1: ", location.toCompilerPrefix(baseDir))
        assertEquals("[$expectedPath:42:1]", location.toBracketedString(baseDir))
    }

    /**
     * Checks that a path that is already relative is printed unchanged.
     */
    @Test
    fun `handles already relative path cleanly`() {
        val location = SourceLocation(
            file = "src/main/Screen.kt",
            line = 1,
            column = 1
        )

        assertEquals("src/main/Screen.kt:1:1: ", location.toCompilerPrefix())
        assertEquals("[src/main/Screen.kt:1:1]", location.toBracketedString())
    }
}
