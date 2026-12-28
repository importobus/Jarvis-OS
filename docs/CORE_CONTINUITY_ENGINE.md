# CP07 Core Continuity Engine

Baseline: bb9d4fc01f2d53d1620c2a0299594cf5146ca02f (baseline Android verification run 52196634443 passed).
Scope: visual-only, process-local, directed single-use checkpoints between Home, Assist and the real Dynamic Island. No task execution privileges, messages, OTP, credentials or Gemini session state are stored. No shader/material/resource edits.

- Fixed-step dynamics preserve phase, fractional carry, target, orbit clock, per-body velocity, area, neck, detachment, birth, heading, merge state, task ID, slot and task time.
- Renderer preserves eye interpolator, expression, glyph, progress, local normalized anchor, inertia, blend/morph/tint/pulse values and procedural visual clock. Destination retains its geometry and blend target; anchor delta is projected from screen coordinates, bounded and damped; spring velocities are carried. This is local-coordinate continuity, not an unclipped screen-space travelling animation.
- Explicit Home → Voice, Voice → Home, Voice → live/task Island and Island → Home transfers use a short-lived mailbox. Emergency epoch invalidates pending transfers even after resume; safety-gated claims cannot restore motion during screen-off, calls, thermal/low-voltage or disabled GPU/reduced-motion states. Live overlay keeps the existing Skydive controls unchanged.
- Configuration recreation uses same-surface checkpoints; EGL recreation preserves simulation and visual clock. Process death intentionally resets ephemeral animation rather than replaying stale task state.
- Debug Lab uses the true CP07 overlay; TEST-A/B are local named visual tasks and no action execution occurs.

Verification: CoreContinuityEngineTest covers legacy and named deterministic continuation, task isolation and mass, invalid data, expiry, one-shot routing, epoch and blocked claims. Run Android verification CI on this commit. Physical Mali GPU rendering, gesture/video comparison, screen-space travel, and authoritative task ID wiring on device are not established by JVM tests.

Runtime binding: UnifiedTaskRuntime publishes only its operation ID into OrganismStateBus while active. Home, Assist and the live/task Island reconcile that ID into a runtime-prefixed named visual body. Terminal IDs return independently; debug IDs remain separate. Screen-off/call/thermal/voltage entry increments a visual safety epoch, invalidating outstanding handoffs even after wake.

Ownership: a single surface owns authoritative runtime body updates. Explicit offers relinquish ownership while a transfer is pending, and claims acquire it. Background/released views relinquish ownership. Safety and expiry clear ownership; no process-death replay.

## Recorded verification

- Cumulative commit 90ed31b5be0c4bf1c6c21896008cc721bdf471d1: Actions run [52198928646](https://github.com/importobus/Jarvis-OS/actions/runs/52198928646) completed successfully; Gradle `:app:testDebugUnitTest :app:assembleDebug`, BUILD SUCCESSFUL in 5m46s. Artifact 18012340595 (debug APK + JUnit).
- Comparing original and cumulative Git trees: all 110 existing app/src/main/res blobs unchanged; GeminiLiveClient.kt and master references unchanged. New owner / isolation / clock recovery changes require a fresh run.

The Home navigation CP07 mode OFF_CLASSIC_NAV is not an instruction to turn off the independent Voice or Island core. These surfaces retain their original GPU visual path unless static-vector, zero-GPU or reduced-motion is explicitly selected.

- Final code commit `28af12d0c69fc5f0067373cca269135f087a7fd3`: [Actions run 52200299550](https://github.com/importobus/Jarvis-OS/actions/runs/52200299550) verify job completed successfully, including Verify and compile and Upload debug and test evidence. [Artifact 18011983231](https://github.com/importobus/Jarvis-OS/actions/runs/52200299550/artifacts/18011983231), 15,319,313 bytes, SHA-256 `b7f9b65b71754dbe1ad85e10ac579cf8aa360915cfddf36db4a81e61fa7509e6`. Signed release skipped. Final individual JUnit counts not independently inspected in this checkpoint. Physical device visual acceptance remains pending. This documentation-only update does not change the verified application source.
