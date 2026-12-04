package alanna.cli.update

import alanna.cli.AlannaVersion
import java.io.IOException
import java.net.URISyntaxException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Package manager identified by the marker written beside its installed Alanna JAR.
 */
internal enum class InstallChannel(val marker: String, val upgradeCommand: String) {
    HOMEBREW("homebrew", "brew upgrade detgrey/alanna/alanna"),
    SCOOP("scoop", "scoop update alanna");

    companion object {
        private const val MARKER_FILE = "alanna-install-channel.txt"

        /**
         * Identifies the running copy from the location of its code rather than the shell PATH.
         *
         * @return The package manager, or null for a checkout, vendored copy, or unreadable marker.
         */
        fun detect(): InstallChannel? {
            return try {
                val location = AlannaVersion::class.java.protectionDomain.codeSource?.location ?: return null
                if (location.protocol != "file") return null
                readFromJar(Path.of(location.toURI()))
            } catch (_: URISyntaxException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }

        /**
         * Reads the package marker adjacent to the supplied executable JAR.
         *
         * @param jar The local path of the launcher JAR.
         */
        fun readFromJar(jar: Path): InstallChannel? {
            return try {
                if (!Files.isRegularFile(jar) || !jar.fileName.toString().endsWith(".jar")) return null
                val marker = Files.readString(jar.resolveSibling(MARKER_FILE)).trim()
                entries.firstOrNull { it.marker == marker }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }
    }
}
