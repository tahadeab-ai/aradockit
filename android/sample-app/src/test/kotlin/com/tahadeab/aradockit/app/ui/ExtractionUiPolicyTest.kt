package com.tahadeab.aradockit.app.ui

import com.tahadeab.aradockit.app.data.InferenceMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtractionUiPolicyTest {
    private fun policy(
        mode: InferenceMode,
        loading: Boolean = false,
        engine: Boolean = false,
        preview: Boolean = true,
        backend: String? = null,
        error: Boolean = false,
    ) = extractionUiPolicy(mode, loading, engine, preview, backend, error)

    @Test
    fun demoOnlyOffersSyntheticSampleAndHidesRealPreview() {
        val state = policy(InferenceMode.DEMO, engine = true)
        assertTrue(state.showDemoAction)
        assertTrue(state.canRunDemo)
        assertFalse(state.showRealInput)
        assertFalse(state.canCapture)
        assertFalse(state.showPreview)
        assertFalse(state.canRotatePreview)
        assertFalse(state.canEditLanUrl)
    }

    @Test
    fun lanInputDoesNotRequireAnOfflineEngine() {
        val state = policy(InferenceMode.LOCAL_LAN)
        assertTrue(state.showRealInput)
        assertTrue(state.canCapture)
        assertTrue(state.canEditLanUrl)
        assertTrue(state.showPreview)
        assertTrue(state.canRotatePreview)
        assertFalse(state.showDemoAction)
    }

    @Test
    fun absentOfflineEngineDisablesKnownUnavailableCapture() {
        val state = policy(InferenceMode.OFFLINE, engine = false)
        assertTrue(state.showRealInput)
        assertFalse(state.canCapture)
        assertFalse(state.canEditLanUrl)
        assertFalse(state.canRunDemo)
    }

    @Test
    fun detectedEngineOnlyAllowsNormalBackendAdmission() {
        val state = policy(InferenceMode.OFFLINE, engine = true, preview = false)
        assertTrue(state.canCapture)
        assertFalse(state.showPreview)
        assertFalse(state.canRotatePreview)
        assertFalse(state.showResult)
    }

    @Test
    fun loadingDisablesAllSubmissionAndModeControlsAndHidesOldResults() {
        for (mode in InferenceMode.entries) {
            val state = policy(mode, loading = true, engine = true, backend = "mock")
            assertFalse(state.canChangeMode)
            assertFalse(state.canEditLanUrl)
            assertFalse(state.canRunDemo)
            assertFalse(state.canCapture)
            assertFalse(state.canRotatePreview)
            assertFalse(state.showResult)
            assertFalse(state.resultFromAnotherMode)
        }
    }

    @Test
    fun exactBackendIsRequiredForDisplayingCompletedResultInThisMode() {
        val cases = listOf(
            InferenceMode.DEMO to "mock",
            InferenceMode.LOCAL_LAN to "llama-server-lan",
            InferenceMode.OFFLINE to "llama.cpp-offline",
        )
        for ((mode, backend) in cases) {
            val state = policy(mode, backend = backend)
            assertTrue(state.showResult)
            assertFalse(state.resultFromAnotherMode)
        }
    }

    @Test
    fun mismatchedOrUnknownBackendIsNotMislabelledAsCurrentMode() {
        for ((mode, backend) in listOf(
            InferenceMode.DEMO to "llama.cpp-offline",
            InferenceMode.LOCAL_LAN to "mock",
            InferenceMode.OFFLINE to "llama-server-lan",
            InferenceMode.OFFLINE to "unknown",
        )) {
            val state = policy(mode, backend = backend)
            assertFalse(state.showResult)
            assertTrue(state.resultFromAnotherMode)
        }
    }

    @Test
    fun errorAndMissingResultKeepResultAreaEmpty() {
        val failed = policy(InferenceMode.LOCAL_LAN, backend = "llama-server-lan", error = true)
        assertFalse(failed.showResult)
        assertFalse(failed.resultFromAnotherMode)
        val missing = policy(InferenceMode.DEMO)
        assertFalse(missing.showResult)
        assertFalse(missing.resultFromAnotherMode)
    }

    @Test
    fun ramEstimateNeverTreatsUnknownAsReadyOrLow() {
        for (value in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertEquals(RamEstimate.UNKNOWN, classifyRamEstimate(value, 2.2))
        }
        assertEquals(RamEstimate.UNKNOWN, classifyRamEstimate(4.0, Double.NaN))
        assertEquals(RamEstimate.LOW, classifyRamEstimate(1.7, 2.2))
        assertEquals(RamEstimate.AT_LEAST_RECOMMENDED, classifyRamEstimate(2.2, 2.2))
        assertEquals(RamEstimate.AT_LEAST_RECOMMENDED, classifyRamEstimate(4.0, 2.2))
    }

    @Test
    fun invalidConfidenceDoesNotBecomeAZeroOrHundredPercentClaim() {
        for (value in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -0.1, 1.1)) {
            assertNull(displayConfidencePercent(value))
        }
        assertEquals(0, displayConfidencePercent(0.0) ?: -1)
        assertEquals(50, displayConfidencePercent(0.5) ?: -1)
        assertEquals(100, displayConfidencePercent(1.0) ?: -1)
    }
}
