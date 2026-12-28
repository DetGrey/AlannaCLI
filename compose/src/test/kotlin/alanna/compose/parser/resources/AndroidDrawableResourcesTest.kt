package alanna.compose.parser.resources

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Unit tests for [AndroidDrawableResources] vector XML dimension resolution.
 */
class AndroidDrawableResourcesTest {

    /**
     * Verifies that valid `<vector>` XML attributes in dp or dip resolve to the expected width and height.
     */
    @ParameterizedTest(name = "parses {0}x{1} as {2}x{3}")
    @CsvSource(
        "24dp, 24dp, 24.0, 24.0",
        "48dp, 48dp, 48.0, 48.0",
        "32.5dp, 16.5dip, 32.5, 16.5"
    )
    fun `parses valid vector XML width and height dimensions`(
        widthAttr: String,
        heightAttr: String,
        expectedWidth: Float,
        expectedHeight: Float
    ) {
        val xml = """
            <vector xmlns:android="http://schemas.android.com/apk/res/android"
                android:width="$widthAttr"
                android:height="$heightAttr"
                android:viewportWidth="24"
                android:viewportHeight="24">
                <path android:pathData="M0,0" />
            </vector>
        """.trimIndent()

        val size = AndroidDrawableResources.parseVectorXmlSize(xml)

        assertEquals(DrawableSize(expectedWidth, expectedHeight), size)
    }

    /**
     * Verifies that non-vector drawables or non-dp dimensions return null instead of guessing.
     */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "<shape xmlns:android=\"http://schemas.android.com/apk/res/android\" />",
            "<vector android:width=\"48px\" android:height=\"48px\" />",
            "<vector android:width=\"0dp\" android:height=\"24dp\" />"
        ]
    )
    fun `returns null for non-vector XML or invalid dimensions`(xml: String) {
        assertNull(AndroidDrawableResources.parseVectorXmlSize(xml))
    }

    /**
     * Verifies that [AndroidDrawableResources.resolveVectorSize] reads vector XML from the module's `res/drawable` directory.
     */
    @Test
    fun `resolves vector drawable size from enclosing module res directory`(@TempDir tempDir: Path) {
        val sourceFile = tempDir.resolve("app/src/main/java/com/example/Screen.kt")
        val drawableFile = tempDir.resolve("app/src/main/res/drawable/ic_back.xml")
        Files.createDirectories(sourceFile.parent)
        Files.createDirectories(drawableFile.parent)
        Files.writeString(sourceFile, "package com.example")
        Files.writeString(
            drawableFile,
            """<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="48dp" android:height="48dp" />"""
        )

        val resources = AndroidDrawableResources(sourceFile)

        assertEquals(DrawableSize(48f, 48f), resources.resolveVectorSize("ic_back"))
        assertNull(resources.resolveVectorSize("ic_missing"))
    }
}
