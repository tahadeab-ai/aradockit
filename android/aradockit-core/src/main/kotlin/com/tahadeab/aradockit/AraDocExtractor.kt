package com.tahadeab.aradockit

/**
 * High-level Kotlin/Android extractor mirroring Python `AraDocExtractor`.
 */
class AraDocExtractor(
    private val backend: InferenceBackend,
    private val modelVersion: String = "v2.1.1",
    private val abstainThreshold: Double = CalibrationEngine.DEFAULT_ABSTAIN_THRESHOLD,
) {
    fun extract(imageBytes: ByteArray): ExtractionResult {
        val response = backend.infer(imageBytes, AraDocPrompts.USER_PROMPT_HEADER)
        return CalibrationEngine.calibrate(
            rawText = response.rawText,
            backend = response.backend,
            modelVersion = modelVersion,
            abstainThreshold = abstainThreshold,
            latencyMs = response.latencyMs,
            meanLogprob = response.meanLogprob,
        )
    }
}
