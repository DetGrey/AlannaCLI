package alanna.diff

import alanna.diff.ImportDirectionTest.Companion.ALLOWED
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.relativeTo
import kotlin.test.assertEquals

/**
 * Checks that the folders of this module only use each other in the direction described in `ARCHITECTURE.md`,
 * so each folder can be read and changed without the ones that build on it.
 */
class ImportDirectionTest {

    private val sourceRoot: Path = Path.of("src/main/kotlin/alanna/diff")

    /**
     * Verifies that every reference to another folder is allowed by [ALLOWED].
     */
    @Test
    fun `folders only use the folders below them`() {
        val violations = sourceFiles().flatMap { file ->
            val folder = folderOf(file)
            referencedFolders(file)
                .filter { it != folder && it !in ALLOWED[folder].orEmpty() }
                .map { "${file.name} in $folder must not use $it" }
        }

        assertEquals(emptyList(), violations)
    }

    /**
     * Verifies that a new folder is given a place in [ALLOWED], and that a removed one is taken out.
     */
    @Test
    fun `every folder has a place in the order`() {
        assertEquals(ALLOWED.keys, sourceFiles().map(::folderOf).toSet())
    }

    private fun sourceFiles(): List<Path> = Files.walk(sourceRoot).use { paths ->
        paths.filter { it.name.endsWith(".kt") }.toList()
    }

    private fun folderOf(file: Path): String = file.parent.relativeTo(sourceRoot).joinToString(".")

    /** Reads the folders from imports and full names, e.g. `engine.folding` from `alanna.diff.engine.folding.CentredInset`. */
    private fun referencedFolders(file: Path): Set<String> =
        FULL_NAME.findAll(file.readText().replace(PACKAGE_LINE, "")).map { it.groupValues[1] }.toSet()

    private companion object {
        /** The folders each folder may use. */
        val ALLOWED: Map<String, Set<String>> = mapOf(
            "shared" to emptySet(),
            "report" to setOf("shared"),
            "rules" to setOf("shared"),
            "engine.scoring" to setOf("shared"),
            "engine.folding" to setOf("shared", "engine.scoring"),
            "engine.pairing" to setOf("shared", "engine.scoring", "engine.folding"),
            "engine.preparation" to setOf("shared", "engine.scoring", "engine.folding", "engine.pairing"),
            "engine" to setOf("shared", "engine.scoring", "engine.folding", "engine.pairing", "engine.preparation")
        )

        /** The folder names are lowercase, so the match ends before a class or function in camel case. */
        val FULL_NAME = Regex("""\balanna\.diff\.([a-z]+(?:\.[a-z]+)*)\.\w""")
        val PACKAGE_LINE = Regex("""(?m)^package .*$""")
    }
}
