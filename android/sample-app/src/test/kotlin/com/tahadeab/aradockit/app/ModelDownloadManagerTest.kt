package com.tahadeab.aradockit.app

import com.tahadeab.aradockit.RegistryArtifact
import com.tahadeab.aradockit.app.data.ArtifactStatus
import com.tahadeab.aradockit.app.data.ModelDownloadManager
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.concurrent.thread

class ModelDownloadManagerTest {
    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun startMiniServer(payload: ByteArray, onRange: (String?) -> Unit): ServerSocket {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            try {
                server.accept().use { socket ->
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                    var rangeHeader: String? = null
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Range:", ignoreCase = true)) {
                            rangeHeader = line.substringAfter(":").trim()
                        }
                    }
                    onRange(rangeHeader)
                    val out = socket.getOutputStream()
                    if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                        val start = rangeHeader.removePrefix("bytes=").removeSuffix("-").toInt()
                        val slice = payload.copyOfRange(start, payload.size)
                        val headers = "HTTP/1.1 206 Partial Content\r\n" +
                            "Content-Range: bytes $start-${payload.size - 1}/${payload.size}\r\n" +
                            "Content-Length: ${slice.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        out.write(headers.toByteArray(Charsets.US_ASCII))
                        out.write(slice)
                    } else {
                        val headers = "HTTP/1.1 200 OK\r\n" +
                            "Content-Length: ${payload.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        out.write(headers.toByteArray(Charsets.US_ASCII))
                        out.write(payload)
                    }
                    out.flush()
                }
            } catch (_: Exception) {
                // Socket closed at end of test.
            }
        }
        return server
    }

    @Test
    fun httpRangeResumeAndSha256VerificationPass() = runTest {
        val payload = "AraDegDoc-v2.1.1-sample-gguf-bytes-0123456789".toByteArray(Charsets.UTF_8)
        val expectedHash = sha256(payload)
        var sawRangeHeader = false

        val server = startMiniServer(payload) { range ->
            if (range != null && range.startsWith("bytes=10-")) {
                sawRangeHeader = true
            }
        }

        try {
            val port = server.localPort
            val dir = Files.createTempDirectory("aradockit-dl-test").toFile()
            File(dir, "model.gguf.part").writeBytes(payload.copyOfRange(0, 10))

            val artifact = RegistryArtifact(
                filename = "model.gguf",
                role = "weights",
                url = "http://127.0.0.1:$port/model.gguf",
                sizeBytes = payload.size.toLong(),
                sha256 = expectedHash,
            )
            val manager = ModelDownloadManager(modelsDir = dir, artifacts = listOf(artifact))
            val result = manager.download("model.gguf")

            assertTrue(sawRangeHeader)
            assertTrue(result.isSuccess)
            val file = result.getOrThrow()
            assertEquals("model.gguf", file.name)
            assertEquals(payload.size.toLong(), file.length())
            assertEquals(ArtifactStatus.INSTALLED, manager.states.value["model.gguf"]?.status)
            dir.deleteRecursively()
        } finally {
            server.close()
        }
    }

    @Test
    fun sha256MismatchDeletesPartFileAndReportsError() = runTest {
        val payload = "corrupt-bytes".toByteArray(Charsets.UTF_8)
        val server = startMiniServer(payload) {}

        try {
            val port = server.localPort
            val dir = Files.createTempDirectory("aradockit-bad-test").toFile()
            val artifact = RegistryArtifact(
                filename = "bad.gguf",
                role = "weights",
                url = "http://127.0.0.1:$port/bad.gguf",
                sizeBytes = payload.size.toLong(),
                sha256 = "0".repeat(64),
            )
            val manager = ModelDownloadManager(modelsDir = dir, artifacts = listOf(artifact))
            val result = manager.download("bad.gguf")

            assertTrue(result.isFailure)
            assertEquals(ArtifactStatus.ERROR, manager.states.value["bad.gguf"]?.status)
            assertTrue(!File(dir, "bad.gguf.part").exists())
            assertTrue(!File(dir, "bad.gguf").exists())
            dir.deleteRecursively()
        } finally {
            server.close()
        }
    }
}
