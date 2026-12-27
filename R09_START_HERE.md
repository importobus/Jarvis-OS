# JARVIS OS V3 — R09 | Reminder recovery & window interaction

Source based on R08. Build APK with Gemini using Gradle, JDK 21 and Android SDK 36. New SQLite schema version is 11. Existing rows are preserved and receive delivery_pending=0.

## What changed
| User entry point | Source path | Behavior |
|---|---|---|
| Timed alarm | AlarmReceiver → JarvisDb.fireTimedOccurrence → ReminderDelivery | Claim and next occurrence commit together, with a persisted delivery request. Successful notification submission clears the delivery flag. |
| Wi-Fi reminder | SmartReminderEngine.onWifiReconnected → claimContextReminder → ReminderDelivery | Context claim records the same pending-delivery flag, allowing recovery after interruption. |
| App reopen / boot / clock or permission change | MainActivity / BootReceiver → SchedulerManager.rescheduleAll and ReminderDelivery.retry | Re-arm stored pending timed reminders, retry undelivered notification requests silently. On activity resume, alarm re-arm is throttled to one successful run per minute. |
| Follow-up sheet | UnifiedRecipePanels | Pending-delivery count, notification settings shortcut and manual retry. |
| Scroll | ActionEngine.scrollCurrentScreen | Choose visible candidate inside the target window, use pane height, bound traversal to 300 nodes, revalidate package/window/bounds before dispatch; prefer gesture for hybrid surfaces. |
| Text selection | ActionEngine.selectExactFocusedText | Validate focus, text, cancellation and active window before reporting selection success. |
| Taught recipe | ActionEngine | Stop on failed scroll dispatch instead of advancing blindly. |

## Limits
- Notification submission is best-effort; a crash after OS submission but before acknowledgement may replay the same notification tag. Retries are silent and at most 20 per invocation. Dismissed notification can reappear in that narrow crash window. Permission denial retains requests. Old rows with status DONE before R09 are intentionally not replayed.
- Recovery runs from app entry and the existing system receiver. It is not continuous background work and cannot guarantee delivery during Android force-stop, OEM restrictions or process death with no subsequent recovery trigger. Re-arm failure is retried on a later recovery opportunity.
- Gesture dispatch success is not proof that the page scrolled or clicked correctly. Nested WebView, real Alibaba/Gemini Web, free text selection outside editable fields and overlay hit testing still require phone verification.
- CP07 source/shaders and Gemini Live remain byte-identical to R08. Interface concept CP12 and advanced TTS remain pending. No new APK is included.
- Historical release contracts and evidence are retained in master and handoff. R09 is an incremental release, not full closure of the 144 device scenarios.

## Run
`./gradlew :app:testDebugUnitTest`
`python3 master/R09/test_delivery.py`
`python3 master/R06/check_sql.py`
`python3 master/R07/check_sql.py`
`python3 master/R08/test_occurrences.py`

Device acceptance (not executed here):
1. Upgrade an R08 installation with existing reminder data; verify rows and history persist. Trigger one timed and one Wi-Fi reminder with notifications disabled; enable notifications and reopen. Verify each pending request is submitted and the delivery count clears.
2. Force-close during the claim/send interval using a debug breakpoint. Open again and verify a single notification tag and a single recurring successor. Snooze while recovery is active and check the old request does not reappear.
3. Reboot, change time or grant exact alarm access, and compare pending schedule and actual delivery time.
4. Open Alibaba, Gemini Web and a native list; test both directions, nested and partial-screen lists. Switch apps or resize the pane during scrolling. Confirm dispatch aborts when the target changes and no second gesture is issued after an accepted action.
5. Select a unique phrase in an editable field, then repeat with password, repeated phrase, changed focus and cancellation. Verify no success on stale or protected target.
