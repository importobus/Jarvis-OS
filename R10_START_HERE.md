# JARVIS OS V3 R10 — Time & Device Rules
Base: JARVIS_OS_V3_R09_RECOVERY_AND_INTERACTION. This branch does not include an unapplied Gemini stabilization report. Merge the actual Gemini source when delivered, using R08 common ancestry. No APK in this delivery.

## Entry points and behavior
- متابعة وتذكير → المؤقت المستمر: CountdownSheet → CountdownPolicy → JarvisDb/scheduled_tasks(category=COUNTDOWN) → SchedulerManager/AlarmReceiver → ReminderDelivery. Start 1–10080 minutes; one active timer at a time; pause is atomic before the deadline, resume uses the saved remaining time, cancel works while paused or running. Timed reminders and the R09 recovery mechanism are reused. The timer is a wall-clock countdown; manually changing the phone time affects it. After reopening, the state comes from SQLite. Timer notifications have no snooze action, to avoid resurrecting a previous timer. It shares notification permissions and exact-alarm restrictions with other reminders. Timer may show Due until the alarm callback occurs; the sheet refreshes every five seconds while due. 
- System health → daily care rules: threshold for charge 50–100%, available storage 1–30%, temperature 38–50°C; configurable cooldown 1–1440 minutes for each preset; independent toggles; default cooldown inherited if no override. Charge resets 5 percentage points below target; thermal clears 3°C below threshold; storage clears 3 percentage points above threshold. Thermal is an optional customized battery temperature rule, independent of existing staged care, so enabling both can produce two notifications. New rule settings use existing preferences. 
- Quiet hours: ongoing charge/storage/thermal re-evaluate on resume or next telemetry. Network transition requests suppressed by quiet hours/permission/cooldown are persisted and retried on app resume if still current; opposite transition cancels obsolete pending requests. No background polling or exact quiet-end delivery guarantee. 
- Backup: SystemTabController uses existing heavy-media executor and disables export while running. Android share chooser is opened on UI thread after successful export.
- Existing CP07/Live protected source untouched. Layout XML count unchanged. No advanced TTS.
- Source scope and links: master/R10/PRODUCT_SCOPE_AR.md; R03 registry retained. Evidence and ledger in master/R10.
 
## Device acceptance (not executed)
1. Start 2-minute countdown, leave activity, reopen; pause halfway, close and reopen then resume; verify remaining and final notification. Test cancel, overdue, reboot, permission denial, and no duplicate active timer. 
2. Enable per-rule charge 80%, storage 10%, thermal 43°C. Trigger threshold crossing, oscillate below and above threshold, recover and repeat after cooldown. Verify quiet-hours suppression and pending network event retry on reopen, with stale network events discarded.
3. Export encrypted backup from main UI. Confirm button disabled for one export, UI reacts normally, chooser opens and encrypted artifact restores on a test installation.
4. Run prior R09 device acceptance. 
