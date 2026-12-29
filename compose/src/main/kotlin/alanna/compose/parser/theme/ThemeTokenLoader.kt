package alanna.compose.parser.theme

import alanna.compose.parser.material3.Material3Defaults
import alanna.core.ir.ThemeTokensMap
import org.jetbrains.kotlin.psi.KtFile

/**
 * Reads the colours, shapes and text styles of a project's theme files. The result of the last run is
 * kept and reused while the files are the same.
 *
 * @param themeParser Parser that reads the theme tokens.
 */
internal class ThemeTokenLoader(private val themeParser: ComposeThemeParser) {

    /**
     * Theme tokens and text styles read from the theme files of the previous run.
     */
    private data class CachedThemeSnapshot(
        val relevantFiles: List<KtFile>,
        val material3: Material3Defaults,
        val themeTokens: ThemeTokensMap,
        val typographyStyles: Map<String, ComposeTextStyle>
    )

    @Volatile
    private var lastThemeSnapshot: CachedThemeSnapshot? = null

    /**
     * Reads theme tokens and text styles from the theme files that can hold them, with the default
     * shapes and type scale of [material3] for what the theme does not define. Reuses the previous
     * result when the same files and Material 3 version are passed again.
     */
    fun load(
        themeFiles: List<KtFile>,
        material3: Material3Defaults
    ): Pair<ThemeTokensMap, Map<String, ComposeTextStyle>> {
        val relevantFiles = themeFiles.filter { canHoldThemeValues(it.viewProvider.contents) }
        val cached = lastThemeSnapshot
        if (cached != null && cached.material3 == material3 && matchesByIdentity(cached.relevantFiles, relevantFiles)) {
            return cached.themeTokens to cached.typographyStyles
        }

        val parsedTokens = themeParser.parse(relevantFiles, material3)
        val parsedTypography = parseThemeTypography(themeFiles, parsedTokens, material3)
        lastThemeSnapshot = CachedThemeSnapshot(
            relevantFiles = relevantFiles,
            material3 = material3,
            themeTokens = parsedTokens,
            typographyStyles = parsedTypography
        )
        return parsedTokens to parsedTypography
    }

    private fun matchesByIdentity(first: List<KtFile>, second: List<KtFile>): Boolean {
        if (first.size != second.size) return false
        for (index in first.indices) {
            if (first[index] !== second[index]) return false
        }
        return true
    }

    companion object {
        /**
         * Returns `true` when a file with the text [contents] can hold colours, shapes, sizes or text
         * styles of the theme, e.g. `val Purple = Color(0xFF6650A4)`.
         */
        internal fun canHoldThemeValues(contents: CharSequence): Boolean =
            ComposeThemeParser.shouldInspectThemeFile(contents) ||
                contents.contains("FontFamily") ||
                (contents.contains("MaterialTheme") && contents.contains("typography"))
    }
}
