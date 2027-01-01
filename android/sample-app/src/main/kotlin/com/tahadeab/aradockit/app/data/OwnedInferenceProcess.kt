package com.tahadeab.aradockit.app.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Direct, app-owned child only. Never signals a PID obtained from external input. */
internal class OwnedInferenceProcess(
    private val timeoutMillis: Long,
    private val stdoutLimit: Int = 1024 * 1024,
    private val stderrLimit: Int = 4 * 1024 * 1024,
    // Separate internal slot permits isolated deterministic supervision tests.
    private val ownership: AtomicBoolean = slot,
) {
    init {
        require(timeoutMillis in 1..3_600_000L)
        require(stdoutLimit > 0 && stderrLimit > 0)
    }

    internal data class Output(val text: String, val latencyMs: Double)

    private class Drain(input: InputStream, limit: Int, retain: Boolean, label: String) {
        val task = FutureTask<ByteArray> {
            input.use { stream ->
                val output = if (retain) ByteArrayOutputStream(minOf(limit, 8192)) else null
                val buffer = ByteArray(8192)
                var count = 0
                while (true) {
                    val size = stream.read(buffer)
                    if (size < 0) break
                    if (size > limit - count) throw IllegalStateException("Inference output limit exceeded")
                    count += size
                    output?.write(buffer, 0, size)
                }
                output?.toByteArray() ?: ByteArray(0)
            }
        }
        val thread = Thread(task, "aradockit-inference-$label").apply { isDaemon = true }

        fun bytes(): ByteArray = try {
            task.get()
        } catch (_: ExecutionException) {
            // No native stderr or exception text enters the UI/history.
            throw IllegalStateException("Inference output unavailable or exceeded its limit.")
        }
    }

    fun run(cacheDir: File, imageBytes: ByteArray, launch: (File) -> Process): Output {
        check(ownership.compareAndSet(false, true)) { "An offline inference is already active or its cleanup needs attention." }
        var input: File? = null
        var process: Process? = null
        var stdout: Drain? = null
        var stderr: Drain? = null
        try {
            val start = System.nanoTime()
            val deadline = start + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val directory = File(cacheDir, "infer")
            directory.mkdir()
            check(Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                "Offline inference cache is unavailable."
            }
            val image = Files.createTempFile(directory.toPath(), "input_", ".jpg").toFile()
            input = image
            image.writeBytes(imageBytes)
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            if (remainingMillis(deadline) <= 0) throw IllegalStateException("Offline inference timed out.")

            // ProcessBuilder.start itself is synchronous; there is no process handle
            // to signal before it returns. Check cancellation/deadline immediately after.
            val child = try {
                launch(image)
            } catch (_: java.io.IOException) {
                throw IllegalStateException("Offline inference could not start.")
            }
            process = child
            stdout = Drain(child.inputStream, stdoutLimit, retain = true, label = "stdout")
            stderr = Drain(child.errorStream, stderrLimit, retain = false, label = "stderr")
            stdout.thread.start()
            stderr.thread.start()
            child.outputStream.close()

            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val remaining = remainingMillis(deadline)
                if (remaining <= 0) throw IllegalStateException("Offline inference timed out.")
                // Detect a failed/capped drain even while the child is still alive.
                if (stdout.task.isDone) stdout.bytes()
                if (stderr.task.isDone) stderr.bytes()
                if (!child.isAlive && stdout.task.isDone && stderr.task.isDone) break
                // A live child can block on a full pipe until drained; never wait
                // indefinitely for either pipe, including after the child exits.
                if (child.isAlive) child.waitFor(minOf(remaining, 50), TimeUnit.MILLISECONDS)
                else Thread.sleep(minOf(remaining, 50))
            }
            val exit = child.exitValue()
            check(exit == 0) { "Offline inference exited unsuccessfully (code $exit)." }
            val text = stdout.bytes().toString(Charsets.UTF_8).trim()
            check(text.isNotEmpty()) { "Offline inference returned no result." }
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            if (remainingMillis(deadline) <= 0) throw IllegalStateException("Offline inference timed out.")
            return Output(text, (System.nanoTime() - start) / 1_000_000.0)
        } finally {
            // The application owns this handle only. Do not delete the input or
            // release the process-wide slot until the child and both drains retire.
            // An uncertain retirement deliberately retains the unique file and slot.
            val retired = retire(process, stdout, stderr)
            if (!retired) {
                throw IllegalStateException("Offline inference cleanup is incomplete. No new offline inference can start in this process.")
            }
            try {
                input?.let { Files.deleteIfExists(it.toPath()) }
            } catch (_: Exception) {
                throw IllegalStateException("Offline inference input cleanup is incomplete.")
            }
            ownership.set(false)
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
        }
    }

    private fun retire(process: Process?, stdout: Drain?, stderr: Drain?): Boolean {
        if (process == null) return true
        var interrupted = Thread.interrupted()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        // Some JVM implementations close stream wrappers during destroyForcibly.
        // Do not let a blocked close turn the calling thread's cleanup into an
        // unbounded wait. The worker has only this invocation's exact handle.
        val retirement = FutureTask<Boolean> {
            try {
                if (process.isAlive) process.destroyForcibly()
                while (process.isAlive) {
                    val remaining = remainingMillis(deadline)
                    if (remaining <= 0) return@FutureTask false
                    process.waitFor(minOf(remaining, 50), TimeUnit.MILLISECONDS)
                }
                for (drain in listOfNotNull(stdout, stderr)) {
                    while (drain.thread.isAlive) {
                        val remaining = remainingMillis(deadline)
                        if (remaining <= 0) return@FutureTask false
                        drain.thread.join(minOf(remaining, 50))
                    }
                }
                !process.isAlive
            } catch (_: Exception) {
                false
            }
        }
        val worker = Thread(retirement, "aradockit-inference-retire").apply { isDaemon = true }
        try {
            worker.start()
            while (worker.isAlive) {
                val remaining = remainingMillis(deadline)
                if (remaining <= 0) return false
                try {
                    worker.join(minOf(remaining, 50))
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
            return retirement.get()
        } catch (_: InterruptedException) {
            interrupted = true
            return false
        } catch (_: Exception) {
            return false
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private fun remainingMillis(deadline: Long): Long {
        val remaining = deadline - System.nanoTime()
        return if (remaining <= 0) 0 else maxOf(1, TimeUnit.NANOSECONDS.toMillis(remaining))
    }

    private companion object {
        // Across Activity recreation and runner instances, not across OS process death.
        val slot = AtomicBoolean(false)
    }
}
