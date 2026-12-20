package com.tahadeab.aradockit.app.data

import com.tahadeab.aradockit.ModelRegistryClient
import com.tahadeab.aradockit.RegistryArtifact
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

enum class ArtifactStatus {
    IDLE,
    DOWNLOADING,
    PAUSED,
    VERIFYING,
    INSTALLED,
    ERROR,
}

data class ArtifactUiState(
    val artifact: RegistryArtifact,
    val status: ArtifactStatus = ArtifactStatus.IDLE,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = artifact.sizeBytes,
    val errorMessage: String? = null,
) {
    val progressPercent: Int
        get() = if (totalBytes > 0L) ((bytesDownloaded * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
}

/**
 * Resilient OTA GGUF download manager with HTTP Range pause/resume and SHA-256 verification.
 */
class ModelDownloadManager(
    private val modelsDir: File,
    private val registryClient: ModelRegistryClient = ModelRegistryClient(),
    private val artifacts: List<RegistryArtifact> = DEFAULT_V2_1_1_ARTIFACTS,
) {
    private val _states = MutableStateFlow(
        artifacts.associate { it.filename to initialState(it) },
    )
    val states: StateFlow<Map<String, ArtifactUiState>> = _states.asStateFlow()

    private val activeJobs = mutableMapOf<String, Job>()

    init {
        modelsDir.mkdirs()
    }

    private fun initialState(artifact: RegistryArtifact): ArtifactUiState {
        val finalFile = File(modelsDir, artifact.filename)
        val partFile = File(modelsDir, "${artifact.filename}.part")
        return when {
            finalFile.isFile && finalFile.length() > 0L -> ArtifactUiState(
                artifact = artifact,
                status = ArtifactStatus.INSTALLED,
                bytesDownloaded = finalFile.length(),
                totalBytes = finalFile.length(),
            )
            partFile.isFile && partFile.length() > 0L -> ArtifactUiState(
                artifact = artifact,
                status = ArtifactStatus.PAUSED,
                bytesDownloaded = partFile.length(),
                totalBytes = artifact.sizeBytes,
            )
            else -> ArtifactUiState(artifact = artifact)
        }
    }

    fun isInstalled(filename: String): Boolean =
        File(modelsDir, filename).let { it.isFile && it.length() > 0L }

    fun totalStorageUsedBytes(): Long =
        modelsDir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L

    fun pause(filename: String) {
        activeJobs.remove(filename)?.cancel()
        _states.update { map ->
            val cur = map[filename] ?: return@update map
            if (cur.status == ArtifactStatus.DOWNLOADING) {
                map + (filename to cur.copy(status = ArtifactStatus.PAUSED))
            } else {
                map
            }
        }
    }

    fun delete(filename: String) {
        activeJobs.remove(filename)?.cancel()
        File(modelsDir, filename).delete()
        File(modelsDir, "$filename.part").delete()
        _states.update { map ->
            val cur = map[filename] ?: return@update map
            map + (filename to ArtifactUiState(artifact = cur.artifact, status = ArtifactStatus.IDLE))
        }
    }

    suspend fun download(filename: String): Result<File> = withContext(Dispatchers.IO) {
        val current = _states.value[filename]
            ?: return@withContext Result.failure(IllegalArgumentException("Unknown artifact: $filename"))
        val artifact = current.artifact
        val partFile = File(modelsDir, "${artifact.filename}.part")
        val finalFile = File(modelsDir, artifact.filename)

        val job = currentCoroutineContext()[Job]
        if (job != null) activeJobs[filename] = job

        val existingBytes = if (partFile.isFile) partFile.length() else 0L
        updateState(filename) {
            it.copy(
                status = ArtifactStatus.DOWNLOADING,
                bytesDownloaded = existingBytes,
                errorMessage = null,
            )
        }

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(artifact.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                if (existingBytes > 0L) {
                    setRequestProperty("Range", "bytes=$existingBytes-")
                }
            }
            val code = conn.responseCode
            val resume = code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
            if (!resume && code != HttpURLConnection.HTTP_OK) {
                val msg = "HTTP $code"
                updateState(filename) { it.copy(status = ArtifactStatus.ERROR, errorMessage = msg) }
                return@withContext Result.failure(IllegalStateException(msg))
            }

            var downloaded = if (resume) existingBytes else 0L
            val contentLength = conn.contentLengthLong
            val total = when {
                resume && contentLength > 0L -> existingBytes + contentLength
                contentLength > 0L -> contentLength
                else -> artifact.sizeBytes
            }

            conn.inputStream.use { input ->
                FileOutputStream(partFile, resume).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        updateState(filename) {
                            it.copy(
                                status = ArtifactStatus.DOWNLOADING,
                                bytesDownloaded = downloaded,
                                totalBytes = total,
                            )
                        }
                    }
                }
            }

            updateState(filename) { it.copy(status = ArtifactStatus.VERIFYING) }
            val verified = registryClient.verifySha256(partFile, artifact.sha256)
            if (!verified) {
                partFile.delete()
                val msg = "SHA-256 mismatch"
                updateState(filename) {
                    it.copy(status = ArtifactStatus.ERROR, bytesDownloaded = 0L, errorMessage = msg)
                }
                return@withContext Result.failure(SecurityException(msg))
            }

            if (finalFile.exists()) finalFile.delete()
            val moved = partFile.renameTo(finalFile)
            if (!moved) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }

            updateState(filename) {
                it.copy(
                    status = ArtifactStatus.INSTALLED,
                    bytesDownloaded = finalFile.length(),
                    totalBytes = finalFile.length(),
                    errorMessage = null,
                )
            }
            Result.success(finalFile)
        } catch (ce: CancellationException) {
            updateState(filename) { it.copy(status = ArtifactStatus.PAUSED) }
            throw ce
        } catch (e: Exception) {
            updateState(filename) {
                it.copy(status = ArtifactStatus.ERROR, errorMessage = e.message ?: "Download failed")
            }
            Result.failure(e)
        } finally {
            conn?.disconnect()
            activeJobs.remove(filename)
        }
    }

    private fun updateState(filename: String, transform: (ArtifactUiState) -> ArtifactUiState) {
        _states.update { map ->
            val cur = map[filename] ?: return@update map
            map + (filename to transform(cur))
        }
    }

    companion object {
        val DEFAULT_V2_1_1_ARTIFACTS: List<RegistryArtifact> = listOf(
            RegistryArtifact(
                filename = "aradegdoc-vlm-2b-Q4_K_M.gguf",
                role = "weights",
                url = "https://huggingface.co/tahadhiab/aradegdoc-vlm-gguf/resolve/v2.1.1/aradegdoc-vlm-2b-Q4_K_M.gguf",
                sizeBytes = 1_285_213_152L,
                sha256 = "94b1aef6396ac150059938063e679c28d2a1edf11dfe12954912a5cb81ebeb48",
            ),
            RegistryArtifact(
                filename = "mmproj-aradegdoc-vlm-2b-f16.gguf",
                role = "mmproj",
                url = "https://huggingface.co/tahadhiab/aradegdoc-vlm-gguf/resolve/v2.1.1/mmproj-aradegdoc-vlm-2b-f16.gguf",
                sizeBytes = 668_226_592L,
                sha256 = "b556f18de1239d806dd91fea86df385d17951a682e6455e5b1e75554c7eb1bf2",
            ),
            RegistryArtifact(
                filename = "aradegdoc-vlm-2b-lora-f16.gguf",
                role = "lora",
                url = "https://huggingface.co/tahadhiab/aradegdoc-vlm-gguf/resolve/v2.1.1/aradegdoc-vlm-2b-lora-f16.gguf",
                sizeBytes = 21_837_600L,
                sha256 = "f8b402979d1dd916140e04383c63e2d72b8cf28f5034dfe1946f5a27360d11b3",
            ),
        )
    }
}
