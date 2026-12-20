package com.tahadeab.aradockit.app.data

import android.util.Base64
import com.tahadeab.aradockit.AraDocExtractor
import com.tahadeab.aradockit.AraDocPrompts
import com.tahadeab.aradockit.BackendResponse
import com.tahadeab.aradockit.ExtractionResult
import com.tahadeab.aradockit.InferenceBackend
import com.tahadeab.aradockit.MockInferenceBackend
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

enum class InferenceMode {
    DEMO,
    LOCAL_LAN,
    OFFLINE,
}

/**
 * Contract for a future native llama.cpp JNI `.so` bridge.
 */
interface NativeLlamaBridge {
    fun isLoaded(): Boolean
    fun infer(imageBytes: ByteArray, prompt: String, modelPath: String, mmprojPath: String): String
}

/**
 * Sends base64 image + v2.1.1 prompt to a local LAN `llama-server` OpenAI-compatible endpoint.
 */
class LlamaServerHttpBackend(
    private val baseUrl: String,
) : InferenceBackend {
    override val name: String = "llama-server-lan"

    override fun infer(imageBytes: ByteArray, prompt: String): BackendResponse {
        val url = "${baseUrl.trimEnd('/')}/v1/chat/completions"
        val encoded = Base64.encodeToString(imageBytes, Base64.NO_WRAP)
        val dataUri = "data:image/jpeg;base64,$encoded"

        val payload = JSONObject().apply {
            put("model", "aradegdoc-vlm")
            put("temperature", 0.0)
            put("max_tokens", 512)
            put(
                "messages",
                JSONArray().apply {
                    put(
                        JSONObject().apply {
                            put("role", "system")
                            put("content", AraDocPrompts.SYSTEM_PROMPT)
                        },
                    )
                    put(
                        JSONObject().apply {
                            put("role", "user")
                            put(
                                "content",
                                JSONArray().apply {
                                    put(
                                        JSONObject().apply {
                                            put("type", "text")
                                            put("text", prompt)
                                        },
                                    )
                                    put(
                                        JSONObject().apply {
                                            put("type", "image_url")
                                            put("image_url", JSONObject().put("url", dataUri))
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
        }

        val start = System.nanoTime()
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 120_000
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val root = JSONObject(body)
            val choices = root.optJSONArray("choices")
            val content = if (choices != null && choices.length() > 0) {
                choices.getJSONObject(0).getJSONObject("message").optString("content", "")
            } else {
                ""
            }
            val latencyMs = (System.nanoTime() - start) / 1_000_000.0
            return BackendResponse(rawText = content, backend = name, latencyMs = latencyMs)
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * Routes extraction across Demo (mock), Local LAN (llama-server), and Offline (native JNI).
 */
class InferenceRouter(
    private val downloadManager: ModelDownloadManager,
    private val nativeBridge: NativeLlamaBridge? = null,
) {
    fun run(
        mode: InferenceMode,
        imageBytes: ByteArray,
        lanServerUrl: String = "http://192.168.1.100:8080",
    ): Result<ExtractionResult> {
        return try {
            val backend: InferenceBackend = when (mode) {
                InferenceMode.DEMO -> MockInferenceBackend()
                InferenceMode.LOCAL_LAN -> LlamaServerHttpBackend(lanServerUrl)
                InferenceMode.OFFLINE -> {
                    val hasModel = downloadManager.isInstalled("aradegdoc-vlm-2b-Q4_K_M.gguf") &&
                        downloadManager.isInstalled("mmproj-aradegdoc-vlm-2b-f16.gguf")
                    if (!hasModel) {
                        return Result.failure(
                            IllegalStateException("Download Q4_K_M and mmproj-f16 first in Models tab."),
                        )
                    }
                    val bridge = nativeBridge
                    if (bridge == null || !bridge.isLoaded()) {
                        return Result.failure(
                            IllegalStateException(
                                "Native llama.cpp library not loaded in this thin APK. Use Local LAN or Demo mode.",
                            ),
                        )
                    }
                    object : InferenceBackend {
                        override val name: String = "on-device-jni"
                        override fun infer(imageBytes: ByteArray, prompt: String): BackendResponse {
                            val t0 = System.nanoTime()
                            val raw = bridge.infer(
                                imageBytes = imageBytes,
                                prompt = prompt,
                                modelPath = "aradegdoc-vlm-2b-Q4_K_M.gguf",
                                mmprojPath = "mmproj-aradegdoc-vlm-2b-f16.gguf",
                            )
                            return BackendResponse(raw, name, (System.nanoTime() - t0) / 1_000_000.0)
                        }
                    }
                }
            }
            Result.success(AraDocExtractor(backend = backend).extract(imageBytes))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
