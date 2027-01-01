package com.tahadeab.aradockit.app.data

import com.tahadeab.aradockit.app.data.ExtractionInputOwner.Kind
import com.tahadeab.aradockit.app.data.ExtractionInputOwner.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtractionInputOwnerTest {
    @Test
    fun offlineCameraKeepsOriginalRouteThroughPermissionPickerAndDecode() {
        val owner = ExtractionInputOwner()
        var currentMode = InferenceMode.OFFLINE
        var currentUrl = "http://initial.invalid"
        val request = requireNotNull(owner.begin(Kind.CAMERA, currentMode, currentUrl))

        currentMode = InferenceMode.LOCAL_LAN
        currentUrl = "https://other.invalid"
        assertSame(request, owner.current(Phase.PERMISSION))
        assertNull(owner.begin(Kind.GALLERY, currentMode, currentUrl))
        assertTrue(owner.cameraPermissionGranted(request))
        assertSame(request, owner.current(Phase.CAMERA_RESULT))

        currentMode = InferenceMode.DEMO
        assertNull(owner.begin(Kind.DEMO, currentMode, currentUrl))
        assertTrue(owner.cameraImageReturned(request))
        assertTrue(owner.decoded(request))
        assertTrue(owner.beginInference(request))
        assertEquals(InferenceMode.OFFLINE, request.mode)
        assertEquals("http://initial.invalid", request.lanUrl)
        assertEquals(Kind.CAMERA, request.kind)
    }

    @Test
    fun lanGalleryKeepsExactInitiallySelectedUrlAfterPickerAndDecode() {
        val owner = ExtractionInputOwner()
        var endpoint = "https://initial.invalid/path"
        val request = requireNotNull(owner.begin(Kind.GALLERY, InferenceMode.LOCAL_LAN, endpoint))
        endpoint = "https://changed.invalid"
        assertNull(owner.begin(Kind.GALLERY, InferenceMode.LOCAL_LAN, endpoint))
        assertTrue(owner.galleryImageReturned(request))
        endpoint = "https://changed-again.invalid"
        assertNull(owner.begin(Kind.GALLERY, InferenceMode.LOCAL_LAN, endpoint))
        assertTrue(owner.decoded(request))
        assertTrue(owner.beginInference(request))
        assertEquals("https://initial.invalid/path", request.lanUrl)
        assertEquals(InferenceMode.LOCAL_LAN, request.mode)
    }

    @Test
    fun realInputCannotEnterDemoAndDemoCannotEnterRealModes() {
        val owner = ExtractionInputOwner()
        assertNull(owner.begin(Kind.CAMERA, InferenceMode.DEMO, ""))
        assertNull(owner.begin(Kind.GALLERY, InferenceMode.DEMO, ""))
        assertNull(owner.begin(Kind.DEMO, InferenceMode.OFFLINE, ""))
        assertNull(owner.begin(Kind.DEMO, InferenceMode.LOCAL_LAN, ""))
        assertFalse(owner.isBusy)
        val request = requireNotNull(owner.begin(Kind.DEMO, InferenceMode.DEMO, ""))
        assertTrue(owner.beginInference(request))
        assertEquals(Kind.DEMO, request.kind)
    }

    @Test
    fun callbackCannotAdvanceWrongStageOrReplayDecodeOrDispatch() {
        val owner = ExtractionInputOwner()
        val request = requireNotNull(owner.begin(Kind.CAMERA, InferenceMode.OFFLINE, ""))
        assertFalse(owner.galleryImageReturned(request))
        assertFalse(owner.cameraImageReturned(request))
        assertFalse(owner.decoded(request))
        assertFalse(owner.beginInference(request))
        assertTrue(owner.cameraPermissionGranted(request))
        assertFalse(owner.cameraPermissionGranted(request))
        assertFalse(owner.galleryImageReturned(request))
        assertTrue(owner.cameraImageReturned(request))
        assertFalse(owner.cameraImageReturned(request))
        assertFalse(owner.beginInference(request))
        assertTrue(owner.decoded(request))
        assertFalse(owner.decoded(request))
        assertTrue(owner.beginInference(request))
        assertFalse(owner.beginInference(request))
        assertSame(request, owner.current(Phase.INFERENCE))
    }

    @Test
    fun ownershipRemainsBusyUntilExactRequestFinishesAfterInferenceAndPersistence() {
        val owner = ExtractionInputOwner()
        val request = requireNotNull(owner.begin(Kind.DEMO, InferenceMode.DEMO, ""))
        assertTrue(owner.isBusy)
        assertTrue(owner.beginInference(request))
        assertNull(owner.begin(Kind.CAMERA, InferenceMode.OFFLINE, ""))
        assertNull(owner.begin(Kind.DEMO, InferenceMode.DEMO, ""))
        assertTrue(owner.finish(request))
        assertFalse(owner.isBusy)
        assertNull(owner.current(Phase.INFERENCE))
    }

    @Test
    fun cancellationAndLateOldRequestCannotAlterNextSelection() {
        val owner = ExtractionInputOwner()
        val old = requireNotNull(owner.begin(Kind.GALLERY, InferenceMode.LOCAL_LAN, "https://old.invalid"))
        assertTrue(owner.galleryImageReturned(old))
        assertTrue(owner.finish(old))
        val next = requireNotNull(owner.begin(Kind.GALLERY, InferenceMode.OFFLINE, "https://new.invalid"))
        assertFalse(owner.galleryImageReturned(old))
        assertTrue(owner.galleryImageReturned(next))
        assertFalse(owner.decoded(old))
        assertFalse(owner.finish(old))
        assertSame(next, owner.current(Phase.DECODING))
        assertTrue(owner.decoded(next))
        assertFalse(owner.beginInference(old))
        assertTrue(owner.beginInference(next))
        assertEquals(InferenceMode.OFFLINE, next.mode)
    }

    @Test
    fun newActivityHasNoAuthorityForRestoredOrOldCallback() {
        val oldOwner = ExtractionInputOwner()
        val old = requireNotNull(oldOwner.begin(Kind.CAMERA, InferenceMode.LOCAL_LAN, "https://old.invalid"))
        assertTrue(oldOwner.cameraPermissionGranted(old))
        val recreated = ExtractionInputOwner()
        assertNull(recreated.current(Phase.PERMISSION))
        assertNull(recreated.current(Phase.CAMERA_RESULT))
        assertNull(recreated.current(Phase.GALLERY_RESULT))
        assertFalse(recreated.cameraImageReturned(old))
        assertFalse(recreated.finish(old))
        assertFalse(recreated.isBusy)
    }

    @Test
    fun acceptedModeChangeOnlyInvokesExactResetCallbackWhenIdleAndDifferent() {
        val owner = ExtractionInputOwner()
        var mode = InferenceMode.OFFLINE
        var preview = "old preview"
        var result = "old result"
        var error = "old error"
        var resets = 0
        val reset: (InferenceMode) -> Unit = { accepted ->
            preview = ""
            result = ""
            error = ""
            mode = accepted
            resets++
        }

        // Selecting the already active mode must not discard its view.
        assertFalse(owner.selectMode(mode, InferenceMode.OFFLINE, reset))
        assertEquals("old preview", preview)
        val request = requireNotNull(owner.begin(Kind.CAMERA, mode, ""))
        assertFalse(owner.selectMode(mode, InferenceMode.DEMO, reset))
        assertEquals(0, resets)
        assertTrue(owner.finish(request))

        assertTrue(owner.selectMode(mode, InferenceMode.DEMO, reset))
        assertEquals(InferenceMode.DEMO, mode)
        assertEquals("", preview)
        assertEquals("", result)
        assertEquals("", error)
        assertEquals(1, resets)
        assertFalse(owner.selectMode(mode, InferenceMode.DEMO, reset))
        assertEquals(1, resets)
        assertTrue(owner.begin(Kind.DEMO, mode, "") != null)
    }

    @Test
    fun launchOrPermissionFailureReleasesOnlyExactOwner() {
        val owner = ExtractionInputOwner()
        val camera = requireNotNull(owner.begin(Kind.CAMERA, InferenceMode.OFFLINE, ""))
        assertTrue(owner.finish(camera))
        assertFalse(owner.cameraPermissionGranted(camera))
        val gallery = requireNotNull(owner.begin(Kind.GALLERY, InferenceMode.LOCAL_LAN, "https://new.invalid"))
        assertFalse(owner.finish(camera))
        assertSame(gallery, owner.current(Phase.GALLERY_RESULT))
        assertTrue(owner.finish(gallery))
        assertFalse(owner.isBusy)
    }
}
