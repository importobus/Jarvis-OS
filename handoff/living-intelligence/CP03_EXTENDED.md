# CP03 Extended — implementation checkpoint
Baseline: 8347174d03a318d813c4c13e597629c5c2138315 (471/471 prior CI). Scope: sections 01–34, packages A–J. No main integration.
- A: inspected actual notification ingress, router, commerce controller, inbox, updater, CP07 renderer, original CP08/CP12 HTML. Root cause of fabricated buying leads: product/brand keyword OR buying intent. Root cause of missing eyes: no eye uniforms in native renderer. CP07 child radius/neck uniforms remain inactive; full separation is NOT implemented here.
- B: read-only signed branch artifact retrieval via existing user-provided token (no embedded credentials); exact package, strictly newer version, complete signer set; recheck before installer. Legacy ZIP upload blocked for migrated repository. CI commit-based versionCode, original cert pin required for signed artifact. System update dialog exposes installed signature and source commit, service states. No public release, no key recovery, no device migration proof.
- C/D/E: integrated local semantic decision into existing router and commerce scorer; per-account dedup, presentation-only relationship rule and correction from inbox, type filter, configurable generic message capture. No external message becomes executable command. Ads stay accessible in original app and inbox; no auto-delete. Name-based scope is not verified identity and never grants permissions. Group flag from live notification only; archived inbox lacks stable group/conversation identity. No claimed ML accuracy or independent 500-message dataset.
- F/G: CP08/CP12 exact organicEye shader function and embedded mask copied into additive cp07_living_frag.glsl; original cp07_frag.glsl and vert untouched. Native renderer feeds state, RMS and inertial gaze/pacing. Visual fidelity, GL execution, motion physics, orbital separation and direct touch gaze still need device proof and work.
- H: notification capsule no longer writes stale global emotion/reminder; personalized TTL, local silent filter, lockscreen guard. Does not yet implement full floating living island or full event queue/orbit design.
- I: preserve Gemini Live and existing emergency/voice runtime; new update and notification guard changes only. No advanced TTS work.
- J: new JVM regression tests; CI triggered after commit. Device QA and signed upgrade mandatory remaining.
Source references SHA-256: CP12 4753048dca60987fdb9ac3981084c75fb519a2786bda912c108312c1ce536122; CP08 2c09731d385f8950dbf925591efb3eb6df2044a911e7af2a09e0f514d512cfb3.

## Evidence from first implementation (009c2adc20e9843e9b4fd8f2fa02369bb0b2b973)
- CI run 52153513467: successful compile and debug build; signed release skipped (no manual signed run). Artifact 17992514415 inspected: 478 tests, zero failures/errors/skips; 7 new communication/update/eyes tests. ZIP SHA256 bb1c55f1d2ae3e78f322a71dcdb5402b3d64fe4b8c839507823b80b420be38bb. Debug APK SHA256 24a67724cbcb5cc679cca1471f05b23238028593c8936e266e73671b15a68103.
- Local reproducible EGL/Mesa shader test (`python handoff/living-intelligence/check_shader.py`): original and additive shader compile/link/render, eyes off pixel-identical, eyes on changed 272 pixels, alpha identical. Not a physical Android GPU test.

## Additive follow-up
- Map relationship/category/urgency to scoped warm, attentive, concerned or urgent eye poses, never to permissions. Preserve/reapply the expression in the existing notification queue, reset on hide/preemption. Bounded direct touch gaze on home orb, release returns to neutral; fade eyes during full pill blend to avoid text overlap. Important family and partner messages react differently from customer messages.
- Same-priority incoming notifications use the existing bounded queue instead of immediately replacing each other; delayed messages expire after 60s and are rechecked against lockscreen, hibernation, call and master policy before showing. Other notification content stays in the original notification app/inbox.
- Existing rectangular Android island layout, orbital droplet physics, production signing/install, full 34-section acceptance and real-device Android motion remain open. This patch does not claim full visual parity.

## CI compatibility correction
- Run 52154325154 failed during Kotlin compilation at ClipboardPulseObserver.kt:121 (trailing callback bound to newly appended social expression parameter). No APK/test artifact was produced. Restored trailing callback as the final argument, preserving all six existing call sites; next CI must verify.

## Communication edge-case hardening
- Distinguish customer discount questions from marketing; redact security titles/bodies across WhatsApp Business, personal, Instagram, generic messages and SMS; preserve explicit OTP copy. Use length-prefixed SHA-256 for dedup (legacy Int retained only as presentation identifier). Added three targeted regression tests. This does not identify all bank/financial content or provide a calibrated classifier.

## Latest CI verification
Run [52155279136](https://github.com/importobus/Jarvis-OS/actions/runs/52155279136) verified 3228ffc: 482/482 tests, debug APK built. See [CI_EVIDENCE.md](CI_EVIDENCE.md) for inspected artifact and checksums. Release job skipped; no device proof.
