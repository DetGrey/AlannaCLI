package alanna.compose.psi

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.assertThrows

class PsiEnvironmentManagerTest {

    @Test
    fun `initializes lightweight environment and closes idempotently`() {
        val manager = PsiEnvironmentManager()

        assertFalse(manager.isClosed)
        assertNotNull(manager.project)
        assertNotNull(manager.psiFileFactory)

        manager.close()
        assertTrue(manager.isClosed)

        // Repeated close calls must remain safe and idempotent.
        manager.close()
        assertTrue(manager.isClosed)
    }

    @Test
    fun `throws IllegalStateException when accessing project after close`() {
        val manager = PsiEnvironmentManager()
        manager.close()

        assertThrows<IllegalStateException> {
            manager.project
        }
    }
}
