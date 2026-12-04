package alanna.cli.update

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UpdateCheckStampTest {
    /**
     * Verifies that the timestamp allows only one reservation per 24 hours.
     */
    @ParameterizedTest
    @CsvSource("0, false", "86399, false", "86400, true")
    fun `reserves another attempt only after the daily interval`(
        seconds: Long,
        expected: Boolean,
        @TempDir cache: Path
    ) {
        val stamp = cache.resolve("scoop.stamp")
        val firstAttempt = Instant.parse("2026-12-04T10:00:00Z")
        assertTrue(UpdateCheckStamp.reserve(stamp, firstAttempt))

        assertEquals(expected, UpdateCheckStamp.reserve(stamp, firstAttempt.plusSeconds(seconds)))
    }

    /**
     * Verifies that a process holding the stamp lock leaves no check for a concurrent caller.
     */
    @Test
    fun `skips a check while another caller owns the stamp`(@TempDir cache: Path) {
        val stamp = cache.resolve("homebrew.stamp")

        FileChannel.open(stamp, CREATE, WRITE).use { channel ->
            channel.lock().use {
                assertFalse(UpdateCheckStamp.reserve(stamp, Instant.EPOCH))
            }
        }
    }
}
