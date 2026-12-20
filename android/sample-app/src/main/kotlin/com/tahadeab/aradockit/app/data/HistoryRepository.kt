package com.tahadeab.aradockit.app.data

import com.tahadeab.aradockit.DocRecord
import com.tahadeab.aradockit.ExtractionResult
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class HistoryEntry(
    val id: String,
    val timestampMs: Long,
    val imagePath: String?,
    val result: ExtractionResult,
)

/**
 * Pure file-based offline extraction history stored under `filesDir/history/`.
 */
class HistoryRepository(
    private val historyDir: File,
) {
    init {
        historyDir.mkdirs()
    }

    fun save(result: ExtractionResult, imageBytes: ByteArray? = null, id: String = UUID.randomUUID().toString()): HistoryEntry {
        historyDir.mkdirs()
        val now = System.currentTimeMillis()
        val imgFile = if (imageBytes != null && imageBytes.isNotEmpty()) {
            File(historyDir, "$id.jpg").apply { writeBytes(imageBytes) }
        } else {
            null
        }
        val entry = HistoryEntry(
            id = id,
            timestampMs = now,
            imagePath = imgFile?.absolutePath,
            result = result,
        )
        val meta = JSONObject().apply {
            put("id", entry.id)
            put("timestamp_ms", entry.timestampMs)
            put("image_path", entry.imagePath ?: JSONObject.NULL)
            put("confidence", result.confidence)
            put("abstain", result.abstain)
            put("schema_valid", result.schemaValid)
            put("model_version", result.modelVersion)
            put("backend", result.backend)
            put("latency_ms", result.latencyMs)
            put("abstained_fields", JSONArray(result.abstainedFields))
            put(
                "json",
                JSONObject().apply {
                    result.json.forEach { (k, v) ->
                        if (k != "line_items") put(k, v ?: JSONObject.NULL)
                    }
                },
            )
            put(
                "field_confidence",
                JSONObject().apply {
                    result.fieldConfidence.forEach { (k, v) -> put(k, v) }
                },
            )
        }
        File(historyDir, "$id.json").writeText(meta.toString(2), Charsets.UTF_8)
        return entry
    }

    fun listAll(): List<HistoryEntry> {
        val files = historyDir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        return files.mapNotNull { loadFromFile(it) }.sortedByDescending { it.timestampMs }
    }

    fun delete(id: String) {
        File(historyDir, "$id.json").delete()
        File(historyDir, "$id.jpg").delete()
    }

    fun clearAll() {
        historyDir.listFiles()?.forEach { it.delete() }
    }

    private fun loadFromFile(file: File): HistoryEntry? {
        return try {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val id = root.getString("id")
            val ts = root.getLong("timestamp_ms")
            val imgPath = if (root.isNull("image_path")) null else root.optString("image_path", null)
            val jsonObj = root.optJSONObject("json") ?: JSONObject()
            val fieldMap = linkedMapOf<String, Any?>()
            DocRecord.SCALAR_FIELDS.forEach { key ->
                fieldMap[key] = if (!jsonObj.has(key) || jsonObj.isNull(key)) null else jsonObj.get(key)
            }
            val fcObj = root.optJSONObject("field_confidence") ?: JSONObject()
            val fcMap = linkedMapOf<String, Double>()
            DocRecord.SCALAR_FIELDS.forEach { key ->
                fcMap[key] = fcObj.optDouble(key, 0.0)
            }
            val absArr = root.optJSONArray("abstained_fields") ?: JSONArray()
            val abstained = (0 until absArr.length()).map { absArr.getString(it) }
            val result = ExtractionResult(
                json = fieldMap,
                confidence = root.optDouble("confidence", 0.0),
                fieldConfidence = fcMap,
                abstain = root.optBoolean("abstain", true),
                abstainedFields = abstained,
                schemaValid = root.optBoolean("schema_valid", false),
                modelVersion = root.optString("model_version", "v2.1.1"),
                backend = root.optString("backend", "mock"),
                latencyMs = root.optDouble("latency_ms", 0.0),
            )
            HistoryEntry(id = id, timestampMs = ts, imagePath = imgPath, result = result)
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        fun toCsv(result: ExtractionResult): String {
            val headers = DocRecord.SCALAR_FIELDS + listOf("confidence", "abstain", "schema_valid", "model_version", "backend")
            val values = DocRecord.SCALAR_FIELDS.map { escapeCsv(result.json[it]?.toString() ?: "") } + listOf(
                result.confidence.toString(),
                result.abstain.toString(),
                result.schemaValid.toString(),
                escapeCsv(result.modelVersion),
                escapeCsv(result.backend),
            )
            return headers.joinToString(",") + "\n" + values.joinToString(",")
        }

        private fun escapeCsv(raw: String): String {
            return if (raw.contains(",") || raw.contains("\"") || raw.contains("\n")) {
                "\"${raw.replace("\"", "\"\"")}\""
            } else {
                raw
            }
        }
    }
}
