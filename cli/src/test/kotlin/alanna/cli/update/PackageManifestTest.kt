package alanna.cli.update

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PackageManifestTest {
    /**
     * Verifies that only a string version field can be read from a manifest.
     */
    @ParameterizedTest
    @CsvSource(
        """'{"version":"0.2.3","bin":"alanna.bat"}', 0.2.3""",
        """'{"version":123}',""",
        """'{}',""",
        """'[]',""",
        """'not JSON',"""
    )
    fun `reads only the string version field from the published manifest`(json: String, expected: String?) {
        assertEquals(expected, PackageManifest.parseVersion(json))
    }

    /**
     * Verifies version precedence across patch, minor, and prerelease changes.
     */
    @ParameterizedTest
    @CsvSource(
        "0.2.10, 0.2.9, 1",
        "0.2.10, 0.3.0, -1",
        "0.9.0, 0.9.0-rc.2, 1",
        "0.9.0-rc.10, 0.9.0-rc.2, 1",
        "0.9.0-1, 0.9.0--1, -1",
        "0.9.0+build.1, 0.9.0+build.2, 0"
    )
    fun `orders published and installed versions numerically`(left: String, right: String, expected: Int) {
        val installed = assertNotNull(ReleaseVersion.parse(left))
        val available = assertNotNull(ReleaseVersion.parse(right))

        assertEquals(expected, installed.compareTo(available).compareTo(0))
    }

    /**
     * Verifies that a malformed version cannot produce an upgrade notice.
     */
    @ParameterizedTest
    @ValueSource(strings = ["", "v0.2.2", "0.2", "0.02.2", "0.2.2-rc.01", "0.2.2\nextra"])
    fun `rejects invalid package versions`(version: String) {
        assertNull(ReleaseVersion.parse(version))
    }
}
