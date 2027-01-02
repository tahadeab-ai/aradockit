package com.tahadeab.aradockit.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean

/** Hosted Linux JVM synthetic direct children; never invokes llama or a model. */
class OwnedInferenceProcessTest {
    private fun <T> withCache(block: (File) -> T): T {
        val cache = Files.createTempDirectory("aradockit-process-test-").toFile()
        var proven = false
        try {
            val result = block(cache)
            proven = true
            return result
        } finally {
            // On failure retain synthetic cache instead of deleting an input
            // whose exact child or drain retirement might be uncertain.
            if (proven) assertTrue(cache.deleteRecursively())
        }
    }

    private fun shell(fixed: String): Process =
        ProcessBuilder("/bin/sh", "-c", fixed).redirectErrorStream(false).start()

    private fun retireTestProcess(process: Process?) {
        if (process == null) return
        try {
            if (process.isAlive) process.destroyForcibly()
        } finally {
            assertTrue(process.waitFor(3, TimeUnit.SECONDS))
            assertFalse(process.isAlive)
        }
    }

    // Controlled fake direct handle: no OS process, signal or filesystem access.
    private open class FakeExitedProcess(private val stdout: InputStream) : Process() {
        override fun getInputStream(): InputStream = stdout
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        override fun waitFor(): Int = 0
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = true
        override fun exitValue(): Int = 0
        override fun destroy() = Unit
        override fun destroyForcibly(): Process = this
        override fun isAlive(): Boolean = false
    }

    private fun assertInputRemoved(cache: File) {
        assertEquals(emptyList<String>(), File(cache, "infer").list()?.toList())
    }

    @Test(timeout = 15000)
    fun drainsBothPipesAndReturnsOnlySuccessfulStdout() = withCache { cache ->
        val bytes = byteArrayOf(1, 2, 3)
        val result = OwnedInferenceProcess(5000).run(cache, bytes) { image ->
            assertArrayEquals(bytes, image.readBytes())
            shell("i=0; while [ \$i -lt 4096 ]; do printf '12345678901234567890123456789012' >&2; i=\$((i+1)); done; printf 'complete'")
        }
        assertEquals("complete", result.text)
        assertTrue(result.latencyMs >= 0)
        assertInputRemoved(cache)
    }

    @Test(timeout = 15000)
    fun nonzeroPartialOutputIsNotSuccessAndNoStderrLeaks() = withCache { cache ->
        val failure = assertThrows(IllegalStateException::class.java) {
            OwnedInferenceProcess(3000).run(cache, byteArrayOf(1)) {
                shell("printf 'partial'; printf 'private synthetic stderr' >&2; exit 7")
            }
        }
        assertTrue(failure.message!!.contains("code 7"))
        assertFalse(failure.message!!.contains("partial"))
        assertFalse(failure.message!!.contains("private synthetic"))
        assertInputRemoved(cache)
    }

    @Test(timeout = 15000)
    fun stdoutLimitFailsClosedAndRemovesInput() = withCache { cache ->
        val failure = assertThrows(IllegalStateException::class.java) {
            OwnedInferenceProcess(3000, stdoutLimit = 4).run(cache, byteArrayOf(1)) {
                shell("printf '123456789'")
            }
        }
        assertTrue(failure.message!!.contains("output"))
        assertInputRemoved(cache)
    }

    @Test(timeout = 15000)
    fun stderrLimitFailsClosedWithoutRawStderr() = withCache { cache ->
        val failure = assertThrows(IllegalStateException::class.java) {
            OwnedInferenceProcess(3000, stderrLimit = 4).run(cache, byteArrayOf(1)) {
                shell("printf 'secret-test-string' >&2; printf 'complete'")
            }
        }
        assertTrue(failure.message!!.contains("output"))
        assertFalse(failure.message!!.contains("secret-test"))
        assertInputRemoved(cache)
    }

    @Test(timeout = 15000)
    fun timeoutTerminatesOwnedChildButNotIndependentChild() = withCache { cache ->
        val unrelated = shell("while :; do :; done")
        val owned = AtomicReference<Process>()
        try {
            val failure = assertThrows(IllegalStateException::class.java) {
                OwnedInferenceProcess(1000).run(cache, byteArrayOf(1)) {
                    shell("while :; do :; done").also(owned::set)
                }
            }
            assertTrue(failure.message!!.contains("timed out"))
            assertNotNull(owned.get())
            assertFalse(owned.get().isAlive)
            assertTrue(unrelated.isAlive)
            assertInputRemoved(cache)
        } finally {
            try {
                retireTestProcess(owned.get())
            } finally {
                retireTestProcess(unrelated)
            }
        }
    }

    @Test(timeout = 15000)
    fun interruptRetiresChildAndRejectsOverlappingAdmission() = withCache { cache ->
        val launched = CountDownLatch(1)
        val owned = AtomicReference<Process>()
        val failure = AtomicReference<Throwable>()
        val worker = Thread {
            try {
                OwnedInferenceProcess(10000).run(cache, byteArrayOf(1)) {
                    shell("while :; do :; done").also {
                        owned.set(it)
                        launched.countDown()
                    }
                }
            } catch (e: Throwable) {
                failure.set(e)
            }
        }
        worker.start()
        try {
            assertTrue(launched.await(3, TimeUnit.SECONDS))
            assertTrue(owned.get().isAlive)
            val blocked = assertThrows(IllegalStateException::class.java) {
                OwnedInferenceProcess(3000).run(cache, byteArrayOf(2)) {
                    throw AssertionError("Overlapping child must never start")
                }
            }
            assertTrue(blocked.message!!.contains("already active"))
            worker.interrupt()
            worker.join(6000)
            assertFalse(worker.isAlive)
            assertTrue(failure.get() is InterruptedException)
            assertFalse(owned.get().isAlive)
            assertInputRemoved(cache)
            assertEquals("next", OwnedInferenceProcess(3000).run(cache, byteArrayOf(3)) {
                shell("printf 'next'")
            }.text)
            assertInputRemoved(cache)
        } finally {
            try {
                try {
                    worker.interrupt()
                } finally {
                    retireTestProcess(owned.get())
                }
            } finally {
                worker.join(3000)
                assertFalse(worker.isAlive)
            }
        }
    }

    @Test(timeout = 15000)
    fun coroutineCancellationInterruptsAndRetiresOwnedChild() = withCache { cache ->
        val launched = CountDownLatch(1)
        val owned = AtomicReference<Process>()
        runBlocking {
            val job = launch(Dispatchers.Default) {
                runInterruptible(Dispatchers.IO) {
                    OwnedInferenceProcess(10000).run(cache, byteArrayOf(1)) {
                        shell("while :; do :; done").also {
                            owned.set(it)
                            launched.countDown()
                        }
                    }
                }
            }
            try {
                assertTrue(launched.await(3, TimeUnit.SECONDS))
                assertTrue(owned.get().isAlive)
                withTimeout(8000) { job.cancelAndJoin() }
                assertTrue(job.isCancelled)
                assertFalse(owned.get().isAlive)
                assertInputRemoved(cache)
            } finally {
                try {
                    job.cancel()
                } finally {
                    retireTestProcess(owned.get())
                }
            }
        }
    }

    @Test(timeout = 15000)
    fun uncertainDrainRetirementRetainsExactInputAndAdmission() = withCache { cache ->
        val release = CountDownLatch(1)
        val reading = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val input = AtomicReference<File>()
        val localSlot = AtomicBoolean(false)
        val blockedStream = object : InputStream() {
            override fun read(): Int {
                reading.countDown()
                release.await()
                return -1
            }
            override fun close() {
                closed.countDown()
            }
        }
        try {
            val failure = assertThrows(IllegalStateException::class.java) {
                OwnedInferenceProcess(1000, ownership = localSlot).run(cache, byteArrayOf(9)) {
                    input.set(it)
                    FakeExitedProcess(blockedStream)
                }
            }
            assertTrue(reading.await(1, TimeUnit.SECONDS))
            assertTrue(failure.message!!.contains("cleanup is incomplete"))
            assertTrue(input.get().isFile)
            assertArrayEquals(byteArrayOf(9), input.get().readBytes())
            assertTrue(localSlot.get())
            val blocked = assertThrows(IllegalStateException::class.java) {
                OwnedInferenceProcess(3000, ownership = localSlot).run(cache, byteArrayOf(1)) {
                    throw AssertionError("Unretired ownership must block launch")
                }
            }
            assertTrue(blocked.message!!.contains("already active"))
        } finally {
            // This fake drain is controlled and can be explicitly retired;
            // only then may the test helper remove its synthetic cache.
            release.countDown()
            assertTrue(closed.await(3, TimeUnit.SECONDS))
        }
        assertTrue(localSlot.get())
        assertTrue(input.get().isFile)
    }

    @Test(timeout = 15000)
    fun interruptDuringRetirementCannotReturnComputedSuccess() = withCache { cache ->
        val retiring = CountDownLatch(1)
        val finishRetirement = CountDownLatch(1)
        val failure = AtomicReference<Throwable>()
        val output = AtomicReference<OwnedInferenceProcess.Output>()
        val localSlot = AtomicBoolean(false)
        val exitValueReached = AtomicBoolean(false)
        val fake = object : FakeExitedProcess(ByteArrayInputStream("complete".toByteArray())) {
            override fun exitValue(): Int {
                exitValueReached.set(true)
                return 0
            }

            override fun isAlive(): Boolean {
                if (Thread.currentThread().name == "aradockit-inference-retire") {
                    retiring.countDown()
                    finishRetirement.await()
                }
                return false
            }
        }
        val worker = Thread {
            try {
                output.set(OwnedInferenceProcess(3000, ownership = localSlot).run(cache, byteArrayOf(1)) { fake })
            } catch (e: Throwable) {
                failure.set(e)
            }
        }
        val started = System.nanoTime()
        worker.start()
        try {
            assertTrue(retiring.await(2, TimeUnit.SECONDS))
            // The normal result path reached the actual exit-code check, and
            // retirement began before the 3-second inference deadline could expire.
            assertTrue(exitValueReached.get())
            assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(3))
            worker.interrupt()
            finishRetirement.countDown()
            worker.join(5000)
            assertFalse(worker.isAlive)
            assertTrue(failure.get() is InterruptedException)
            assertEquals(null, output.get())
            assertFalse(localSlot.get())
            assertInputRemoved(cache)
        } finally {
            finishRetirement.countDown()
            try {
                worker.interrupt()
            } finally {
                worker.join(3000)
                assertFalse(worker.isAlive)
            }
        }
    }

    @Test(timeout = 15000)
    fun launchFailureRemovesOnlyOwnedInputAndReleasesSlot() = withCache { cache ->
        val directory = File(cache, "infer").apply { mkdir() }
        val unrelated = File(directory, "unrelated.txt").apply { writeText("keep") }
        val failure = assertThrows(IllegalStateException::class.java) {
            OwnedInferenceProcess(3000).run(cache, byteArrayOf(1)) {
                throw IOException("untrusted launch detail")
            }
        }
        assertFalse(failure.message!!.contains("untrusted"))
        assertEquals(listOf("unrelated.txt"), directory.list()?.toList())
        assertEquals("keep", unrelated.readText())
        assertEquals("ok", OwnedInferenceProcess(3000).run(cache, byteArrayOf(2)) {
            shell("printf 'ok'")
        }.text)
        assertEquals(listOf("unrelated.txt"), directory.list()?.toList())
    }

    @Test(timeout = 15000)
    fun emptyExitZeroFailsAndTemporaryNamesAreUnique() = withCache { cache ->
        val first = AtomicReference<File>()
        val second = AtomicReference<File>()
        val failure = assertThrows(IllegalStateException::class.java) {
            OwnedInferenceProcess(3000).run(cache, byteArrayOf(1)) {
                first.set(it)
                shell("exit 0")
            }
        }
        assertTrue(failure.message!!.contains("no result"))
        assertInputRemoved(cache)
        assertEquals("ok", OwnedInferenceProcess(3000).run(cache, byteArrayOf(2)) {
            second.set(it)
            shell("printf 'ok'")
        }.text)
        assertNotEquals(first.get().name, second.get().name)
        assertInputRemoved(cache)
    }
}
