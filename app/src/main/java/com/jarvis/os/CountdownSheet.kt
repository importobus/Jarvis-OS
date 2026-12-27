package com.jarvis.os

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.EditText
import android.widget.TextView

/** Persistent timer, using scheduled_tasks and the existing alarm and delivery recovery. */
internal object CountdownSheet {
    fun show(a: Activity) {
        val kit = ObsidianSheetFactory
        val app = a.applicationContext
        ObsidianBottomSheet.show(a, "المؤقت / Countdown", "يستمر بعد إغلاق الصفحة • Persistent") { h ->
            val b = h.contentContainer
            val minutes = EditText(a).apply {
                hint = "الدقائق / Minutes (1–10080)"
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setText("5")
                isSaveEnabled = false
            }
            val display = TextView(a).apply { textSize = 32f; text = "00:00:00"; setTextColor(android.graphics.Color.parseColor(kit.INK_PRIMARY)) }
            val status = TextView(a).apply { setTextColor(android.graphics.Color.parseColor(kit.INK_PRIMARY)) }
            b.addView(display)
            b.addView(status)
            b.addView(minutes)
            val handler = Handler(Looper.getMainLooper())
            var snapshot: CountdownSnapshot? = null
            var busy = false
            var closed = false
            var lastDueCheck = 0L
            lateinit var refresh: () -> Unit
            val tick = object : Runnable {
                override fun run() {
                    if (closed || !h.dialog.isShowing) return
                    val now = System.currentTimeMillis()
                    display.text = CountdownPolicy.display(snapshot?.remainingMs(now) ?: 0)
                    val state = snapshot?.status
                    status.text = when (state) {
                        "PAUSED" -> "متوقف مؤقتًا / Paused"
                        "PENDING" -> if (snapshot?.remainingMs(now) == 0L) "حان الموعد / Due" else "يعمل / Running"
                        "DONE" -> "انتهى / Finished"
                        else -> "جاهز / Ready"
                    }
                    if (state == "PENDING" && snapshot?.remainingMs(now) == 0L &&
                        now - lastDueCheck >= 5000 && !busy) {
                        lastDueCheck = now
                        refresh()
                    }
                    handler.postDelayed(this, 1000)
                }
            }
            fun run(operation: (JarvisDb) -> Unit) {
                if (busy || closed) return
                busy = true
                JarvisExecutors.uiDb.execute {
                    val result = runCatching {
                        val db = JarvisDb.getInstance(app)
                        operation(db)
                        db.countdown()
                    }
                    a.runOnUiThread {
                        busy = false
                        if (closed || !h.dialog.isShowing) return@runOnUiThread
                        result.onSuccess { snapshot = it; handler.removeCallbacks(tick); tick.run() }
                            .onFailure { handler.removeCallbacks(tick); status.text = "تعذّر الإجراء؛ حدّث الحالة / Refresh to check status" }
                    }
                }
            }
            refresh = { run {} }
            b.addView(kit.primaryButton(a, "بدء / Start") {
                val duration = minutes.text.toString().toLongOrNull()?.takeIf { it in 1..10080 }
                if (duration == null) { minutes.error = "1–10080"; return@primaryButton }
                run { db ->
                    val id = db.startCountdown(duration * 60_000L, System.currentTimeMillis())
                    check(id > 0)
                    val timer = requireNotNull(db.countdown())
                    SchedulerManager.scheduleTaskAlarm(app, id, "انتهى المؤقت / Timer finished", timer.dueMs)
                }
            })
            b.addView(kit.secondaryButton(a, "إيقاف مؤقت / Pause") {
                run { db ->
                    val id = requireNotNull(snapshot).id
                    check(db.pauseCountdown(id, System.currentTimeMillis()))
                    SchedulerManager.cancelTaskAlarm(app, id)
                }
            })
            b.addView(kit.secondaryButton(a, "استئناف / Resume") {
                run { db ->
                    val id = requireNotNull(snapshot).id
                    check(db.resumeCountdown(id, System.currentTimeMillis()))
                    SchedulerManager.scheduleTaskAlarm(app, id, "انتهى المؤقت / Timer finished", requireNotNull(db.countdown()).dueMs)
                }
            })
            b.addView(kit.secondaryButton(a, "إلغاء / Cancel") {
                run { db ->
                    val id = requireNotNull(snapshot).id
                    check(db.cancelCountdown(id))
                    SchedulerManager.cancelTaskAlarm(app, id)
                }
            })
            b.addView(kit.secondaryButton(a, "تحديث الحالة / Refresh") { run {} })
            h.dialog.setOnDismissListener { closed = true; handler.removeCallbacks(tick) }
            b.post { run {} }
        }
    }
}
