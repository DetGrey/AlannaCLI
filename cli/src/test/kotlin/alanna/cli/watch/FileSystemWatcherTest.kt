package alanna.cli.watch

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit tests for [FileSystemWatcher], verifying Java NIO change detection on the primary file,
 * dynamic dependency directory registration, and IDE temp-file filtering (FR-14).
 */
class FileSystemWatcherTest {

    /**
     * Verifies that modifying the primary `.kt` target file emits a relevant filesystem event.
     */
    @Test
    fun `detects real modification to primary source file`(@TempDir tempDir: Path) {
        val screenFile = tempDir.resolve("HomeScreen.kt").also {
            Files.writeString(it, "fun HomeScreen() {}")
        }
        val detectedPath = AtomicReference<Path?>()
        val changeLatch = CountDownLatch(1)

        FileSystemWatcher(primarySourceFile = screenFile, pollTimeoutMs = 30L).use { watcher ->
            watcher.updateWatchedFiles(setOf(screenFile))
            val watcherThread = Thread({
                watcher.watchLoop { changed ->
                    if (changed == screenFile.toAbsolutePath().normalize()) {
                        detectedPath.set(changed)
                        changeLatch.countDown()
                    }
                }
            }, "TestFileWatcherPrimary").apply { isDaemon = true }
            watcherThread.start()

            Files.writeString(screenFile, "fun HomeScreen() { /* modified */ }")

            assertTrue(changeLatch.await(5, TimeUnit.SECONDS), "Expected Java NIO change event on $screenFile.")
            assertEquals(screenFile.toAbsolutePath().normalize(), detectedPath.get())

            watcher.stop()
            watcherThread.join(1_000L)
        }
    }

    /**
     * Verifies that [FileSystemWatcher.updateWatchedFiles] dynamically registers parent directories
     * of external components/theme files and ignores changes in unrelated unregistered folders.
     */
    @Test
    fun `dynamically monitors resolved dependency directory and ignores unrelated files`(@TempDir tempDir: Path) {
        val screenDir = Files.createDirectories(tempDir.resolve("screen"))
        val themeDir = Files.createDirectories(tempDir.resolve("ui/theme"))
        val unrelatedDir = Files.createDirectories(tempDir.resolve("other"))

        val screenFile = screenDir.resolve("MainScreen.kt").also { Files.writeString(it, "fun MainScreen() {}") }
        val colorFile = themeDir.resolve("Color.kt").also { Files.writeString(it, "val Primary = 0") }
        val unrelatedFile = unrelatedDir.resolve("Profile.kt").also { Files.writeString(it, "fun Profile() {}") }

        val themeLatch = CountDownLatch(1)
        FileSystemWatcher(primarySourceFile = screenFile, pollTimeoutMs = 30L).use { watcher ->
            watcher.updateWatchedFiles(setOf(screenFile, colorFile))

            assertFalse(watcher.isRelevantPath(unrelatedFile))
            assertTrue(watcher.isRelevantPath(colorFile))

            val watcherThread = Thread({
                watcher.watchLoop { changed ->
                    if (changed == colorFile.toAbsolutePath().normalize()) {
                        themeLatch.countDown()
                    }
                }
            }, "TestFileWatcherDependency").apply { isDaemon = true }
            watcherThread.start()

            Files.writeString(unrelatedFile, "fun Profile() { /* unrelated */ }")
            Files.writeString(colorFile, "val Primary = 1")

            assertTrue(themeLatch.await(5, TimeUnit.SECONDS), "Expected change event for tracked dependency $colorFile.")

            watcher.stop()
            watcherThread.join(1_000L)
        }
    }

    /**
     * A new `.xml` file counts only in a `values` folder that already holds a tracked resource file.
     */
    @ParameterizedTest(name = "{0} is relevant: {1}")
    @CsvSource(
        "res/values/strings_extra.xml, true",
        "res/values/notes.txt, false",
        "res/values-da/strings.xml, false",
        "res/layout/item.xml, false"
    )
    fun `treats a new resource file next to a tracked one as relevant`(
        relativePath: String,
        expected: Boolean,
        @TempDir tempDir: Path
    ) {
        val screenFile = Files.createDirectories(tempDir.resolve("screen")).resolve("MainScreen.kt")
        val stringsFile = Files.createDirectories(tempDir.resolve("res/values")).resolve("strings.xml")

        FileSystemWatcher(primarySourceFile = screenFile, pollTimeoutMs = 30L).use { watcher ->
            watcher.updateWatchedFiles(setOf(screenFile, stringsFile))

            assertEquals(expected, watcher.isRelevantPath(tempDir.resolve(relativePath)))
        }
    }

    /**
     * Verifies that editor safe-write backup and temporary filenames are ignored while real Kotlin
     * filenames pass the filter.
     */
    @ParameterizedTest(name = "ignores temporary editor artifact {0}")
    @ValueSource(
        strings = [
            "Screen.kt~",
            "Screen.kt.tmp",
            ".Screen.kt.swp",
            "Screen.kt.swx",
            "Screen.kt.bak",
            "Screen.kt___jb_tmp___",
            "Screen.kt___jb_old___"
        ]
    )
    fun `filters out IDE temporary and swap filenames`(fileName: String) {
        assertTrue(FileSystemWatcher.isIgnoredTempFile(fileName))
        assertFalse(FileSystemWatcher.isIgnoredTempFile("Screen.kt"))
    }
}
