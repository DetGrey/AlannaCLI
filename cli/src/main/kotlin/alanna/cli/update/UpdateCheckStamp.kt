package alanna.cli.update

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant

/**
 * Coordinates the daily check between processes using a locked timestamp in the user's cache.
 */
internal object UpdateCheckStamp {
    private val interval = Duration.ofDays(1)

    /**
     * Records the time of a check before making the request. Fails quietly if the cache cannot be used.
     *
     * @param stamp Timestamp file for the selected package manager.
     * @param now Current time used to enforce the 24-hour interval.
     * @return True when this process has reserved the next check.
     */
    fun reserve(stamp: Path, now: Instant): Boolean {
        return try {
            Files.createDirectories(stamp.parent)
            FileChannel.open(stamp, CREATE, WRITE).use { channel ->
                val lock = channel.tryLock() ?: return false
                lock.use {
                    if (channel.size() > 0) {
                        val elapsed = Duration.between(Files.getLastModifiedTime(stamp).toInstant(), now)
                        if (!elapsed.isNegative && elapsed < interval) return false
                    } else {
                        // A new zero-length file has no recorded attempt even though it has a timestamp.
                        channel.write(ByteBuffer.wrap(byteArrayOf(1)))
                    }
                    Files.setLastModifiedTime(stamp, FileTime.from(now))
                }
            }
            true
        } catch (_: OverlappingFileLockException) {
            false
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
