# CP03 Living Intelligence — verification evidence

Verified executable source commit: `3228ffc4ebfb1454ab1459a4b64751ef2c3ffc06` (reengineering/living-interface).
CI: [52155279136](https://github.com/importobus/Jarvis-OS/actions/runs/52155279136), successful debug build and unit tests; signed-release job skipped.
Artifact: [17994691203](https://github.com/importobus/Jarvis-OS/actions/runs/52155279136/artifacts/17994691203).
Downloaded and inspected: ZIP testzip clean; SHA-256 f957a103cf084365727945936f6b895d85298efda4607eb41f6a2cb0f75a98a6.
JUnit XML totals: 482 tests, 0 failures, 0 errors, 0 skipped; LivingCommunicationTest 11 tests.
APK: app-debug.apk, 16493577 bytes, SHA-256 6c9e634b5efea3b7f51714b7b755a06f4d8cb8f55d13ed9faa05d2302e36a987.
apksigner verified Debug certificate SHA-256 7474514eda1934282db77dc0813ab1e14eb3edd1d650f2939de04816e96f247a; aapt verified com.jarvis.os, versionCode 221560679, versionName 2.9.0.6.
Local build: Gradle 9.6.0 offline, SDK AAPT2 override, :app:assembleDebug exit 0; local APK is debug variant with local version code/signature, not upgrade-compatible with installed release. Local standalone Kotlin: 19 classifier fixtures + 3 eye/relationship checks PASS. Local EGL/Mesa shader test PASS (eyes-off pixel-identical, eyes-on 272 pixel differences, alpha identical).
Initial local Gradle attempt blocked by missing cached AAPT2; second combined local build/test attempt blocked by missing cached Maven metadata for JUnit and JSON. CI resolves them and passes. No connected ADB device.
Original cp07_frag.glsl, cp07_vert.glsl and GeminiLiveClient.kt SHA-256 unchanged from baseline. Main SHA unchanged 58e75adcc9d18fb07ef9cc273a893b567aa287d1.

Not verified: actual Android-device visual parity, physical separation/merge, complete 34-section acceptance, reliable signed upgrade with historical certificate, full notifications classification accuracy, or advanced TTS. Do not install Debug over the installed Release. Use the original signing key and CI signed-release workflow with certificate fingerprint pin; never send signing secrets in chat.
