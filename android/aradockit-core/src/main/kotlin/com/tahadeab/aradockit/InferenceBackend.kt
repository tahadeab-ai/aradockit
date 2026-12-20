package com.tahadeab.aradockit

data class BackendResponse(
    val rawText: String,
    val backend: String,
    val latencyMs: Double = 0.0,
    val meanLogprob: Double? = null,
)

/**
 * Abstraction for on-device llama.cpp JNI or local HTTP inference backends.
 */
interface InferenceBackend {
    val name: String
    fun infer(imageBytes: ByteArray, prompt: String): BackendResponse
}

/**
 * Deterministic offline backend for unit tests and Android UI previews.
 */
class MockInferenceBackend(
    private val rawResponse: String = CLEAN_ARABIC_RECEIPT_JSON,
) : InferenceBackend {
    override val name: String = "mock"

    override fun infer(imageBytes: ByteArray, prompt: String): BackendResponse =
        BackendResponse(rawText = rawResponse, backend = name, latencyMs = 1.2)

    companion object {
        val CLEAN_ARABIC_RECEIPT_JSON: String = """
            {
              "doc_type": "receipt",
              "vendor_or_org": "مؤسسة الأمل للتجارة",
              "document_id": "INV-2026-0142",
              "date_raw": "٢٠٢٦/٠٥/١٢",
              "date_iso": "2026-05-12",
              "currency": "YER",
              "total_raw": "١٤٥٠٠ ر.ي",
              "total_numeric": 14500.0,
              "tax_numeric": 0.0,
              "has_handwriting": false,
              "handwritten_note": null,
              "line_items": [
                {"description": "أرز بسمتي 10 كجم", "qty": 2.0, "unit_price": 7250.0, "line_total": 14500.0}
              ]
            }
        """.trimIndent()
    }
}
