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

## CP08 — cross-window transit completion (baseline `0134834`)

The preceding CP07 notes describe the earlier local/clipped path. CP08 now attempts a single
temporary **trusted accessibility overlay** using the actual CP07 TextureView, existing
GLSL materials and C7 eye state. It follows the same screen-space Hermite-style path across
Home, Voice and the actual Island. The bridge mirrors the destination's visual state only;
it never claims runtime authority, sends messages, reads screen contents, or intercepts touch.
It reuses the already-connected AccessibilityService, requests no extra permissions, and
does not change the Island's original cards, controls, materials or geometry. Without the
trusted host, it uses the prior local path (which can be parent-clipped). A failed GL warmup
or revoked window reveals the real destination instead of leaving a blocking overlay.

Ownership is scoped to a view instance and a safety epoch. A stale instance can't release
the new instance's owner. A wrong/disabled target can't consume another target's offer.
Claims wait for destination layout and notify an already-mounted destination; rapid reversals
inherit the measured trajectory's current screen anchor and velocity. The transient window
is bounded by 500 ms warmup and 900 ms maximum travel watchdog; emergency teardown, screen
off, calls, thermal/voltage guards, reduced motion, zero-GPU, detach and layout changes cancel
it. Device motion settings remain authoritative. The non-authoritative renderer mirrors a
non-freezing snapshot; no new network API or persistent queue.

Physics: the legacy parent retains its full area at launch, with gradual fixed-step transfer;
connected growth computes velocities; pinch-off inherits momentum and drag; named orbits have
slot-separated headings and bounded collision separation/closing velocity. Invalid or unsafe
finite checkpoints are rejected without changing live state. Existing shaders, resources,
CP07 eyes, and Gemini Live are untouched.

Debug Lab additions: TEST-card-only transit and visual interruption; diagnostics expose GL
swap count, failed swaps, rolling cadence, p95 draw+swap duration, transit completion/cancel/
fallback counts and last transit metrics. These are measured **swap** statistics, not Android
compositor FPS, battery temperature, or instrumental frame-timing proof.

### Acceptance on an actual Android phone (not established by JVM/CI)

1. With Accessibility active and Dynamic Island enabled, repeat Home → Voice → live Island →
   Home and Island → Voice, 20 cycles including rapid reverse, rotate and background/return.
   Record 60fps screen video: no parent clipping, stuck overlay, visible flash or wrong anchor.
2. Repeat with Accessibility disconnected, static vector, zero GPU and reduced motion;
   verify deliberate local/static fallback and no leaked trusted window.
3. Start TEST-A and TEST-B, interrupt during neck thinning, pinch-off, orbit, and return.
   Complete one while the other stays active. Trigger the real emergency stop, screen-off,
   call and thermal/voltage event in controlled circumstances; verify no stale replay on resume.
4. Confirm touch delivery to underlying controls while transit is active and that the
   Island notification/OTP/task/Live controls and Gemini audio/approval flows are unchanged.
5. Record Debug Lab swap metrics and Android compositor frame timings (adb shell dumpsys
   gfxinfo / Perfetto), GPU temperature and memory baseline before/after repeated journeys.
   Do not report 60 FPS as proven until the handset measurements support it.

CI on the branch runs the complete debug unit suite and APK assembly. For branch pushes only,
the existing signed-release job now attempts signing **only** when the original keystore
inputs and expected certificate fingerprint are provided; it never creates another key.
The output must match the original SHA-256 certificate or release verification fails.
Actual fresh CI results and signing status are pending for this implementation.

### First CP08 engineering batch — actual CI evidence

- Commit `c9fd6f2265e9eb501704de747b19476248a1dbfb`: [verification job](https://github.com/importobus/Jarvis-OS/actions/runs/52257686343) completed successfully, `:app:testDebugUnitTest :app:assembleDebug`, BUILD SUCCESSFUL in 4m42s.
- [Debug APK and JUnit artifact](https://github.com/importobus/Jarvis-OS/actions/runs/52257686343/artifacts/18035221035), 15,346,145 bytes; artifact SHA-256 `fd339778068edf4247f9b92e5d5cadabcf4913023bf05d46bd8a4faa2df25e0f`.
- Remote trees `18c402a` → `654ed81`: 484 protected blobs (resources, master reference files, GeminiLiveClient, CP07 eye and state source) unchanged; no deleted files. Main remains `58e75adcc9d18fb07ef9cc273a893b567aa287d1`.
- Follow-up: distinguish global safety from role-local sleep; no classic navigation or notification
  can revoke unrelated ownership. Hide the destination before transit warmup to avoid endpoint
  flash, honor destination FPS tier, coalesce render requests atomically, gate lockscreen travel,
  validate actual EmergencyLatch and OrganismStateBus epochs (screen, call, heat, voltage)
  through recovery. Final branch CI and signed artifact still require fresh evidence.
