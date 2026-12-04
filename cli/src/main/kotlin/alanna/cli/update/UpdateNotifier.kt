package alanna.cli.update

import alanna.cli.AlannaVersion
import alanna.figma.cache.FigmaCachePathResolver
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.time.Clock
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Starts a best-effort update notice for interactive, package-managed installs.
 */
internal class UpdateNotifier(
    private val isInteractive: () -> Boolean = { System.console() != null },
    private val isCi: () -> Boolean = { !System.getenv("CI").isNullOrBlank() },
    private val detectChannel: () -> InstallChannel? = { InstallChannel.detect() },
    private val currentVersion: String = AlannaVersion.CURRENT,
    private val clock: Clock = Clock.systemUTC(),
    private val cacheDirectory: () -> Path = { FigmaCachePathResolver.resolveCacheDirectory().resolve("updates") },
    private val fetchVersion: () -> String? = { PackageManifest.fetchVersion() }
) {
    /**
     * Starts one check alongside validation without keeping the CLI alive.
     *
     * @param publishForWatch Callback for a live watch session. A one-shot run reads the notice on exit.
     * @return The pending check, or null when the installation should not check for updates.
     */
    fun start(publishForWatch: ((String) -> Unit)? = null): PendingUpdateCheck? {
        if (isCi() || !isInteractive()) return null
        val channel = detectChannel() ?: return null
        val installed = ReleaseVersion.parse(currentVersion) ?: return null
        val task = FutureTask {
            val notice = checkForNotice(channel, installed)
            if (notice != null && !Thread.currentThread().isInterrupted) {
                publishForWatch?.invoke(notice)
            }
            notice
        }
        return try {
            Thread(task, "alanna-update-check").apply { isDaemon = true }.start()
            PendingUpdateCheck(task)
        } catch (_: SecurityException) {
            null
        }
    }

    /**
     * Checks the package manifest after reserving the daily attempt and formats a notice for upgrades.
     */
    private fun checkForNotice(channel: InstallChannel, installed: ReleaseVersion): String? {
        val stamp = try {
            cacheDirectory().resolve("${channel.marker}.stamp")
        } catch (_: InvalidPathException) {
            return null
        }
        if (!UpdateCheckStamp.reserve(stamp, clock.instant())) return null
        val latest = fetchVersion() ?: return null
        val available = ReleaseVersion.parse(latest) ?: return null
        if (available <= installed) return null
        return "Alanna $latest is available. You're running $currentVersion. Upgrade with `${channel.upgradeCommand}`."
    }
}

/**
 * A running update check that can be cancelled when validation or watch mode ends.
 */
internal class PendingUpdateCheck(private val task: FutureTask<String?>) : AutoCloseable {
    /**
     * Returns the notice if it arrives within the extra time allowed after validation.
     */
    fun awaitNotice(): String? {
        return try {
            task.get(100, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            null
        } catch (_: ExecutionException) {
            null
        } catch (_: CancellationException) {
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        }
    }

    /**
     * Interrupts a check that is still in progress.
     */
    override fun close() {
        task.cancel(true)
    }
}
