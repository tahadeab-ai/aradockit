package com.tahadeab.aradockit

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Deterministic Kotlin port of Python `aradockit.calibration`.
 */
object CalibrationEngine {
    const val DEFAULT_ABSTAIN_THRESHOLD: Double = 0.55

    private val FENCE_REGEX = Regex("^\\s*```(?:json)?\\s*(.*?)\\s*```\\s*$", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val ISO_DATE_REGEX = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    private val NUMBER_REGEX = Regex("-?\\d+(?:[.,]\\d+)?")

    private val ALLOWED_KEYS: Set<String> = (DocRecord.SCALAR_FIELDS + "line_items").toSet()
    private val ALLOWED_CURRENCIES: Set<String> = CurrencyCode.entries.map { it.wireValue }.toSet()

    fun stripMarkdownFences(rawText: String): String {
        val match = FENCE_REGEX.matchEntire(rawText)
        return match?.groupValues?.get(1)?.trim() ?: rawText.trim()
    }

    private fun normalizeArabicDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            sb.append(
                when (ch) {
                    '٠' -> '0'
                    '١' -> '1'
                    '٢' -> '2'
                    '٣' -> '3'
                    '٤' -> '4'
                    '٥' -> '5'
                    '٦' -> '6'
                    '٧' -> '7'
                    '٨' -> '8'
                    '٩' -> '9'
                    '٫' -> '.'
                    '٬' -> ','
                    else -> ch
                },
            )
        }
        return sb.toString()
    }

    private fun parseNumericFromRaw(rawValue: String): Double? {
        val normalized = normalizeArabicDigits(rawValue)
        val match = NUMBER_REGEX.find(normalized) ?: return null
        var token = match.value
        if (token.contains(",") && token.contains(".")) {
            token = token.replace(",", "")
        } else if (token.contains(",")) {
            val parts = token.split(",")
            token = if (parts.last().length == 3) token.replace(",", "") else token.replace(",", ".")
        }
        return token.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private fun isValidIsoDate(value: String): Boolean {
        if (!ISO_DATE_REGEX.matches(value)) return false
        return try {
            LocalDate.parse(value)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun checkTotalAgreement(totalRaw: String?, totalNumeric: Double?): Boolean? {
        if (totalRaw == null || totalNumeric == null) return null
        val parsed = parseNumericFromRaw(totalRaw) ?: return false
        val diff = abs(parsed - totalNumeric)
        return diff <= max(0.05, 0.01 * max(abs(parsed), abs(totalNumeric)))
    }

    private fun clamp01(value: Double): Double =
        max(0.0, min(1.0, round(value * 10_000.0) / 10_000.0))

    private fun invalidResult(
        backend: String,
        modelVersion: String,
        latencyMs: Double,
    ): ExtractionResult = ExtractionResult(
        json = emptyMap(),
        confidence = 0.0,
        fieldConfidence = DocRecord.SCALAR_FIELDS.associateWith { 0.0 },
        abstain = true,
        abstainedFields = DocRecord.SCALAR_FIELDS,
        schemaValid = false,
        modelVersion = modelVersion,
        backend = backend,
        latencyMs = max(0.0, latencyMs),
    )

    private fun optNullableString(obj: JSONObject, key: String): String? =
        if (!obj.has(key) || obj.isNull(key)) null else obj.getString(key)

    private fun optNullableDouble(obj: JSONObject, key: String): Double? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.getDouble(key).takeIf { it.isFinite() }
    }

    private fun optNullableBoolean(obj: JSONObject, key: String): Boolean? =
        if (!obj.has(key) || obj.isNull(key)) null else obj.getBoolean(key)

    fun calibrate(
        rawText: String,
        backend: String,
        modelVersion: String = "v2.1.1",
        abstainThreshold: Double = DEFAULT_ABSTAIN_THRESHOLD,
        latencyMs: Double = 0.0,
        meanLogprob: Double? = null,
    ): ExtractionResult {
        val cleaned = stripMarkdownFences(rawText)
        if (cleaned.isEmpty()) return invalidResult(backend, modelVersion, latencyMs)

        val obj = try {
            JSONObject(cleaned)
        } catch (_: Exception) {
            return invalidResult(backend, modelVersion, latencyMs)
        }

        // Strict schema check: forbid unknown keys.
        for (key in obj.keys()) {
            if (key !in ALLOWED_KEYS) {
                return invalidResult(backend, modelVersion, latencyMs)
            }
        }

        val docTypeStr = try { optNullableString(obj, "doc_type") } catch (_: Exception) {
            return invalidResult(backend, modelVersion, latencyMs)
        }
        val docType = if (docTypeStr == null) null else DocType.fromWire(docTypeStr)
            ?: return invalidResult(backend, modelVersion, latencyMs)

        val currencyStr = try { optNullableString(obj, "currency") } catch (_: Exception) {
            return invalidResult(backend, modelVersion, latencyMs)
        }
        val currency = if (currencyStr == null) null else CurrencyCode.fromWire(currencyStr)
            ?: return invalidResult(backend, modelVersion, latencyMs)

        val record = try {
            val items = mutableListOf<LineItem>()
            if (obj.has("line_items") && !obj.isNull("line_items")) {
                val arr: JSONArray = obj.getJSONArray("line_items")
                for (i in 0 until arr.length()) {
                    val itemObj = arr.getJSONObject(i)
                    items.add(
                        LineItem(
                            description = optNullableString(itemObj, "description"),
                            qty = optNullableDouble(itemObj, "qty"),
                            unitPrice = optNullableDouble(itemObj, "unit_price"),
                            lineTotal = optNullableDouble(itemObj, "line_total"),
                        ),
                    )
                }
            }
            DocRecord(
                docType = docType,
                vendorOrOrg = optNullableString(obj, "vendor_or_org"),
                documentId = optNullableString(obj, "document_id"),
                dateRaw = optNullableString(obj, "date_raw"),
                dateIso = optNullableString(obj, "date_iso"),
                currency = currency,
                totalRaw = optNullableString(obj, "total_raw"),
                totalNumeric = optNullableDouble(obj, "total_numeric"),
                taxNumeric = optNullableDouble(obj, "tax_numeric"),
                hasHandwriting = optNullableBoolean(obj, "has_handwriting"),
                handwrittenNote = optNullableString(obj, "handwritten_note"),
                lineItems = items,
            )
        } catch (_: Exception) {
            return invalidResult(backend, modelVersion, latencyMs)
        }

        val fieldMap = record.toFieldMap()
        val abstainedFields = DocRecord.SCALAR_FIELDS.filter { fieldMap[it] == null }
        val allCoreAbstained = DocRecord.CORE_FIELDS.all { fieldMap[it] == null }

        val totalOk = checkTotalAgreement(record.totalRaw, record.totalNumeric)
        val dateOk = record.dateIso?.let { isValidIsoDate(it) }
        val currencyOk = record.currency?.let { it.wireValue in ALLOWED_CURRENCIES }

        val logprobFactor = if (meanLogprob != null && meanLogprob.isFinite()) {
            clamp01(exp(min(0.0, meanLogprob)))
        } else {
            1.0
        }

        val fieldConfidence = linkedMapOf<String, Double>()
        for (field in DocRecord.SCALAR_FIELDS) {
            if (fieldMap[field] == null) {
                fieldConfidence[field] = 0.0
                continue
            }
            var score = 0.90
            if ((field == "total_raw" || field == "total_numeric") && totalOk == false) {
                score -= 0.55
            } else if (field == "date_iso" && dateOk == false) {
                score -= 0.60
            } else if (field == "currency" && currencyOk == false) {
                score -= 0.60
            }
            fieldConfidence[field] = clamp01(score * logprobFactor)
        }

        val presentCore = DocRecord.CORE_FIELDS.filter { fieldMap[it] != null }
        val coreCoverage = presentCore.size.toDouble() / DocRecord.CORE_FIELDS.size.toDouble()

        val docConfidence = if (allCoreAbstained) {
            0.0
        } else {
            val meanPresentCore = presentCore.sumOf { fieldConfidence[it] ?: 0.0 } / presentCore.size
            var score = 0.55 * meanPresentCore + 0.45 * coreCoverage
            if (totalOk == false) score -= 0.25
            if (dateOk == false) score -= 0.15
            if (currencyOk == false) score -= 0.15
            clamp01(score)
        }

        val abstain = allCoreAbstained || docConfidence < abstainThreshold
        val outputJson = LinkedHashMap<String, Any?>(fieldMap)
        outputJson["line_items"] = record.lineItems

        return ExtractionResult(
            json = outputJson,
            confidence = docConfidence,
            fieldConfidence = fieldConfidence,
            abstain = abstain,
            abstainedFields = abstainedFields,
            schemaValid = true,
            modelVersion = modelVersion,
            backend = backend,
            latencyMs = max(0.0, latencyMs),
        )
    }
}
