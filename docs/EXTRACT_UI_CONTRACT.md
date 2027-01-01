# Extract screen: truthful modes and compact layout

This source-only change is independent of the pending Android process-owner
patch and Python HTTP transport patch. It does not replace inference,
model verification, provider trust, user data ownership, persistence,
or the existing model/download/update managers.

## Interaction contract

- **Demo:** the mock backend returns a fixed synthetic receipt regardless of
  image bytes. The screen offers the sample action only and hides real camera,
  gallery and preview actions in this mode. The result is explicitly labelled
  synthetic; the JSON/CSV schema still records the backend.
- **Local server:** selecting this mode explains that the image is sent to
  the configured endpoint and plain HTTP is not encrypted. A URL and
  capture/gallery remain available without requiring a native engine.
  This disclosure is not validation of the destination, encryption, or
  network trust; the existing backend remains responsible for transport.
- **Offline:** a detected executable is one prerequisite, not a loaded or
  qualified model. The screen identifies an unavailable engine and disables
  new capture/gallery in that known-unavailable case. When the executable
  exists, the normal backend still checks the two required model artifacts
  and attempts inference. The screen does not know current model-pair
  admission from the existing API. The RAM value is the screen-start
  estimate; zero, nonfinite, or unavailable values are not shown as proof
  of readiness.
- During the existing loading state, the mode selector, server URL editing,
  new capture/gallery, demo and preview rotation controls are disabled.
  This is presentation gating, not an execution lock or permission policy.
  The activity's image-decoding/picker/rotation/task ownership and
  real-device races need separate verification.
- Rotating the image is explicitly **preview only**; it does not rerun
  extraction. The result is a prior completed request and the preview may
  differ. A result from another backend, a loading state or a visible error
  is not shown as the current-mode result. No result/history is deleted or
  modified by this screen, and switching back may reveal a prior same-mode
  result. This is not an immutable submitted-image receipt.
- Reported confidence, schema structure check and abstention are textual
  indicators, not proof of correctness. Invalid displayed confidence is
  unavailable instead of a false numeric percentage; non-serializable
  results disable this screen's export controls. The original JSON/CSV
  wire keys, export implementation and history remain unchanged.

## Responsive and accessibility design

Use a single selected radio row group, labelled wrapping options, 48 dp
minimum action heights, stacked capture/export controls, preview description,
and no color-only confidence/abstention meaning. Arabic/English strings
are paired, and Compose layout direction follows the existing activity
language configuration. Wire field keys remain technical schema identifiers
and are not translated or changed in exports.

Primary references:
- [Compose accessibility defaults and touch targets](https://developer.android.com/develop/ui/compose/accessibility/api-defaults)
  recommends accessible parent selection controls and 48 dp minimum targets.
- [Android adaptive layout guidance](https://developer.android.com/develop/adaptive-apps/guides/support-different-display-sizes)
  favors responsive layouts that adapt to screen and window sizes.
- [docTR structured export](https://github.com/mindee/doctr/blob/main/docs/source/user_guide/exporting.md)
  distinguishes structured machine-readable output from presentation and
  supports right-to-left reading order. [PaddleOCR mobile/local models](https://github.com/PaddlePaddle/PaddleOCR/blob/main/docs/version3.x/inference_deployment/local_inference/cpp/OCR.en.md)
  explicitly documents deployment models and limitations. These are mature
  engineering references, not evidence of comparative AraDocKit accuracy.

## Qualification (not executed)

Ten pure Kotlin policy test methods exercise exact current backend names,
synthetic-only Demo controls, known missing offline engine, LAN independence,
loading gates, result backend mismatch/error/empty, and finite RAM/confidence
presentation. No model, image, provider, process or native runtime is necessary.

After the independent source review, qualify the precise candidate on a
branch-only, read-only JVM build. Use the existing hosted owner-qualified
workflow shape (exact parent/paths/pins, pinned actions, no signing/NDK
native/download/assemble/release, named fresh JUnit XML). The normal Android
APK workflow on current main is unsuitable for an ordinary UI PR until its
signing and moving-native-source trigger risks have been separately reviewed
and corrected. Do not open an Android PR merely to run this test.

Actual product UI remains unqualified. A later independently approved,
isolated API 31 debug-only model-free emulator fixture should verify:
1. EN/AR, RTL/LTR, light/dark, compact width and 200% font scale; no clipped
   mode, input, result or export labels. Check real accessible selected radio
   state and usable target sizes, then inspect actual private screenshots.
2. Demo exposes only the synthetic sample action, no real camera/gallery,
   and labels returned sample plus backend; never represent the fixed
   response as extraction from an uploaded receipt.
3. LAN disclosure and local-engine-unavailable state remain distinct.
   Offline engine detection must never be labelled ready; use a synthetic
   fixture view only to validate engine-detected wording, not inference.
4. Existing loading state disables mode/server/edit/capture/rotate/sample
   controls; wrong-backend results are hidden and current errors do not
   display prior metrics. Preview rotation label explicitly states it
   does not re-extract.
5. Actual history and stored data remain unchanged except an intentionally
   synthetic demo result generated by the fixture. No real receipt,
   network/model transfer, release signing or APK publishing.

Do not claim physical Samsung accessibility, offline model readiness,
provider success, immutable input binding, or extraction accuracy from
these source tests.
