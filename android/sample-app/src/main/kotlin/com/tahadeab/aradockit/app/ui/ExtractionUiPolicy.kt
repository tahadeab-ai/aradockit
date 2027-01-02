package com.tahadeab.aradockit.app.ui

import com.tahadeab.aradockit.app.data.InferenceMode

/**
 * UI presentation/action policy only. It does not authorize a model or a
 * provider, prove artifact availability, or replace process ownership.
 */
internal data class ExtractionUiPolicy(
    val canChangeMode: Boolean,
    val canEditLanUrl: Boolean,
    val showDemoAction: Boolean,
    val canRunDemo: Boolean,
    val showRealInput: Boolean,
    val canCapture: Boolean,
    val showPreview: Boolean,
    val canRotatePreview: Boolean,
    val showResult: Boolean,
    val resultFromAnotherMode: Boolean,
)

internal fun extractionUiPolicy(
    mode: InferenceMode,
    isLoading: Boolean,
    engineAvailable: Boolean,
    hasPreview: Boolean,
    resultBackend: String?,
    hasError: Boolean,
): ExtractionUiPolicy {
    val demo = mode == InferenceMode.DEMO
    val lan = mode == InferenceMode.LOCAL_LAN
    val showPreview = !demo && hasPreview
    val expectedBackend = when (mode) {
        InferenceMode.DEMO -> "mock"
        InferenceMode.LOCAL_LAN -> "llama-server-lan"
        InferenceMode.OFFLINE -> "llama.cpp-offline"
    }
    val canDisplayResult = resultBackend != null && !isLoading && !hasError
    return ExtractionUiPolicy(
        canChangeMode = !isLoading,
        canEditLanUrl = lan && !isLoading,
        showDemoAction = demo,
        canRunDemo = demo && !isLoading,
        showRealInput = !demo,
        // Engine existence is only one prerequisite. The actual engine and
        // exact model pair must still pass the normal backend checks.
        canCapture = !demo && !isLoading && (lan || engineAvailable),
        showPreview = showPreview,
        canRotatePreview = showPreview && !isLoading,
        showResult = canDisplayResult && resultBackend == expectedBackend,
        resultFromAnotherMode = canDisplayResult && resultBackend != expectedBackend,
    )
}

internal enum class RamEstimate { UNKNOWN, LOW, AT_LEAST_RECOMMENDED }

internal fun classifyRamEstimate(availableGb: Double, minimumGb: Double): RamEstimate =
    if (!availableGb.isFinite() || availableGb <= 0.0 ||
        !minimumGb.isFinite() || minimumGb <= 0.0
    ) RamEstimate.UNKNOWN
    else if (availableGb < minimumGb) RamEstimate.LOW
    else RamEstimate.AT_LEAST_RECOMMENDED

internal fun displayConfidencePercent(score: Double): Int? =
    if (score.isFinite() && score in 0.0..1.0) (score * 100.0).toInt() else null
