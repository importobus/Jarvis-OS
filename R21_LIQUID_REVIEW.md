# R21 — Liquid / Compose hybrid reconstruction

## Scope and baseline

This is a separate source slice reconstructed from the verified `jarvis-r20-offline.zip`; the R20 archive and its offline-assistant behavior are preserved as the predecessor. The visual/interaction reference is `JARVIS_LIQUID_CORE_CP07_Original.html`.

The HTML file is a **browser WebGL2 simulation**. Its simulated Android adapter is not treated as proof of real Android behavior. R21 uses the reference for liquid rendering, motion, semantic states, touch feedback, quality tiers, reduced-motion behavior, and diagnostics; Android actions continue through the existing native controllers and safety gates.

The selected approach is gradual **Compose (hybrid)**, Liquid styling, phased screen delivery, and progressive backend adaptation. This slice does not claim a completed backend rewrite or a validated APK.

## Implemented in the source slice

- Added a Compose visible layer with four real destinations: Dynamic/Core, WhatsApp, Tools, and System.
- Rebuilt Dynamic/Core around the existing CP07 OpenGL renderer and shaders, with a Canvas vector fallback when GPU rendering is unavailable, disabled, reduced-motion active, or power saving is active.
- Added liquid blob/ring rendering, audio-reactive motion, semantic state colors, drag feedback, short page transitions, and reduced-motion handling.
- Reused `Cp07SystemState`, `Cp07FpsTier`, springs, and CP07 shaders. Added a guard so frequent Compose recompositions do not restart the morph spring unless the semantic targets actually change.
- Added lifecycle-aware rendering: pause on activity pause, resume on activity resume, and 60/24/0 fps tier selection for active, idle, and sleeping states. The Vector animation uses the same tier policy and paused, thermal-guard, and reduced-motion frames use zero audio energy and a fixed phase.
- Deferred CP07 renderer creation until the view is attached and the activity is resumed. Compose starts with `resumed = false` during `onCreate`; XML flag changes while paused cannot create an EGL thread.
- Added a conservative OpenGL ES 3.0 hardware gate to both Compose and the legacy CP07 path. Unsupported devices stay on Vector/static rendering.
- Hardened asynchronous EGL/shader fallback: surface generation checks prevent stale SurfaceTexture callbacks, EGL initialization is coalesced, render requests are cancelled safely on pause/release, and fallback listeners survive pause but are invalidated on release. Shader/quad allocation and missing-attribute failures are surfaced to the fallback path.
- Audited and corrected SurfaceTexture replacement ordering: EGL initialization verifies the current surface generation, stale size callbacks cannot resize a replacement, and destroyed surfaces are released on the GL thread after any required EGL teardown. View shutdown waits for both EGL teardown and owned SurfaceTexture release.
- Added a read-only `LiquidLocalRepository` over the existing `JarvisDb` and `SystemHealthGuard`; SQLite and health reads run on `JarvisExecutors.uiDb`, not the UI thread. Health latch snapshots are synchronized because XML and Compose can request them concurrently.
- Connected Compose to the existing Home command pipeline through observation events for chat, thinking, voice text, approvals, core state, streaming status, errors, and audio RMS. The original command and approval execution paths remain authoritative.
- Kept audio RMS in a separate Compose state. Audio events carry a lifecycle generation; paused and stale events are ignored, RMS resets at pause/resume, and the smoother is synchronized across voice callbacks.
- Reused existing native sheets/controllers for complex actions instead of duplicating unsafe or incomplete implementations.
- Kept Compose AI writes on `SystemTabController`, but separated them from the legacy save-all handler. Compose now writes only model, daily limit, redaction, and an optional API key; it does not rewrite health override, quiet-hours, digest, or scheduler settings.
- Added synchronous vault variants for result-reporting writes and an `AiConfigSaveResult` that distinguishes complete success, failure, and a key-write completed while the config write failed or could not be verified. The Compose API-key field clears only after complete success.
- Kept encrypted-backup validation, sharing, and restore in the existing controller/activity paths. Compose backup Booleans mean that a request/listener was accepted, not that asynchronous backup, sharing, file selection, or restore completed.
- Added optional change callbacks to the existing memory and reminder sheets so Compose refreshes after their existing mutations; the original XML entry points remain compatible.
- Added visible offline-assistant and OpenGL switches in System. The default vector path remains available when reduced motion, power saving, zero-GPU mode, or unsupported hardware requires it.
- Added read-only thermal/battery/voltage latch fields to `HealthSnapshot`; Compose health alerts and core-state mapping use the existing guard state instead of duplicate 42°C/20% UI thresholds. Hard stop remains dominant even if an override flag is present.
- Added JVM policy coverage for campaign bounds, GPU fallback/ES 3 detection, audio bounds and lifecycle generations, health/core state, hard-stop precedence, FPS tiers, offline presentation, and legacy tab indices.
- Kept approval prompts pending during thinking/voice input; only an explicit command response or confirmation clears them. Thermal-guard presentation stays at zero FPS even when audio is active, and paused/reduced-motion page changes use instant transitions.

## Hybrid boundary

The XML controllers, database schema, command grammar, permission launchers, and advanced bottom sheets remain in the app. Compose replaces the visible page layer; it does not silently replace every backend subsystem. The next phased step is to move write operations behind repository interfaces while retaining the existing policy tests and approval gates.

If Compose mounting throws during initialization, `MainActivity` logs the failure and retains the legacy UI. Navigation/dock visibility and the legacy CP07 presentation are restored when the bridge is released. Asynchronous EGL/shader fallback is implemented in source, but device-level render-crash recovery and shader failure recovery still require device validation.

## Validation performed in this sandbox

- Parsed all **108** app XML files (including the manifest) successfully.
- Ran delimiter checks on **202** app Kotlin source files with no mismatches; checked project imports and `R.id` references used by the Compose/bridge code against extracted resources.
- Compiled `Cp07LiquidCoreView.kt`, `Cp07LiquidCoreRenderer.kt`, and their CP07 dependencies with Kotlin **2.4.21**, JRE **17**, and a real API-36 `android.jar` (27,768,026 bytes; SHA-256 `d9eb9da824d9e247a352f570f01e1169e725b2954bca9e283a71786c59b59f9a`). This is an Android-class compilation check, not a Gradle/APK build.
- Compiled `SecureVault.kt` and `SystemHealthGuard.kt` against the same Android classes with a temporary database stub; no temporary stubs were added to the app source tree.
- Executed all **10** `LiquidComposePolicyTest` methods successfully with temporary Kotlin **2.4.21**, JRE **17**, a lightweight JUnit shim, and temporary stubs for Android-backed row types. This was a standalone JVM policy run, not a Gradle Android test task.
- Ran a standalone audio-smoother attack/release/reset check successfully, including explicit silence after `resetSilence()`.
- Added a debug-only R21 CI path in `.github/workflows/build-apk.yml`: it runs `testDebugUnitTest assembleDebug`, requires a non-empty debug APK and JUnit XML, checks that the V240 silence-reset regression test ran, and uploads separate debug/test evidence. The signed-release and prerelease-publishing path is skipped for R21 until device QA is complete; other archives retain the existing release path.

## CI evidence (debug only)

- Exact source ZIP: `jarvis-r21-liquid.zip`, SHA-256 `b466d320cd56ae0624f9a4a1a852a22120fa541f18b3f8ea8c1b4262d4516413`.
- GitHub Actions run [`52499294036`](https://github.com/importobus/Jarvis-OS/actions/runs/52499294036) completed successfully on commit `f659901356a6d2e239fc44a1ce780e58218e08d5`.
- `testDebugUnitTest assembleDebug` passed; the CI step also verified a non-empty debug APK, JUnit XML, and the V240 `audioRmsSmoother_resetSilenceClearsStaleVoiceEnergy` testcase.
- Uploaded artifacts: `jarvis-r21-debug-apk-52499294036-1` (ID `18134794788`) and `jarvis-r21-junit-52499294036-1` (ID `18135162726`). Download them from the Actions run; this sandbox cannot fetch the external artifact blob host.
- The signed-release/prerelease `build` job was skipped. This is debug build evidence, not release or device acceptance.

## Not validated / release gate

The sandbox did not run a full Gradle build, Android unit-test task, APK generation, shader compilation on a device, emulator/physical-device QA, or release signing. The external debug CI run above did complete the unit-test and debug-APK tasks for the exact source ZIP. The browser reference, standalone policy tests, API-class compilation, static source checks, and CI build are not substitutes for device acceptance. **Do not publish an R21 release until the device checklist below passes.**

## Device QA checklist

1. Build the exact archive in a configured Android environment and install the resulting debug APK; record the CI run and APK hash.
2. Verify all four Compose tabs, RTL layout, scrolling, keyboard/IME behavior, and back navigation.
3. Verify Dynamic/Core in vector and OpenGL modes, including drag, audio RMS, semantic states, and 60/24/0 fps transitions.
4. Enable reduced motion and power saving; confirm the vector fallback is static and the old hidden CP07 renderer is paused.
5. Test a device without OpenGL ES 3.0 and force EGL, shader-compilation, link, and quad-allocation failures; confirm both Compose and legacy XML switch to static/vector rendering and log the failure.
6. Pause/resume repeatedly, rotate, and destroy/recreate the view; check that no EGL thread is created while paused, replacement/stale SurfaceTexture callbacks are reconciled in order, destroyed surfaces are released after EGL teardown, and no EGL/Choreographer/audio listeners leak.
7. Start and stop voice capture across pause/resume; confirm stale RMS events are ignored and silence resets the visualizer.
8. Save, edit, delete, and search a local memory; verify Compose counts and recent-activity rows update after sheet mutations.
9. Create and complete a reminder; verify the Compose task count and recent-activity rows update after the sheet closes.
10. Run a local command and a command requiring approval; verify voice transcripts, errors, streaming status, and that thinking/voice input does not erase the pending approval before the Compose CTA uses the existing safety path.
11. Toggle offline mode and OpenGL in System; verify persistent settings and no network fallback for ordinary offline commands.
12. Save AI settings with and without a new key; verify health override, quiet-hours, digest, and scheduler settings are unchanged. Simulate a key-write/config-write failure and confirm the partial result is visible and the API-key field is not cleared on incomplete success. Verify clear-key failure is not reported as success.
13. Test encrypted backup export/restore with a test passphrase and a non-production database; verify validation, share chooser, file selection, asynchronous failure messages, and restore results are truthful.
14. Exercise WhatsApp, Tools, permissions, diagnostics, and advanced sheets on a physical device before claiming full reconstruction.
