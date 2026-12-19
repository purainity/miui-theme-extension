package me.purainity.miuithemeextension

import me.purainity.miuithemeextension.hook.core.ScopedHookWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ScopedHookWindowTest {
    @Test
    fun nestedFramesRespectDisabledInnerAndExitIdempotently() {
        var installs = 0
        var removals = 0
        val window = ScopedHookWindow<String>({ installs++; listOf { removals++ } }) { throw it }

        val outer = window.enter("standard", true)
        assertEquals("standard", window.current())
        assertEquals(1, installs)

        val disabledInner = window.enter("large_icon", false)
        assertNull(window.current())
        window.exit(disabledInner)
        assertEquals("standard", window.current())

        val enabledInner = window.enter("maml", true)
        assertEquals("maml", window.current())
        assertEquals(1, installs)
        window.exit(enabledInner)
        assertEquals(0, removals)

        window.exit(outer)
        assertEquals(1, removals)
        assertNull(window.current())

        // 重复退出幂等
        window.exit(outer)
        assertEquals(1, removals)
    }

    @Test
    fun isolatesThreadsAndKeepsHooksUntilLastLeaseExits() {
        val installs = AtomicInteger()
        val removals = AtomicInteger()
        val window = ScopedHookWindow<String>({
            installs.incrementAndGet()
            listOf { removals.incrementAndGet() }
        }) { throw it }

        val workerEntered = CountDownLatch(1)
        val allowWorkerExit = CountDownLatch(1)
        val workerDone = CountDownLatch(1)
        var workerError: Throwable? = null

        val mainFrame = window.enter("standard", true)
        val worker = Thread {
            try {
                assertNull(window.current())
                val frame = window.enter("large_icon", true)
                workerEntered.countDown()
                check(allowWorkerExit.await(5, TimeUnit.SECONDS))
                assertEquals("large_icon", window.current())
                assertEquals(0, removals.get())
                window.exit(frame)
            } catch (error: Throwable) {
                workerError = error
            } finally {
                workerDone.countDown()
            }
        }
        worker.start()

        assertTrue(workerEntered.await(5, TimeUnit.SECONDS))
        window.exit(mainFrame)
        assertNull(window.current())
        assertEquals(0, removals.get())

        allowWorkerExit.countDown()
        assertTrue(workerDone.await(5, TimeUnit.SECONDS))
        workerError?.let { throw it }

        assertEquals(1, installs.get())
        assertEquals(1, removals.get())
    }

    @Test
    fun failedInstallDoesNotGrantWindow() {
        var errors = 0
        val window = ScopedHookWindow<String>({ error("hook failed") }) { errors++ }
        val frame = window.enter("standard", true)
        assertNull(window.current())
        window.exit(frame)
        assertEquals(1, errors)
    }
}
