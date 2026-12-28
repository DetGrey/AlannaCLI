package alanna.compose.parser.material3

/**
 * A Material 3 library version, e.g. `1.3.2` from `androidx.compose.material3:material3:1.3.2`, or
 * `1.3` when only the minor version is known, as for a Compose BOM.
 *
 * Versions compare by number, so `1.3.2` is older than `1.4`. A missing patch counts as `0`.
 *
 * @property major Major version, e.g. `1`.
 * @property minor Minor version, e.g. `3`.
 * @property patch Patch version, e.g. `2`, or `null` when only the minor version is known.
 */
data class Material3Version(
    val major: Int,
    val minor: Int,
    val patch: Int? = null
) : Comparable<Material3Version> {

    /**
     * This version without its patch, e.g. `1.3` for `1.3.2`. Alanna keeps one set of default
     * values per minor version, because patch releases do not change them.
     */
    val minorVersion: Material3Version
        get() = if (patch == null) this else Material3Version(major, minor)

    /**
     * Compares by major, minor and patch version, with a missing patch read as `0`.
     *
     * @param other The version to compare with.
     * @return A negative number when this version is older, `0` when equal, and a positive number when newer.
     */
    override fun compareTo(other: Material3Version): Int =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch ?: 0 })

    /**
     * Returns the version as written in Gradle, e.g. `1.3.2`, or `1.3` without a patch.
     */
    override fun toString(): String = if (patch == null) "$major.$minor" else "$major.$minor.$patch"

    /** Reads version text such as `1.3`, `1.3.2` or `1.4.0-alpha05`. */
    companion object {
        // Major, minor, optional patch and an optional pre-release suffix such as "-alpha05".
        private val VERSION_REGEX = Regex("""(\d+)\.(\d+)(?:\.(\d+))?(?:-[0-9A-Za-z.]+)?""")

        /**
         * Reads [text] as a Material 3 version. A pre-release suffix such as `-alpha05` is dropped.
         *
         * @param text Version text, e.g. `1.3` or `1.3.2`.
         * @return The version, or `null` when [text] is not a version number.
         */
        fun parse(text: String): Material3Version? {
            val match = VERSION_REGEX.matchEntire(text.trim()) ?: return null
            val (major, minor, patch) = match.destructured
            return Material3Version(
                major = major.toIntOrNull() ?: return null,
                minor = minor.toIntOrNull() ?: return null,
                patch = patch.takeIf { it.isNotEmpty() }?.toIntOrNull()
            )
        }
    }
}
