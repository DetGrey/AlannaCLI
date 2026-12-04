package alanna.cli.update

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNull

internal class InstallChannelTest {
    /**
     * Verifies that the marker beside the running JAR identifies only recognized package managers.
     */
    @ParameterizedTest
    @CsvSource("homebrew, HOMEBREW", "scoop, SCOOP", "unknown,")
    fun `reads the channel from the adjacent package marker`(
        marker: String,
        channel: InstallChannel?,
        @TempDir directory: Path
    ) {
        val jar = Files.createFile(directory.resolve("cli-0.2.2.jar"))
        Files.writeString(directory.resolve("alanna-install-channel.txt"), "$marker\n")

        assertEquals(channel, InstallChannel.readFromJar(jar))
    }

    /**
     * Verifies that a vendored JAR without a marker is treated as unmanaged.
     */
    @Test
    fun `returns no channel for an unmarked jar`(@TempDir directory: Path) {
        val jar = Files.createFile(directory.resolve("cli-0.2.2.jar"))

        assertNull(InstallChannel.readFromJar(jar))
    }
}
