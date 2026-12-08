package alanna.cli.watch

import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for [EventDebouncer], verifying burst event coalescing, single-flight execution,
 * trailing re-triggers during active runs, and cancellation on close (FR-14, ADR-02).
 */
class EventDebouncerTest {

    /**
     * Verifies that multiple rapid [EventDebouncer.schedule] calls within the debounce window
     * collapse into a single `onTrigger` invocation.
     */
    @Test
    fun `rapid burst events collapse into a single trigger invocation`() {
        val invocations = AtomicInteger(0)
        val firstRunDone = CountDownLatch(1)

        EventDebouncer(debounceMs = 60L) {
            invocations.incrementAndGet()
            firstRunDone.countDown()
        }.use { debouncer ->
            repeat(5) {
                debouncer.schedule()
            }

            assertTrue(firstRunDone.await(2, TimeUnit.SECONDS), "Debounced callback should fire.")
            // Wait past another debounce window to verify no extra callbacks occur.
            Thread.sleep(150L)
            assertEquals(1, invocations.get())
        }
    }

    /**
     * Verifies single-flight semantics: events scheduled while a validation run is actively
     * executing coalesce into exactly one follow-up run after completion.
     */
    @Test
    fun `events arriving during active execution trigger exactly one trailing rerun`() {
        val runCount = AtomicInteger(0)
        val enteredFirstRun = CountDownLatch(1)
        val releaseFirstRun = CountDownLatch(1)
        val secondRunFinished = CountDownLatch(1)

        EventDebouncer(debounceMs = 30L) {
            val current = runCount.incrementAndGet()
            if (current == 1) {
                enteredFirstRun.countDown()
                releaseFirstRun.await(2, TimeUnit.SECONDS)
            } else {
                secondRunFinished.countDown()
            }
        }.use { debouncer ->
            debouncer.schedule()
            assertTrue(enteredFirstRun.await(2, TimeUnit.SECONDS), "First run should start.")

            // Fire multiple events while run #1 is blocked.
            repeat(4) {
                debouncer.schedule()
            }
            releaseFirstRun.countDown()

            assertTrue(secondRunFinished.await(2, TimeUnit.SECONDS), "Trailing single-flight rerun should fire.")
            Thread.sleep(100L)
            assertEquals(2, runCount.get())
        }
    }

    /**
     * Verifies that closing the debouncer cancels a pending scheduled trigger before it fires.
     */
    @Test
    fun `closing debouncer cancels pending scheduled callback`() {
        val invocations = AtomicInteger(0)
        val debouncer = EventDebouncer(debounceMs = 200L) {
            invocations.incrementAndGet()
        }

        debouncer.schedule()
        debouncer.close()
        Thread.sleep(280L)

        assertEquals(0, invocations.get())
    }
}
