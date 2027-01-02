package com.jarvis.os

import android.app.Activity
import android.graphics.Color
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog

/** Native UI for the existing SQLite recipe lifecycle and notification-only reminders. */
internal object UnifiedRecipePanels {
    private val kit=ObsidianSheetFactory
    private fun label(a:Activity,s:String)=TextView(a).apply{text=s;setTextColor(Color.parseColor(kit.INK_PRIMARY));textSize=15f;setTextIsSelectable(true)}
    private fun field(a:Activity,s:String)=EditText(a).apply{hint=s;setSingleLine(true);setTextColor(Color.WHITE);isSaveEnabled=false}
    fun recipes(a:Activity) {
        ObsidianBottomSheet.show(a,"الوصفات المحلية / Local recipes","خطوات قراءة محلية • تجربة واعتماد قبل التشغيل",secure=true){h->
            val b=h.contentContainer
            val name=field(a,"اسم الوصفة / Recipe name").apply{filters=arrayOf(android.text.InputFilter.LengthFilter(48))}
            b.addView(name)
            val checks=LocalRecipePolicy.Step.entries.map{ step->
                CheckBox(a).apply{text=step.label;setTextColor(Color.WHITE);minimumHeight=kit.dp(a,48);b.addView(this)}
            }
            val status=label(a,"");b.addView(status)
            var busy=false
            fun execute(verb:LocalRecipePolicy.Verb){
                if(busy)return
                val n=name.text.toString().trim()
                val prefix=when(verb){
                    LocalRecipePolicy.Verb.TEACH->"علّم وصفة "
                    LocalRecipePolicy.Verb.TEST->"جرب وصفة "
                    LocalRecipePolicy.Verb.APPROVE->"اعتمد وصفة "
                    LocalRecipePolicy.Verb.RUN->"شغل وصفة "
                    LocalRecipePolicy.Verb.LIST->"الوصفات"
                }
                val raw=when(verb){
                    LocalRecipePolicy.Verb.LIST->prefix
                    LocalRecipePolicy.Verb.TEACH->prefix+n+": "+LocalRecipePolicy.Step.entries.filterIndexed{i,_->checks[i].isChecked}.joinToString("؛"){it.label}
                    else->prefix+n
                }
                val parsed=LocalRecipePolicy.parse(raw)
                if(parsed !is LocalRecipePolicy.Parsed.Valid){status.text=(parsed as? LocalRecipePolicy.Parsed.Invalid)?.message?:"إدخال غير صالح";return}
                fun run(){
                    if(busy)return
                    busy=true;status.text="جارٍ التنفيذ…"
                    JarvisExecutors.uiDb.execute{
                        val text=runCatching{LocalRecipeRuntime.handle(a.applicationContext,parsed.command).message}.getOrElse{"تعذر التنفيذ / Failed"}
                        a.runOnUiThread{busy=false;if(h.dialog.isShowing)status.text=text}
                    }
                }
                if(verb==LocalRecipePolicy.Verb.APPROVE){
                    AlertDialog.Builder(a).setTitle("اعتماد الوصفة؟").setMessage(n)
                        .setNegativeButton("إلغاء",null).setPositiveButton("اعتماد"){_,_->run()}.show()
                }else run()
            }
            listOf("حفظ مسودة / Draft" to LocalRecipePolicy.Verb.TEACH,"تجربة / Rehearse" to LocalRecipePolicy.Verb.TEST,
                "اعتماد / Approve" to LocalRecipePolicy.Verb.APPROVE,"تشغيل / Run" to LocalRecipePolicy.Verb.RUN,"عرض الوصفات / List" to LocalRecipePolicy.Verb.LIST)
                .forEach{(title,verb)->b.addView(kit.secondaryButton(a,title){execute(verb)})}
            b.addView(kit.secondaryButton(a,"إيقاف الوصفات / Stop"){LocalRecipeRuntime.cancelAll();status.text="طُلب الإيقاف"})
        }
    }
    fun reminders(a:Activity){
        ObsidianBottomSheet.show(a,"متابعة وتذكير / Follow-up","إشعار فقط • لا إرسال تلقائي",secure=true){h->
            val b=h.contentContainer
            val title=field(a,"عنوان التذكير").apply{filters=arrayOf(android.text.InputFilter.LengthFilter(150))}
            val minutes=field(a,"بعد كم دقيقة؟").apply{inputType=android.text.InputType.TYPE_CLASS_NUMBER;setText("30")}
            b.addView(title);b.addView(minutes)
            var clockMinute: Int? = null
            val clockChoice = RadioGroup(a)
            val relative = RadioButton(a).apply { id = View.generateViewId(); text = "بعد مدة / In minutes" }
            val absolute = RadioButton(a).apply { id = View.generateViewId(); text = "في الساعة / At time" }
            clockChoice.addView(relative)
            clockChoice.addView(absolute)
            relative.isChecked = true
            b.addView(clockChoice)
            val pickTime = kit.secondaryButton(a, "اختيار الساعة / Choose time") {
                val now = java.time.LocalTime.now()
                val initial = clockMinute ?: (now.hour * 60 + now.minute)
                android.app.TimePickerDialog(a, { _, hour, minute ->
                    clockMinute = hour * 60 + minute
                    absolute.text = java.lang.String.format(java.util.Locale.US, "في الساعة / At %02d:%02d", hour, minute)
                }, initial / 60, initial % 60, android.text.format.DateFormat.is24HourFormat(a)).show()
            }
            b.addView(pickTime)
            pickTime.visibility = View.GONE
            clockChoice.setOnCheckedChangeListener { _, id ->
                val fixed = id == absolute.id
                minutes.visibility = if (fixed) View.GONE else View.VISIBLE
                pickTime.visibility = if (fixed) View.VISIBLE else View.GONE
            }
            val choices = listOf(RecurrenceType.ONCE, RecurrenceType.DAILY, RecurrenceType.WEEKLY)
            val labels = listOf("مرة واحدة / Once", "يومي / Daily", "أسبوعي / Weekly")
            val repeat = Spinner(a).apply {
                adapter = ArrayAdapter(a, android.R.layout.simple_spinner_dropdown_item, labels)
                contentDescription = "تكرار التذكير / Repeat"
            }
            b.addView(repeat)
            val status=label(a,"");b.addView(status)
            val deliveryStatus = label(a, "")
            b.addView(deliveryStatus)
            b.addView(kit.secondaryButton(a, "إعدادات الإشعارات / Notification settings") {
                runCatching {
                    a.startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, a.packageName))
                }.onFailure { status.text = "تعذر فتح إعدادات الإشعارات" }
            })
            val list=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
            var busy=false
            val clocks = mutableListOf<Pair<TextView, Long>>()
            val clockTick = object : Runnable {
                override fun run() {
                    if (!h.dialog.isShowing) return
                    val now = System.currentTimeMillis()
                    clocks.forEach { (view, due) -> view.text = ReminderTime.remaining(due, now) }
                    if (clocks.any { it.second > now }) list.postDelayed(this, 1000)
                }
            }
            fun render(){
                JarvisExecutors.uiDb.execute{
                    val result = runCatching {
                        val db = JarvisDb.getInstance(a.applicationContext)
                        db.getPendingScheduledTasks() to db.pendingReminderDeliveryIds().size
                    }
                    a.runOnUiThread{
                        if(!h.dialog.isShowing)return@runOnUiThread
                        list.removeCallbacks(clockTick)
                        clocks.clear()
                        list.removeAllViews()
                        val (tasks, waitingNotifications) = result.getOrElse {
                            list.addView(label(a, "تعذّر تحميل التذكيرات. جرّب تحديث القائمة."))
                            return@runOnUiThread
                        }
                        deliveryStatus.text = if (waitingNotifications > 0)
                            "إشعارات في انتظار التسليم / Pending delivery: $waitingNotifications"
                            else "لا توجد إشعارات تنتظر التسليم / No pending delivery"
                        if(tasks.isEmpty())list.addView(label(a,"لا توجد تذكيرات معلقة"))
                        tasks.take(50).forEach{t->
                            list.addView(label(a,t.title+"\n"+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(t.triggerAtMs))))
                            if (t.contextTrigger == "NONE") {
                                val clock = label(a, "")
                                list.addView(clock)
                                clocks.add(clock to t.triggerAtMs)
                                val index = choices.indexOfFirst { it.name == t.recurrence }
                                if (index > 0) list.addView(label(a, labels[index]))
                            }
                            list.addView(kit.secondaryButton(a,"إلغاء التذكير / Cancel #${t.id}"){
                                if(busy)return@secondaryButton
                                AlertDialog.Builder(a).setMessage("إلغاء التذكير؟").setNegativeButton("رجوع",null).setPositiveButton("إلغاء"){_,_->
                                    busy=true
                                    JarvisExecutors.uiDb.execute{
                                        val ok=runCatching{SchedulerManager.cancelReminder(a.applicationContext,t.id)}.getOrDefault(false)
                                        a.runOnUiThread{busy=false;if(h.dialog.isShowing){status.text=if(ok)"أُلغي التذكير" else "تعذر الإلغاء";render()}}
                                    }
                                }.show()
                            })
                        }
                        clockTick.run()
                    }
                }
            }
            b.addView(kit.primaryButton(a,"جدولة / Schedule"){
                if(busy)return@primaryButton
                val t=title.text.toString().trim();val m=minutes.text.toString().toLongOrNull()
                if(t.isBlank()||(!absolute.isChecked && (m==null||m !in 1..10080))){status.text="أدخل عنوانًا ومدة 1–10080 دقيقة";return@primaryButton}
                val now = System.currentTimeMillis()
                val target = if (absolute.isChecked) {
                    val minute = clockMinute
                    if (minute == null) { status.text = "اختر الساعة أولًا"; return@primaryButton }
                    ReminderTime.next(now, now, "DAILY", minute) ?: return@primaryButton
                } else now + requireNotNull(m) * 60_000L
                val timeText = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(target))
                val frequency = repeat.selectedItemPosition
                AlertDialog.Builder(a).setTitle("جدولة تذكير؟").setMessage("$t\n$timeText • ${labels[frequency]}").setNegativeButton("إلغاء",null)
                    .setPositiveButton("جدولة"){_,_->
                        if(busy)return@setPositiveButton
                        busy=true
                        JarvisExecutors.uiDb.execute{
                            val result=runCatching{SchedulerManager.scheduleReminder(a.applicationContext,t,target,"",choices[frequency])}
                            a.runOnUiThread{busy=false;if(h.dialog.isShowing){status.text=if(result.getOrDefault(-1)>0)"تم تسجيل التذكير. وصول الإشعار يعتمد على صلاحيات النظام." else "لم تتأكد الجدولة؛ راجع القائمة قبل التكرار.";render()}}
                        }
                    }.show()
            })
            b.addView(kit.secondaryButton(a,"المؤقت المستمر / Persistent countdown") { h.dialog.dismiss(); CountdownSheet.show(a) })
            b.addView(label(a,"ساعة إيقاف / Stopwatch — session only"))
            val stopwatch = LocalStopwatch()
            val elapsed = label(a,"00:00:00")
            b.addView(elapsed)
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            val tick = object : Runnable {
                override fun run() {
                    if (!h.dialog.isShowing) return
                    val seconds = stopwatch.elapsed(android.os.SystemClock.elapsedRealtime()) / 1000
                    elapsed.text = java.lang.String.format(java.util.Locale.US,"%02d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60)
                    if (stopwatch.running) handler.postDelayed(this, 250)
                }
            }
            b.addView(kit.secondaryButton(a,"بدء / استئناف • Start / Resume") {
                stopwatch.start(android.os.SystemClock.elapsedRealtime());handler.removeCallbacks(tick);tick.run()
            })
            b.addView(kit.secondaryButton(a,"إيقاف مؤقت / Pause") {
                stopwatch.pause(android.os.SystemClock.elapsedRealtime());handler.removeCallbacks(tick);tick.run()
            })
            b.addView(kit.secondaryButton(a,"تصفير / Reset") {
                stopwatch.reset();handler.removeCallbacks(tick);tick.run()
            })
            b.addView(list)
            b.addView(kit.secondaryButton(a,"إعادة محاولة الإرسال / Retry pending notifications") {
                if (busy) return@secondaryButton
                busy = true
                JarvisExecutors.uiDb.execute {
                    val result = runCatching { ReminderDelivery.retry(a.applicationContext) }
                    a.runOnUiThread {
                        busy = false
                        if (h.dialog.isShowing) {
                            status.text = if (result.isSuccess) "راجع حالة التسليم أعلاه" else "تعذرت المحاولة"
                            render()
                        }
                    }
                }
            })
            b.addView(kit.secondaryButton(a,"تحديث القائمة / Refresh"){render()})
            // Initial load after ObsidianBottomSheet.show() returns and dialog becomes visible.
            b.post{if(h.dialog.isShowing)render()}
        }
    }
}
