package alanna.core.ir.dump

import alanna.core.ir.SourceLocation
import java.nio.file.Path

internal val DEFAULT_BASE_DIR: Path = Path.of("").toAbsolutePath()

/**
 * Formatting utilities for presenting [SourceLocation] as IDE-clickable hyperlinks (FR-10, NFR-03).
 */
object SourceLocationFormatter {

    /**
     * Resolves a concise, IDE-friendly relative path representation when the file is within [baseDir].
     * Normalizes Windows backslashes to forward slashes for universal IDE hyperlink detection.
     */
    fun formatDisplayPath(file: String, baseDir: Path = DEFAULT_BASE_DIR): String {
        return try {
            val path = Path.of(file)
            val normalizedFile = if (path.isAbsolute) path.normalize() else baseDir.resolve(path).normalize()
            val normalizedBase = baseDir.normalize()

            val relative = if (normalizedFile.startsWith(normalizedBase)) {
                normalizedBase.relativize(normalizedFile)
            } else {
                path
            }
            relative.toString().replace('\\', '/')
        } catch (_: IllegalArgumentException) {
            // Path.of rejects an invalid path (InvalidPathException), and relativize rejects paths of different kinds.
            file.replace('\\', '/')
        }
    }

    /**
     * Formats the source location as an IDE-clickable compiler diagnostic prefix (FR-10).
     * Example: `app/src/Screen.kt:15:4: `
     */
    fun formatCompilerPrefix(location: SourceLocation, baseDir: Path = DEFAULT_BASE_DIR): String =
        "${formatDisplayPath(location.file, baseDir)}:${location.line}:${location.column}: "

    /**
     * Formats the source location in bracketed link format for inspection dumps.
     * Example: `[app/src/Screen.kt:15:4]`
     */
    fun formatBracketedLink(location: SourceLocation, baseDir: Path = DEFAULT_BASE_DIR): String =
        "[${formatDisplayPath(location.file, baseDir)}:${location.line}:${location.column}]"
}

/**
 * Extension function formatting this [SourceLocation] as an IDE-clickable compiler prefix (FR-10).
 */
fun SourceLocation.toCompilerPrefix(baseDir: Path = DEFAULT_BASE_DIR): String =
    SourceLocationFormatter.formatCompilerPrefix(this, baseDir)

/**
 * Extension function formatting this [SourceLocation] in bracketed link format for inspection dumps.
 */
fun SourceLocation.toBracketedString(baseDir: Path = DEFAULT_BASE_DIR): String =
    SourceLocationFormatter.formatBracketedLink(this, baseDir)
