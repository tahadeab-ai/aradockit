package com.tahadeab.aradockit

import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

data class RegistryArtifact(
    val filename: String,
    val role: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
)

/**
 * Lightweight OTA manifest parser/verifier pointing to `edge-modelops-registry` (`model-v1.0.4`).
 */
class ModelRegistryClient(
    val manifestUrl: String = DEFAULT_MANIFEST_URL,
) {
    fun parseModelArtifacts(manifestJson: String, modelId: String = DEFAULT_MODEL_ID): List<RegistryArtifact> {
        val root = JSONObject(manifestJson)
        val models = root.getJSONArray("models")
        for (i in 0 until models.length()) {
            val model = models.getJSONObject(i)
            if (model.getString("id") != modelId) continue
            val artifacts = model.getJSONArray("artifacts")
            return (0 until artifacts.length()).map { j ->
                val a = artifacts.getJSONObject(j)
                RegistryArtifact(
                    filename = a.getString("filename"),
                    role = a.getString("role"),
                    url = a.getString("url"),
                    sizeBytes = a.getLong("size_bytes"),
                    sha256 = a.getString("sha256").lowercase(),
                )
            }
        }
        return emptyList()
    }

    fun verifySha256(file: File, expectedSha256: String): Boolean {
        if (!file.isFile) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        return actual.equals(expectedSha256, ignoreCase = true)
    }

    companion object {
        const val DEFAULT_MODEL_ID: String = "aradegdoc-vlm-2b"
        const val REGISTRY_RELEASE: String = "model-v1.0.4"
        const val DEFAULT_MANIFEST_URL: String =
            "https://raw.githubusercontent.com/tahadeab-ai/edge-modelops-registry/model-v1.0.4/registry/manifest.json"
    }
}
