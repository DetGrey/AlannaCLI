package alanna.cli.update

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

internal class UpdateNotifierTest {
    /**
     * Verifies that a simulated newer published package produces the correct upgrade command.
     */
    @ParameterizedTest
    @CsvSource(
        "HOMEBREW, brew upgrade detgrey/alanna/alanna",
        "SCOOP, scoop update alanna"
    )
    fun `reports the newer package with the installed channel command`(
        channel: InstallChannel,
        command: String,
        @TempDir cache: Path
    ) {
        val notifier = UpdateNotifier(
            isInteractive = { true },
            isCi = { false },
            detectChannel = { channel },
            currentVersion = "0.2.2",
            clock = Clock.fixed(Instant.parse("2026-12-04T10:00:00Z"), ZoneOffset.UTC),
            cacheDirectory = { cache },
            fetchVersion = { PackageManifest.parseVersion("""{"version":"0.2.3"}""") }
        )
        val notice = CompletableFuture<String>()

        assertNotNull(notifier.start { notice.complete(it) }).use {
            assertEquals(
                "Alanna 0.2.3 is available. You're running 0.2.2. Upgrade with `$command`.",
                notice.get(5, TimeUnit.SECONDS)
            )
        }
    }

    /**
     * Verifies that CI, redirected runs, and unmanaged installs never start the check.
     */
    @ParameterizedTest
    @CsvSource("true, true, SCOOP", "false, false, HOMEBREW", "true, false,")
    fun `skips runs that cannot show an interactive package notice`(
        interactive: Boolean,
        ci: Boolean,
        channel: InstallChannel?
    ) {
        val notifier = UpdateNotifier(
            isInteractive = { interactive },
            isCi = { ci },
            detectChannel = { channel },
            cacheDirectory = { error("Skipped runs should not use the update cache") },
            fetchVersion = { error("Skipped runs should not fetch a package version") }
        )

        assertNull(notifier.start())
    }

    /**
     * Verifies that a request still pending when validation ends cannot hold the CLI open.
     */
    @Test
    @Timeout(2)
    fun `returns without a notice when the request outlives the allowed wait`() {
        val unfinished = FutureTask<String?> { error("The task is deliberately unresolved") }

        PendingUpdateCheck(unfinished).use { check ->
            assertNull(check.awaitNotice())
        }
    }
}
