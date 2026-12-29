# R20 — Reliable Offline Assistant

## Scope

This is a focused repair slice for the existing Android app, not a claim of a completed liquid-core/orbital redesign. It reuses the existing XML screens, `CommandGrammar`, `JarvisDb`, `SchedulerManager`, and voice modules.

The user-selected concept is **Reliable offline assistant**: voice, local memory, and tasks should be dependable, with explicit behavior when a cloud service is unavailable or disabled.

## What was changed

- Added `OfflineAssistantPolicy.kt` as a small JVM-testable routing contract.
- Added `ff_offline_assistant_mode`, enabled by default. It can be changed in the existing feature-toggle panel.
- Home now presents local memory and reminders as the primary actions, with Arabic copy instead of sales/WhatsApp-oriented home cards.
- Local memory saves are verified after insertion and have a bounded payload size.
- Memory, inbox, and entity searches use literal `LIKE` escaping (`%`, `_`, and `!`) instead of allowing wildcard broadening.
- Reminder responses use the persisted/scheduled deadline, and failed alarm setup rolls back the pending row and alarm.
- Offline text requests do not silently fall through to Gemini. An explicit `سحابي:`, `cloud:`, or `online:` prefix is required for cloud text.
- Existing explicit local-LLM prefixes remain available through the existing hardware-gated local engine.
- Background raw-text and image cloud calls are disabled in offline mode.
- Voice preferences prefer local engines. In offline mode, cloud STT is removed from the fallback chain. If Android on-device recognition is unavailable, the app reports an error instead of opening a network recognizer.
- Cloud audio transcription/analysis is stopped in offline mode; the recording is not uploaded. Turning off offline mode is required for cloud audio.

## Behavior matrix

| Situation | Offline mode ON (default) | Offline mode OFF |
|---|---|---|
| `تذكر ...` / `ابحث عن ...` | Local SQLite memory | Local SQLite memory |
| `ذكرني بعد ...` | Local reminder and alarm | Local reminder and alarm |
| Ordinary free-form question | Local-only explanation; no automatic cloud request | Existing cloud/local routing |
| `سحابي: ...` | Explicit cloud text request | Explicit cloud text request |
| `محلي: ...` | Existing local-LLM route, subject to hardware/model gates | Existing local-LLM route |
| Voice recognition | Local preference; clear error if no local recognizer | Existing voice routing |
| Voice-note/shared-audio analysis | Blocked; recording is not sent | Existing cloud audio analysis |
| Background raw AI/image analysis | Blocked | Existing behavior |

## Validation performed

- `OfflineAssistantPolicyTest`: 4 policy tests executed successfully with the standalone Kotlin compiler and a lightweight local JUnit shim.
- Additional standalone policy smoke checks passed.
- SQLite in-memory checks passed for literal `%`, `_`, and `!` patterns in memory and combined inbox queries.
- `tab_home.xml` parsed successfully, and delimiter checks passed for every edited Kotlin file.
- The Kotlin compiler was available through temporary tooling under `/tmp`; no toolchain files were added to the app archive.

## Not validated

No full Gradle build, Android unit-test task, APK build, or physical-device QA was run in this sandbox. The Android SDK and a usable Gradle/Android toolchain were not available. The existing local LLM HTTP bridge and on-device STT provider still require on-device verification. Advanced tabs remain available; this slice does not remove or certify them.

## Device QA checklist

1. Install the archive-built APK and confirm the home status shows local memory/task counts.
2. Save a memory, read it back, and search for literal `%`, `_`, and `!` text.
3. Create a reminder a few minutes ahead and verify the displayed time and the actual alarm.
4. Test voice on a supported Android on-device STT provider; verify an unsupported device gets a clear local error and no cloud recognizer opens.
5. Verify ordinary text does not call Gemini in offline mode, while `سحابي: ...` is an explicit cloud opt-in.
6. Verify shared/voice-note audio is not uploaded in offline mode.
7. Turn offline mode off only when cloud behavior is intended, then repeat the cloud text/audio checks with a test key.
