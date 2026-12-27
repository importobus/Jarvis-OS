# JARVIS OS — CP07 Living Dynamics implementation ledger

## Scope lock
Keep the original CP07 shader, Organic Eyes, C7 visual language, Gemini Live, Dynamic Island, permission gates, emergency stop, and existing navigation. This branch is not main.

## Implemented in source
- `LivingDynamicsEngine`: deterministic 120Hz bounded integration, 10-phase separation/return lifecycle, mass accounting, recall, emergency stop, reduced-motion mode.
- `LivingSemanticDirector`: maps 11 semantic states to non-authoritative presentation cues; never executes real actions.
- `Cp07LiquidCoreRenderer`: uses original shader's daughter SDF (`u_cPos`, `u_cRad`) and neck smooth union (`u_neck`); mother radius shrinks by area ratio. Cutout `u_pR` intentionally remains zero.
- `Cp07LiquidCoreView`: exposes launch/recall/stop APIs to host.
- Unit test source for engine lifecycle, conservation, emergency stop and semantic states.

## Parallel dynamics extension
- Bounded 3-body orbital simulation and synchronized return/merge added to the pure Kotlin engine.
- Parallel launch exposed through renderer/view, and semantic director can add a body during ORBIT.
- Original CP07 shader now has optional second/third satellite uniforms, and renderer uploads all three positions/radii. This still needs actual GPU validation.
- Source-level tests added; execution remains deferred per user instruction.

## Latest rendering and interaction extension
- Added `u_child2` and `u_child3` SDF satellites to original CP07 shader and GPU renderer.
- Added orbital pairwise collision separation and Organic Eyes voice-state expressions.
- Added optional long-press direction capture on existing voice core; no task action is triggered.
- Tests and APK/device checks intentionally deferred; shader compile and visual results are not yet verified.

## Latest integration
- JarvisAssistActivity maps real voice state changes into child launch/recall and stops on destroy.
- Cp07LiquidCoreView stops dynamics on sleep and release; no extra rendering surface or new shader assets.

## Not yet complete
- Voice HUD state transitions now invoke launch on THINKING and recall on SPEAKING/LIVE/IDLE. Broader task-engine event bus is not yet bound to semantic director.
- Optional long-press vector launch/parallel interaction added to the existing voice core; accessibility and device behavior are unverified.
- The physics kernel supports up to three parallel daughters and a parallel-task semantic transition. The original CP07 fragment shader now draws all three with SDF smooth unions; bounded pairwise separation is implemented in the orbital phase. Device-side visual quality and performance are unverified.
- Current shader smooth-union neck is not a fully volume-conserving, continuous pinch-off topology.
- Voice state now maps to existing `Cp07SocialExpression` (attentive/warm/neutral). Broader semantic director expression mapping remains.
- Android animator enabled setting is sampled when constructing the GL renderer; dynamic setting changes and power-save integration remain.
- Voice HUD uses existing ACTIVE_60/IDLE_24 tiers. STATIC_SLEEP_0 and renderer release now cancel the living simulation. Broader power governor integration remains.
- Tests are written but intentionally not run per user instruction; no APK or on-device performance verification.

## Acceptance gate (deferred)
Build, unit tests, device GPU tests, emergency-stop wiring, no regression in Gemini Live/C7/Organic Eyes, 60fps active / 24fps idle / 0fps sleep, zero leaked render callbacks, screen rotation, thermal and call-yield tests.

## Next implementation dependencies
1. Bind the broader task state bus to presentation-only semantic director (voice HUD transition integration is implemented).
2. Validate and refine the long-press vector gesture, add accessible explicit recall control and respect consent boundaries.
3. Refine shader neck thinning and multi-body merging; validate orbital collision separation on device.
4. Upgrade shader with smooth neck constriction and child separation without cutout artifacts.
5. Integrate power governor, reduced-motion and emergency stop.

## Verification and hardening checkpoint (2026-12-28)
- Renderer now automatically stops fixed-step simulation when the organism reaches IDLE.
- Semantic director accepts repeated parallel task-start events through bounded `onParallelTaskStarted`; approval and emergency states reject new satellites.
- New JVM regression test covers three-body capacity, approval, emergency stop and task-event repetition.
- Android GitHub Actions workflow runs `:app:testDebugUnitTest :app:assembleDebug` on branch push. Earlier run 52177442505 was cancelled by subsequent pushes (concurrency policy); consult the newest run for authoritative status.
- Device-level GLES compilation, FPS, touch accessibility, voice/Gemini Live behavior and actual APK installation are **not verified** here.
