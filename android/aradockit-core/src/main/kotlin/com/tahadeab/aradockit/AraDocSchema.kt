package com.tahadeab.aradockit

/**
 * Canonical AraDegDoc-Bench v2.1.1 document types and currency codes.
 */
enum class DocType(val wireValue: String) {
    INVOICE("invoice"),
    RECEIPT("receipt"),
    HYBRID_FORM("hybrid_form");

    companion object {
        fun fromWire(value: String?): DocType? =
            value?.let { v -> entries.firstOrNull { it.wireValue == v } }
    }
}

enum class CurrencyCode(val wireValue: String) {
    SAR("SAR"),
    YER("YER"),
    AED("AED"),
    USD("USD"),
    OTHER("OTHER");

    companion object {
        fun fromWire(value: String?): CurrencyCode? =
            value?.let { v -> entries.firstOrNull { it.wireValue == v } }
    }
}

data class LineItem(
    val description: String? = null,
    val qty: Double? = null,
    val unitPrice: Double? = null,
    val lineTotal: Double? = null,
)

/**
 * Canonical 11-field + line_items extraction target matching Python `DocRecord`.
 */
data class DocRecord(
    val docType: DocType? = null,
    val vendorOrOrg: String? = null,
    val documentId: String? = null,
    val dateRaw: String? = null,
    val dateIso: String? = null,
    val currency: CurrencyCode? = null,
    val totalRaw: String? = null,
    val totalNumeric: Double? = null,
    val taxNumeric: Double? = null,
    val hasHandwriting: Boolean? = null,
    val handwrittenNote: String? = null,
    val lineItems: List<LineItem> = emptyList(),
) {
    fun toFieldMap(): Map<String, Any?> = linkedMapOf(
        "doc_type" to docType?.wireValue,
        "vendor_or_org" to vendorOrOrg,
        "document_id" to documentId,
        "date_raw" to dateRaw,
        "date_iso" to dateIso,
        "currency" to currency?.wireValue,
        "total_raw" to totalRaw,
        "total_numeric" to totalNumeric,
        "tax_numeric" to taxNumeric,
        "has_handwriting" to hasHandwriting,
        "handwritten_note" to handwrittenNote,
    )

    companion object {
        val SCALAR_FIELDS: List<String> = listOf(
            "doc_type",
            "vendor_or_org",
            "document_id",
            "date_raw",
            "date_iso",
            "currency",
            "total_raw",
            "total_numeric",
            "tax_numeric",
            "has_handwriting",
            "handwritten_note",
        )

        val CORE_FIELDS: List<String> = listOf(
            "doc_type",
            "vendor_or_org",
            "document_id",
            "date_raw",
            "currency",
            "total_raw",
            "total_numeric",
        )
    }
}

/**
 * Structured extraction output matching Python `ExtractionResult`.
 */
data class ExtractionResult(
    val json: Map<String, Any?>,
    val confidence: Double,
    val fieldConfidence: Map<String, Double>,
    val abstain: Boolean,
    val abstainedFields: List<String>,
    val schemaValid: Boolean,
    val modelVersion: String = "v2.1.1",
    val backend: String,
    val latencyMs: Double = 0.0,
)
