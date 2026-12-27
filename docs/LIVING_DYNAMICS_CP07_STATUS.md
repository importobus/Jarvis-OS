# JARVIS OS — CP07 Living Dynamics implementation ledger

## Scope lock
Keep the original CP07 shader, Organic Eyes, C7 visual language, Gemini Live, Dynamic Island, permission gates, emergency stop, and existing navigation. This branch is not main.

## Implemented in source
- `LivingDynamicsEngine`: deterministic 120Hz bounded integration, 10-phase separation/return lifecycle, mass accounting, recall, emergency stop, reduced-motion mode.
- `LivingSemanticDirector`: maps 11 semantic states to non-authoritative presentation cues; never executes real actions.
- `Cp07LiquidCoreRenderer`: uses original shader's daughter SDF (`u_cPos`, `u_cRad`) and neck smooth union (`u_neck`); mother radius shrinks by area ratio. Cutout `u_pR` intentionally remains zero.
- `Cp07LiquidCoreView`: exposes launch/recall/stop APIs to host.
- Unit test source for engine lifecycle, conservation, emergency stop and semantic states.

## Not yet complete
- No production event-bus binding from actual task engine to semantic director or launch/recall API.
- No explicit touch-vector launch gesture in existing activity.
- Single daughter only; parallel task bodies, orbital queue, collision avoidance and true multi-body implicit-surface union are not implemented.
- Current shader smooth-union neck is not a fully volume-conserving, continuous pinch-off topology.
- Eye/expression synchronization is present in CP07 independently, but semantic director expressions are not yet mapped to `Cp07SocialExpression` in production.
- Reduced-motion policy is supported by engine constructor but not yet injected from Android settings in the GL renderer.
- Frame pacing during active dynamics follows existing CP07 governor; no separate automatic tier escalation yet.
- Tests are written but intentionally not run per user instruction; no APK or on-device performance verification.

## Acceptance gate (deferred)
Build, unit tests, device GPU tests, emergency-stop wiring, no regression in Gemini Live/C7/Organic Eyes, 60fps active / 24fps idle / 0fps sleep, zero leaked render callbacks, screen rotation, thermal and call-yield tests.

## Next implementation dependencies
1. Bind real task state to presentation-only semantic director via existing state bus.
2. Add accessible click/vector launch/recall controls with consent gates.
3. Implement multi-daughter pooling and physically coherent merging.
4. Upgrade shader with smooth neck constriction and child separation without cutout artifacts.
5. Integrate power governor, reduced-motion and emergency stop.
