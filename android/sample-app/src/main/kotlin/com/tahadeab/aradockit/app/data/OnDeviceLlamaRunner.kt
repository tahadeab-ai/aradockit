package com.tahadeab.aradockit.app.data

import android.app.ActivityManager
import android.content.Context
import com.tahadeab.aradockit.AraDocPrompts
import com.tahadeab.aradockit.BackendResponse
import com.tahadeab.aradockit.InferenceBackend
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * Runs the statically cross-compiled arm64-v8a `llama-mtmd-cli` binary bundled as
 * `libllama_mtmd.so` inside `nativeLibraryDir` (compliant with Android 10-15 W^X policy).
 */
class OnDeviceLlamaRunner(
    private val nativeLibDir: File,
    private val modelsDir: File,
    private val cacheDir: File,
    private val timeoutSeconds: Long = 180L,
) : InferenceBackend {
    override val name: String = "llama.cpp-offline"

    val binaryFile: File
        get() = File(nativeLibDir, BINARY_NAME)

    fun isEngineAvailable(): Boolean = binaryFile.isFile && binaryFile.canExecute()

    fun areModelsReady(): Boolean =
        File(modelsDir, MODEL_Q4_FILENAME).let { it.isFile && it.length() > 0L } &&
            File(modelsDir, MMPROJ_FILENAME).let { it.isFile && it.length() > 0L }

    override fun infer(imageBytes: ByteArray, prompt: String): BackendResponse {
        check(isEngineAvailable()) { "Native llama.cpp binary ($BINARY_NAME) not found in ${nativeLibDir.absolutePath}." }
        val modelFile = File(modelsDir, MODEL_Q4_FILENAME)
        val mmprojFile = File(modelsDir, MMPROJ_FILENAME)
        check(modelFile.isFile && mmprojFile.isFile) {
            "Download Q4_K_M and mmproj-f16 first in Models tab."
        }

        val tmpDir = File(cacheDir, "infer").apply { mkdirs() }
        val imageFile = File(tmpDir, "input_${System.currentTimeMillis()}.jpg")
        imageFile.writeBytes(imageBytes)

        val threads = max(2, minOf(Runtime.getRuntime().availableProcessors() - 1, 6))
        val fullPrompt = "${AraDocPrompts.SYSTEM_PROMPT}\n\n$prompt"

        val start = System.nanoTime()
        val process = try {
            ProcessBuilder(
                binaryFile.absolutePath,
                "-m", modelFile.absolutePath,
                "--mmproj", mmprojFile.absolutePath,
                "--image", imageFile.absolutePath,
                "-p", fullPrompt,
                "-n", "512",
                "--temp", "0.0",
                "-t", threads.toString(),
                "--no-display-prompt",
            )
                .redirectErrorStream(false)
                .start()
        } catch (e: Exception) {
            imageFile.delete()
            throw e
        }

        try {
            val stdout = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                throw IllegalStateException("llama.cpp inference timed out after ${timeoutSeconds}s")
            }
            val exitCode = process.exitValue()
            if (exitCode != 0 && stdout.isBlank()) {
                val stderr = process.errorStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                throw IllegalStateException("llama.cpp exited with code $exitCode: ${stderr.take(240)}")
            }
            val latencyMs = (System.nanoTime() - start) / 1_000_000.0
            return BackendResponse(rawText = stdout.trim(), backend = name, latencyMs = latencyMs)
        } finally {
            imageFile.delete()
        }
    }

    companion object {
        const val BINARY_NAME: String = "libllama_mtmd.so"
        const val MODEL_Q4_FILENAME: String = "aradegdoc-vlm-2b-Q4_K_M.gguf"
        const val MMPROJ_FILENAME: String = "mmproj-aradegdoc-vlm-2b-f16.gguf"
        const val MIN_RECOMMENDED_RAM_GB: Double = 2.2

        fun getAvailableRamGb(context: Context): Double {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0.0
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            return info.availMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        }
    }
}
