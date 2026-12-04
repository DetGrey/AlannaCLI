package alanna.cli.update

import java.math.BigInteger

/**
 * Version ordering for the CLI and package manifest, including prerelease identifiers.
 */
internal class ReleaseVersion private constructor(
    private val numbers: List<BigInteger>,
    private val prerelease: List<String>
) : Comparable<ReleaseVersion> {
    /**
     * Compares version numbers and then prerelease identifiers. Build metadata has no precedence.
     */
    override fun compareTo(other: ReleaseVersion): Int {
        for (index in numbers.indices) {
            val comparison = numbers[index].compareTo(other.numbers[index])
            if (comparison != 0) return comparison
        }
        if (prerelease.isEmpty()) return if (other.prerelease.isEmpty()) 0 else 1
        if (other.prerelease.isEmpty()) return -1

        for (index in 0 until minOf(prerelease.size, other.prerelease.size)) {
            val comparison = compareIdentifier(prerelease[index], other.prerelease[index])
            if (comparison != 0) return comparison
        }
        return prerelease.size.compareTo(other.prerelease.size)
    }

    /**
     * Compares numeric prerelease identifiers by value and sorts them before text identifiers.
     */
    private fun compareIdentifier(left: String, right: String): Int {
        val leftNumber = if (left.all(Char::isDigit)) left.toBigInteger() else null
        val rightNumber = if (right.all(Char::isDigit)) right.toBigInteger() else null
        if (leftNumber != null && rightNumber != null) return leftNumber.compareTo(rightNumber)
        if (leftNumber != null) return -1
        if (rightNumber != null) return 1
        return left.compareTo(right)
    }

    companion object {
        private val VERSION = Regex(
            """(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?"""
        )

        /**
         * Parses a package or installed version. Returns null for absent or invalid versions.
         */
        fun parse(value: String): ReleaseVersion? {
            val match = VERSION.matchEntire(value) ?: return null
            val numbers = match.groupValues.subList(1, 4).map(String::toBigInteger)
            val prerelease = match.groups[4]?.value?.split('.') ?: emptyList()
            if (prerelease.any { it.length > 1 && it.startsWith('0') && it.all(Char::isDigit) }) return null
            return ReleaseVersion(numbers, prerelease)
        }
    }
}
