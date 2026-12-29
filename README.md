# Jarvis-OS

This repository is a wrapper around versioned Android source ZIPs and the CI/signing workflow. It does not contain a checked-out `app/` directory.

- `jarvis-r19-fix2 (1).zip` — original R19 source archive.
- `jarvis-r20-offline.zip` — focused reliable-offline-assistant repair slice.
- `jarvis-r21-liquid.zip` — hybrid Compose/Liquid CP07 source slice with the existing XML/controller fallback.
- `R20_OFFLINE_REVIEW.md` — R20 behavior changes, validation performed, limitations, and device QA checklist.
- `R21_LIQUID_REVIEW.md` — R21 implementation boundary, local/CI validation, limitations, and device QA checklist.

The APK workflow extracts the latest `jarvis-*.zip`. R21 uses a debug-only unit-test/`assembleDebug` path with signed release and prerelease publication disabled until device QA passes; other archives retain the existing release path. The workflow requires APK/JUnit outputs and the V240 silence-reset regression test. The exact R21 ZIP passed [debug CI run 52499294036](https://github.com/importobus/Jarvis-OS/actions/runs/52499294036); see the review for artifact IDs and device-QA limits. Neither archive has been built or device-tested in this sandbox.

R20 ZIP SHA-256: `343e06a11e45215a66fdf003d99ab3c97e1350ab2a50a0b014e73cfa7cc44ae1`.
R21 ZIP SHA-256: `b466d320cd56ae0624f9a4a1a852a22120fa541f18b3f8ea8c1b4262d4516413`.
