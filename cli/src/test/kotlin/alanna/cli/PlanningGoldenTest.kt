package alanna.cli

import com.github.ajalt.clikt.testing.test
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * Checks reviewed CLI output for a local copy of the LifeTogether Planning reference.
 */
class PlanningGoldenTest {

    /**
     * Checks for the exact expected report and exit code, including any unexpected findings.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("regressionCases")
    fun `reports exactly the expected result for a Planning variant`(name: String, @TempDir projectDir: Path) {
        val scenario = cases.getValue(name)
        prepareProject(projectDir, scenario)

        val result = runValidation(projectDir)

        assertEquals(scenario.exitCode, result.exitCode, result.stderr.ifBlank { result.stdout })
        assertEquals(scenario.report, Json.parseToJsonElement(result.stdout), result.stderr)
    }

    /**
     * Checks that a syntax error in a file the screen uses stops the run and names the file.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = [
        "theme/Color.kt", "theme/Shape.kt", "theme/Spacing.kt", "theme/Type.kt", "theme/Theme.kt",
        "common/AppTopBar.kt", "common/button/AddButton.kt", "common/add/AddNewListItem.kt"
    ])
    fun `stops at a syntax error in a file the screen uses`(brokenFile: String, @TempDir projectDir: Path) {
        prepareProject(projectDir, cases.getValue(CONFORMING_CASE))
        Files.writeString(projectDir.resolve("$UI/$brokenFile"), "\nval broken = (\n", StandardOpenOption.APPEND)

        val result = runValidation(projectDir)

        assertEquals(AlannaCommand.EXIT_CODE_FATAL_ERROR, result.exitCode, result.stdout)
        assertContains(result.stderr, "Kotlin syntax error in '${brokenFile.substringAfterLast('/')}'")
    }

    /**
     * Checks that a syntax error in a file the screen does not use leaves the report as it is.
     */
    @Test
    fun `ignores a syntax error in a file the screen does not use`(@TempDir projectDir: Path) {
        val scenario = cases.getValue(CONFORMING_CASE)
        prepareProject(projectDir, scenario)
        Files.writeString(
            projectDir.resolve("$UI/common/add/AddNewListItemRow.kt"),
            "package com.example.lifetogether.ui.common.add\n@Composable\nfun AddNewListItemRow( {"
        )

        val result = runValidation(projectDir)

        assertEquals(scenario.report, Json.parseToJsonElement(result.stdout), result.stderr)
    }

    /**
     * Checks that 100 validations produce the same ordered JSON and exit code for two FR-13 warnings.
     */
    @Test
    @Tag("golden-determinism")
    fun `reports identical output for 100 validations of the same Planning variant`(@TempDir projectDir: Path) {
        val scenario = cases.getValue(DETERMINISM_CASE)
        prepareProject(projectDir, scenario)

        val reference = runValidation(projectDir)

        assertEquals(scenario.exitCode, reference.exitCode, reference.stderr.ifBlank { reference.stdout })
        assertEquals(scenario.report, Json.parseToJsonElement(reference.stdout), reference.stderr)
        for (runNumber in 2..DETERMINISM_RUNS) {
            assertEquals(reference, runValidation(projectDir), "Validation run $runNumber differed from the first run")
        }
    }

    /**
     * Copies the local test project and applies only the edits declared for the selected case.
     */
    private fun prepareProject(directory: Path, scenario: GoldenCase) {
        val projectResource = requireNotNull(javaClass.getResource("/golden/planning/project"))
        val fixture = Path.of(projectResource.toURI())
        Files.walk(fixture).use { paths ->
            paths.forEach { path ->
                val destination = directory.resolve(fixture.relativize(path))
                if (Files.isDirectory(path)) Files.createDirectories(destination) else Files.copy(path, destination)
            }
        }

        if (scenario.edits.isEmpty()) return
        val source = directory.resolve(PLANNING_COMPONENTS)
        val baseline = Files.readString(source).replace("\r\n", "\n")
        val updated = scenario.edits.fold(baseline) { contents, edit ->
            val first = contents.indexOf(edit.before)
            check(first >= 0 && first == contents.lastIndexOf(edit.before)) {
                "Expected exactly one source match in ${scenario.name}: ${edit.before}"
            }
            contents.replaceRange(first, first + edit.before.length, edit.after)
        }
        Files.writeString(source, updated)
    }

    /**
     * Runs the real command and validation pipeline against local files using stable relative report paths.
     */
    private fun runValidation(directory: Path): CommandOutput {
        val result = AlannaCommand(checkCommand = CheckCommand(baseDir = directory)).test(
            listOf("check", directory.resolve(SCREEN).toString(), directory.resolve(DESIGN).toString(), "--json", "--no-cache")
        )
        return CommandOutput(result.statusCode, result.stdout, result.stderr)
    }

    private data class CommandOutput(val exitCode: Int, val stdout: String, val stderr: String)

    @Serializable
    private data class GoldenCase(val name: String, val edits: List<SourceEdit>, val exitCode: Int, val report: JsonObject)

    @Serializable
    private data class SourceEdit(val before: String, val after: String)

    companion object {
        private const val UI = "app/src/main/java/com/example/lifetogether/ui"
        private const val FEATURE = "$UI/feature/groceryList"
        private const val SCREEN = "$FEATURE/GroceryListScreen.kt"
        private const val PLANNING_COMPONENTS = "$FEATURE/components/GroceryPlanning.kt"
        private const val DESIGN = "figma_designs/planning.json"
        private const val CONFORMING_CASE = "conforming-planning"
        private const val DETERMINISM_CASE = "combined-fr13"
        private const val DETERMINISM_RUNS = 100

        private val cases = Json.decodeFromString<List<GoldenCase>>(
            requireNotNull(PlanningGoldenTest::class.java.getResource("/golden/planning/cases.json")).readText()
        ).associateBy { it.name }

        /**
         * Provides the cases that run in the default test task.
         */
        @JvmStatic
        fun regressionCases(): List<String> = cases.keys.filter { it != DETERMINISM_CASE }
    }
}
