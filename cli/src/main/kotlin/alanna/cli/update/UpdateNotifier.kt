package alanna.cli.update

import alanna.cli.AlannaVersion
import alanna.design.cache.DesignCachePathResolver
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Compares the installed CLI with the published package for automatic and explicit update checks.
 */
internal class UpdateNotifier(
    private val isInteractive: () -> Boolean = { System.console() != null },
    private val isCi: () -> Boolean = { !System.getenv("CI").isNullOrBlank() },
    private val detectChannel: () -> InstallChannel? = { InstallChannel.detect() },
    private val currentVersion: String = AlannaVersion.CURRENT,
    private val clock: Clock = Clock.systemUTC(),
    private val cacheDirectory: () -> Path = { DesignCachePathResolver.resolveCacheDirectory().resolve("updates") },
    private val fetchVersion: (Duration) -> String? = { PackageManifest.fetchVersion(it) }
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
     * Checks the public package on request without reserving or reading the daily reminder stamp.
     *
     * @return The installed version's status, or null if a version could not be verified.
     */
    fun checkNow(): UpdateCheckResult? {
        val installed = ReleaseVersion.parse(currentVersion) ?: return null
        return comparePackageVersion(installed, detectChannel(), Duration.ofSeconds(5))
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
        val result = comparePackageVersion(installed, channel, Duration.ofSeconds(1)) ?: return null
        if (!result.updateAvailable) return null
        return result.message
    }

    /**
     * Formats the comparison with the published package, using the installer's upgrade command when known.
     */
    private fun comparePackageVersion(
        installed: ReleaseVersion,
        channel: InstallChannel?,
        timeout: Duration
    ): UpdateCheckResult? {
        val latest = try {
            fetchVersion(timeout) ?: return null
        } catch (_: SecurityException) {
            return null
        }
        val available = ReleaseVersion.parse(latest) ?: return null
        val comparison = available.compareTo(installed)
        if (comparison == 0) return UpdateCheckResult("Alanna $currentVersion is up to date.", updateAvailable = false)
        if (comparison < 0) {
            return UpdateCheckResult(
                "You're running Alanna $currentVersion. The latest published package is $latest.",
                updateAvailable = false
            )
        }
        val upgrade = if (channel != null) {
            "Upgrade with `${channel.upgradeCommand}`."
        } else {
            "See https://github.com/DetGrey/AlannaCLI/releases."
        }
        return UpdateCheckResult(
            "Alanna $latest is available. You're running $currentVersion. $upgrade",
            updateAvailable = true
        )
    }
}

/**
 * Message describing the installed version and whether an upgrade is available.
 */
internal data class UpdateCheckResult(val message: String, val updateAvailable: Boolean)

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
