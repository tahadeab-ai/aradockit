package com.tahadeab.aradockit.app.data

/** Main-thread-confined owner of one user-selected input through persistence.
 * No token is restored after Activity recreation; unowned callbacks do nothing.
 */
internal class ExtractionInputOwner {
    enum class Kind { CAMERA, GALLERY, DEMO }
    enum class Phase { PERMISSION, CAMERA_RESULT, GALLERY_RESULT, DECODING, READY, INFERENCE }

    class Request internal constructor(
        val kind: Kind,
        val mode: InferenceMode,
        val lanUrl: String,
    )

    private var active: Request? = null
    private var phase: Phase? = null

    val isBusy: Boolean get() = active != null

    fun begin(kind: Kind, mode: InferenceMode, lanUrl: String): Request? {
        if (isBusy || (kind == Kind.DEMO) != (mode == InferenceMode.DEMO)) return null
        val request = Request(kind, mode, lanUrl)
        active = request
        phase = when (kind) {
            Kind.CAMERA -> Phase.PERMISSION
            Kind.GALLERY -> Phase.GALLERY_RESULT
            Kind.DEMO -> Phase.READY
        }
        return request
    }

    /** Apply an actual idle mode change once. The caller clears only its
     * transient extraction view within the same synchronous callback.
     */
    fun selectMode(current: InferenceMode, requested: InferenceMode, accepted: (InferenceMode) -> Unit): Boolean {
        if (isBusy || current == requested) return false
        accepted(requested)
        return true
    }

    fun current(expected: Phase): Request? = active?.takeIf { phase == expected }

    private fun transition(request: Request, from: Phase, to: Phase): Boolean {
        if (active !== request || phase != from) return false
        phase = to
        return true
    }

    fun cameraPermissionGranted(request: Request): Boolean =
        transition(request, Phase.PERMISSION, Phase.CAMERA_RESULT)

    fun cameraImageReturned(request: Request): Boolean =
        transition(request, Phase.CAMERA_RESULT, Phase.DECODING)

    fun galleryImageReturned(request: Request): Boolean =
        transition(request, Phase.GALLERY_RESULT, Phase.DECODING)

    fun decoded(request: Request): Boolean =
        transition(request, Phase.DECODING, Phase.READY)

    fun beginInference(request: Request): Boolean =
        transition(request, Phase.READY, Phase.INFERENCE)

    fun finish(request: Request): Boolean {
        if (active !== request) return false
        active = null
        phase = null
        return true
    }
}
