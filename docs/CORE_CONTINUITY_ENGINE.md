# CP07 Core Continuity Engine

Baseline: bb9d4fc01f2d53d1620c2a0299594cf5146ca02f (baseline Android verification run 52196634443 passed).
Scope: visual-only, process-local, directed single-use checkpoints between Home, Assist and the real Dynamic Island. No task execution privileges, messages, OTP, credentials or Gemini session state are stored. No shader/material/resource edits.

- Fixed-step dynamics preserve phase, fractional carry, target, orbit clock, per-body velocity, area, neck, detachment, birth, heading, merge state, task ID, slot and task time.
- Renderer preserves eye interpolator, expression, glyph, progress, local normalized anchor, inertia, blend/morph/tint/pulse values and procedural visual clock. Destination retains its geometry and blend target; anchor delta is bounded and damped. This is local-coordinate continuity, not an unclipped screen-space travelling animation.
- Explicit Home → Voice, Voice → Home, Voice → live/task Island and Island → Home transfers use a short-lived mailbox. Emergency epoch invalidates pending transfers even after resume; safety-gated claims cannot restore motion during screen-off, calls, thermal/low-voltage or disabled GPU/reduced-motion states. Live overlay keeps the existing Skydive controls unchanged.
- Configuration recreation uses same-surface checkpoints; EGL recreation preserves simulation and visual clock. Process death intentionally resets ephemeral animation rather than replaying stale task state.
- Debug Lab uses the true CP07 overlay; TEST-A/B are local named visual tasks and no action execution occurs.

Verification: CoreContinuityEngineTest covers legacy and named deterministic continuation, task isolation and mass, invalid data, expiry, one-shot routing, epoch and blocked claims. Run Android verification CI on this commit. Physical Mali GPU rendering, gesture/video comparison, screen-space travel, and authoritative task ID wiring are not established by JVM tests.
