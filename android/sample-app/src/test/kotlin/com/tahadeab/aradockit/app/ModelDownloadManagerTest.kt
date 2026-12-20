package com.tahadeab.aradockit.app

import com.sun.net.httpserver.HttpServer
import com.tahadeab.aradockit.RegistryArtifact
import com.tahadeab.aradockit.app.data.ArtifactStatus
import com.tahadeab.aradockit.app.data.ModelDownloadManager
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest

class ModelDownloadManagerTest {
    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun httpRangeResumeAndSha256VerificationPass() = runTest {
        val payload = "AraDegDoc-v2.1.1-sample-gguf-bytes-0123456789".toByteArray(Charsets.UTF_8)
        val expectedHash = sha256(payload)
        var sawRangeHeader = false

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/model.gguf") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            if (range != null && range.startsWith("bytes=")) {
                sawRangeHeader = true
                val start = range.removePrefix("bytes=").removeSuffix("-").toInt()
                val slice = payload.copyOfRange(start, payload.size)
                exchange.responseHeaders.add("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                exchange.sendResponseHeaders(206, slice.size.toLong())
                exchange.responseBody.use { it.write(slice) }
            } else {
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
        }
        server.start()

        try {
            val port = server.address.port
            val dir = Files.createTempDirectory("aradockit-dl-test").toFile()
            // Pre-seed partial file with the first 10 bytes to exercise HTTP Range resume.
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
            server.stop(0)
        }
    }

    @Test
    fun sha256MismatchDeletesPartFileAndReportsError() = runTest {
        val payload = "corrupt-bytes".toByteArray(Charsets.UTF_8)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/bad.gguf") { exchange ->
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()

        try {
            val port = server.address.port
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
            server.stop(0)
        }
    }
}
