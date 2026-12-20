package com.tahadeab.aradockit.app

import com.tahadeab.aradockit.ExtractionResult
import com.tahadeab.aradockit.app.data.HistoryRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class HistoryRepositoryTest {
    private fun sampleResult() = ExtractionResult(
        json = linkedMapOf(
            "doc_type" to "receipt",
            "vendor_or_org" to "Al-Amal Trading, Inc.",
            "document_id" to "INV-42",
            "date_raw" to "2026-05-12",
            "date_iso" to "2026-05-12",
            "currency" to "YER",
            "total_raw" to "14500 YER",
            "total_numeric" to 14500.0,
            "tax_numeric" to 0.0,
            "has_handwriting" to false,
            "handwritten_note" to null,
        ),
        confidence = 0.945,
        fieldConfidence = mapOf(
            "doc_type" to 0.9,
            "vendor_or_org" to 0.9,
            "handwritten_note" to 0.0,
        ),
        abstain = false,
        abstainedFields = listOf("handwritten_note"),
        schemaValid = true,
        modelVersion = "v2.1.1",
        backend = "mock",
        latencyMs = 1.2,
    )

    @Test
    fun saveListDeleteAndClearAll() {
        val dir = Files.createTempDirectory("aradockit-history-test").toFile()
        try {
            val repo = HistoryRepository(dir)
            val saved = repo.save(sampleResult(), imageBytes = byteArrayOf(1, 2, 3), id = "entry-1")
            assertEquals("entry-1", saved.id)

            val list = repo.listAll()
            assertEquals(1, list.size)
            assertEquals("YER", list[0].result.json["currency"])
            assertEquals(0.945, list[0].result.confidence, 0.001)

            repo.delete("entry-1")
            assertTrue(repo.listAll().isEmpty())

            repo.save(sampleResult(), id = "entry-2")
            repo.clearAll()
            assertTrue(repo.listAll().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun csvExportQuotesCommasAndIncludesMetadata() {
        val csv = HistoryRepository.toCsv(sampleResult())
        val lines = csv.lines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].contains("vendor_or_org"))
        assertTrue(lines[0].endsWith("confidence,abstain,schema_valid,model_version,backend"))
        assertTrue(lines[1].contains("\"Al-Amal Trading, Inc.\""))
        assertTrue(lines[1].contains("0.945,false,true,v2.1.1,mock"))
    }
}
