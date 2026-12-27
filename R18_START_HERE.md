# JARVIS OS V3 R18 — Engineering Stabilization & Safety Hardening

Incoming baseline: `JARVIS_OS_V3_R17_LOCAL_INTELLIGENCE.txt` (`710` files, `manifest_sha256`: `1511551877a890ec52f9b9d217a49b235c270c685ec38f3c69e89eb443bfc352`).

## R18 Changes (11 Kotlin files patched, 0 protected files modified)
1. **T1-01 & T1-07 (`JarvisAccessibilityService.kt`)**: Wired `DeviceContextMonitor.stop()` with a `contextMonitorStarted` guard in `cleanupOverlaysAndState()`, and called `killSwitchExecutor.shutdownNow()` in `onDestroy()`.
2. **T1-02 (`UnifiedTaskRuntime.kt`)**: Stopped `cancel()` from clearing `OrganismStateBus.localTaskActive` while `workerActive` is still `true` (cleared in worker `finally`); surfaced failed terminal `put()` commits in `LocalResult` (`ok = false` with warning text); logged failed recovery/cancel commits.
3. **T1-03 (`DeviceContextMonitor.kt`)**: Added `pendingLock` and `stateLock`, guarded delayed `pendingForegroundRunnable`/`pendingOfflineRunnable` on `refCount.get() > 0`, and cleared failed registration handles (`systemReceiver`, `netCallback`, `audioCallback`).
4. **T1-04 (`AlarmReceiver.kt`)**: Converted `lastRecovery` to `AtomicLong`, cancelled `timeoutRunnable` on `mainHandler` in `finally`, and wrapped `scheduleTaskAlarm()` in `runCatching`.
5. **T2-01 (`GeminiClient.kt`)**: Completed R13 `NetworkCircuitBreaker` parity on `ask()` (non-2xx failure + 2xx success) and `askWithAudio()` (pre-flight `canAttemptCloud`, non-2xx failure, `catch` failure, 2xx success).
6. **T2-02, T2-03 & T2-04 (`JarvisDb.kt`, `WorkVaultRepository.kt`)**: Added `ESCAPE '!'` + `LocalSearchPolicy.literalLike(...)` in `listWaGroupsFiltered()` and `searchInboxHistory()`; stepped `PRAGMA busy_timeout = 3000` cursor via `.use { it.moveToFirst() }`; added `WorkVaultRepository.resetEnsureFlag()` and called it from `JarvisDb.resetInstance()`.
7. **T2-06 (`RegistryAtomicWrite.kt`)**: Cleared `tmp = null` after `Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)` succeeds and added best-effort parent directory `FileChannel.force(true)`.
8. **T3-01, T3-02 & T3-04 (`ActionEngine.kt`)**: Captured and released `INDEX_GROUPS` lease token (`AutomationSupervisor.release("INDEX_GROUPS", indexLeaseToken)`); removed global `cancelFlag.set(false)` from `replaySkillSteps()`; failed closed (`return false`) in `verifyOpenChatHeaderMatches()` when header nodes are absent.
9. **T3-03 (`CommandGrammar.kt`)**: Added bounded thread-safe `consumedApprovalTokens` map inside `confirmPending()` and passed `consumedTokens` to `PolicyGate.decide()` to block SHA-256 approval replay.
10. **T3-05 (`WaAutoReplyEngine.kt`)**: Added `recentReplyDedup` (`ConcurrentHashMap`, 15s TTL) inflight/content deduplication guard keyed by `accountProfile|sbnKey|messageText.hashCode()`.

## Verification Status (Honest Reporting)
- **Verified in this VM**: Python 3 restoration & SHA-256 verification (`710/710` R17 baseline, all R18 files), `20/20` protected files byte-identical, `handoff/04_TEST_SQLITE_SCHEMA.py` (`PASS`), `master/R15/check_sql.py` (`PASS 6 SQLite checks`), new Python SQLite `LIKE ESCAPE '!'` regression check (`PASS 3 assertions`), static invariant checks (`MainActivity.kt` = 565 lines, 6 XML layouts, 0 FTS5 DDL, 0 RenderEffect/BlurMaskFilter calls, 0 `removeAllCookies`, Whisper port `8081` preserved, `LOCAL_USER_APPROVED` preserved).
- **NOT verified in this VM**: `kotlinc`, `gradle`, and Android SDK are not installed (`java` OpenJDK 17.0.21.1 and `python3` only). No Gradle compile, JUnit execution, or physical Itel S25 Ultra QA was run. Legacy `master/R06/check_sql.py` and `master/R07/check_sql.py` exited 1 due to SQLite regex drift after R15's predicate update.
- **New JUnit file**: `app/src/test/java/com/jarvis/os/R18EngineeringHardeningTest.kt` written, ready for `./gradlew :app:testDebugUnitTest`.
