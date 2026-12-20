package com.tahadeab.aradockit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AraDocKitTest {
    @Test
    fun cleanArabicReceiptHighConfidence() {
        val extractor = AraDocExtractor(backend = MockInferenceBackend())
        val result = extractor.extract(byteArrayOf(1, 2, 3))
        assertTrue(result.schemaValid)
        assertFalse(result.abstain)
        assertTrue(result.confidence >= 0.85)
        assertEquals("YER", result.json["currency"])
        assertTrue("handwritten_note" in result.abstainedFields)
    }

    @Test
    fun degradedAllNullAbstains() {
        val raw = """
            {
              "doc_type": null, "vendor_or_org": null, "document_id": null,
              "date_raw": null, "date_iso": null, "currency": null,
              "total_raw": null, "total_numeric": null, "tax_numeric": null,
              "has_handwriting": null, "handwritten_note": null, "line_items": []
            }
        """.trimIndent()
        val result = AraDocExtractor(MockInferenceBackend(raw)).extract(byteArrayOf())
        assertTrue(result.schemaValid)
        assertTrue(result.abstain)
        assertEquals(0.0, result.confidence)
    }

    @Test
    fun otherCurrencyIsAccepted() {
        val raw = """
            {"doc_type": "invoice", "currency": "OTHER", "total_raw": "250 EGP", "total_numeric": 250.0}
        """.trimIndent()
        val result = AraDocExtractor(MockInferenceBackend(raw)).extract(byteArrayOf())
        assertTrue(result.schemaValid)
        assertEquals("OTHER", result.json["currency"])
    }

    @Test
    fun numericMismatchPenalizesConfidence() {
        val raw = """
            {
              "doc_type": "invoice", "vendor_or_org": "Al-Noor", "document_id": "INV-9",
              "date_raw": "2026-01-10", "date_iso": "2026-01-10", "currency": "USD",
              "total_raw": "120.00 USD", "total_numeric": 999.0, "line_items": []
            }
        """.trimIndent()
        val result = AraDocExtractor(MockInferenceBackend(raw)).extract(byteArrayOf())
        assertTrue(result.schemaValid)
        assertTrue((result.fieldConfidence["total_raw"] ?: 1.0) < 0.5)
        assertTrue((result.fieldConfidence["total_numeric"] ?: 1.0) < 0.5)
        assertTrue(result.confidence < 0.65)
    }

    @Test
    fun malformedJsonAbstainsWithZeroConfidence() {
        val result = AraDocExtractor(MockInferenceBackend("{not valid json")).extract(byteArrayOf())
        assertFalse(result.schemaValid)
        assertTrue(result.abstain)
        assertEquals(0.0, result.confidence)
        assertTrue(result.json.isEmpty())
    }

    @Test
    fun modelRegistryClientParsesArtifacts() {
        val manifest = """
            {
              "models": [
                {
                  "id": "aradegdoc-vlm-2b",
                  "artifacts": [
                    {
                      "filename": "aradegdoc-vlm-2b-lora-f16.gguf",
                      "role": "lora",
                      "url": "https://huggingface.co/tahadhiab/aradegdoc-vlm-gguf/resolve/v2.1.1/aradegdoc-vlm-2b-lora-f16.gguf",
                      "size_bytes": 21837600,
                      "sha256": "f8b402979d1dd916140e04383c63e2d72b8cf28f5034dfe1946f5a27360d11b3"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val artifacts = ModelRegistryClient().parseModelArtifacts(manifest)
        assertEquals(1, artifacts.size)
        assertEquals("aradegdoc-vlm-2b-lora-f16.gguf", artifacts[0].filename)
        assertEquals(21837600L, artifacts[0].sizeBytes)
        assertEquals("f8b402979d1dd916140e04383c63e2d72b8cf28f5034dfe1946f5a27360d11b3", artifacts[0].sha256)
    }
}
