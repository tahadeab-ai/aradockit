package com.tahadeab.aradockit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.json.JSONObject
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
    fun completeLocaleTotalPreservesFullValue() {
        val cases = listOf(
            "1,234.56 USD" to 1234.56,
            "1,234,567 YER" to 1234567.0,
            "١٬٢٣٤٫٥٦ ر.ي" to 1234.56,
            "١٬٢٣٤٬٥٦٧ ر.ي" to 1234567.0,
            "1.234,56 EUR" to 1234.56,
            "1.234.567 EUR" to 1234567.0,
            "-2.345,67 EUR" to -2345.67,
            "١٢٣٫٤٥٦" to 123.456,
            "۱۲٬۳۴۵٫۶۷" to 12345.67,
            "١٤٥٠٠ ر.ي" to 14500.0,
            "120.00 USD" to 120.0,
            "1,234 SAR" to 1234.0,
            "1.234 USD" to 1.234,
            "12,50 EUR" to 12.5,
            "0,123 EUR" to 0.123,
            "+250 EGP" to 250.0,
            "١٢٫٥٠ ريال" to 12.5,
            "123EUR" to 123.0,
            "الإجمالي: ١٢٣ ر.س" to 123.0,
            "USD \$123.45" to 123.45,
            "٢٥٠ ر.ي" to 250.0,
        )
        for ((raw, expected) in cases) {
            val parsed = CalibrationEngine.parseNumericFromRaw(raw) ?: error("Expected complete total")
            assertEquals(expected, parsed, 0.0, raw)
        }
    }

    @Test
    fun ambiguousOrMalformedTotalIsNotPartiallyParsed() {
        val cases = listOf(
            "1,23,456 YER",
            "1.234.56 EUR",
            "12,34.56 USD",
            "1234,567 USD",
            "1,234.56.78 USD",
            "١٬٢٣٤.٥٦",
            "1٬234.56",
            "1 234,56 EUR",
            "100 / 200 YER",
            "USD --123",
            "USD .5",
            "USD 123,",
            "1e3 USD",
            "−123 USD",
            "１２３ USD",
            "١٢٣ ريال ٤٥",
            "no printed amount",
            "USD − 123",
            "USD -- 123",
            "USD –123",
            "USD — 123",
            "(123.45)",
            "USD (123.45)",
            "1e USD",
            "1E",
            "1e+ USD",
            "1eUSD",
            "USD -\u200f 123",
            "USD −\u200e123",
            "1 . USD",
            "1 ٫ USD",
            "USD + 123",
            "123 USD -",
            "USD \u200f123",
            "9".repeat(129),
        )
        for (raw in cases) assertNull(CalibrationEngine.parseNumericFromRaw(raw), raw)
    }

    @Test
    fun totalCalibrationNoLongerRewardsTruncatedPrefix() {
        val cases = listOf(
            Triple("1,234,567 YER", 1234567.0, 1234.0),
            Triple("١٬٢٣٤٬٥٦٧ ر.ي", 1234567.0, 1234.0),
            Triple("1.234,56 EUR", 1234.56, 1.234),
        )
        for ((raw, correct, oldPrefix) in cases) {
            fun result(value: Double) = CalibrationEngine.calibrate(
                JSONObject().put("total_raw", raw).put("total_numeric", value).toString(),
                backend = "fixture", latencyMs = 2.0,
            )
            val exact = result(correct)
            val truncated = result(oldPrefix)
            assertTrue(exact.schemaValid && truncated.schemaValid)
            assertEquals(raw, exact.json["total_raw"])
            assertEquals(correct, exact.json["total_numeric"])
            assertEquals(0.9, exact.fieldConfidence["total_raw"] ?: -1.0, 0.0)
            assertEquals(0.9, exact.fieldConfidence["total_numeric"] ?: -1.0, 0.0)
            assertTrue((truncated.fieldConfidence["total_raw"] ?: 1.0) < 0.5)
            assertTrue((truncated.fieldConfidence["total_numeric"] ?: 1.0) < 0.5)
            assertTrue(truncated.confidence < exact.confidence)
            assertEquals(2.0, exact.latencyMs)
            assertEquals(2.0, truncated.latencyMs)
        }
    }

    @Test
    fun malformedTotalPenalizedButMissingOptionalTotalIsNot() {
        val rejected = listOf(
            "1,23,456 YER" to 1.23, "USD − 123" to 123.0,
            "(123.45)" to 123.45, "1e USD" to 1.0,
        )
        for ((raw, prefix) in rejected) {
            val malformed = CalibrationEngine.calibrate(
                JSONObject().put("total_raw", raw).put("total_numeric", prefix).toString(),
                backend = "fixture",
            )
            assertTrue(malformed.schemaValid)
            assertTrue((malformed.fieldConfidence["total_raw"] ?: 1.0) < 0.5)
            assertTrue((malformed.fieldConfidence["total_numeric"] ?: 1.0) < 0.5)
        }
        val cases = listOf(
            Triple(JSONObject().put("total_raw", "1,234,567 YER"), "total_raw", "total_numeric"),
            Triple(JSONObject().put("total_numeric", 1234567.0), "total_numeric", "total_raw"),
        )
        for ((payload, present, missing) in cases) {
            val result = CalibrationEngine.calibrate(payload.toString(), backend = "fixture")
            assertTrue(result.schemaValid)
            assertEquals(0.9, result.fieldConfidence[present] ?: -1.0, 0.0)
            assertEquals(0.0, result.fieldConfidence[missing] ?: -1.0, 0.0)
            assertTrue(missing in result.abstainedFields)
        }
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
