package com.jarvis.os

import android.graphics.Color
import android.text.InputFilter
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog

/** Holds two transient references only for this Activity. Never auto-executes selected text. */
internal class SessionWorkspace(private val host: MainUiHost, private val composer: EditText) {
    private val activity = host.activity
    private val notes = arrayOf("", "")
    private var split = true

    var openHub: (() -> Unit)? = null
    fun appendReference(index:Int,text:String):Boolean {
        if(index !in notes.indices || text.isBlank())return false
        val combined=WorkspacePolicy.append(notes[index],text)?:return false
        notes[index]=combined;return true
    }

    fun open() {
        val a = activity
        val kit = ObsidianSheetFactory
        fun dp(n: Int) = kit.dp(a,n)
        ObsidianBottomSheet.show(a,"مساحة العمل","مرجعان محليان • حفظ مشفر اختياري لاستعادة الجلسة",secure=true) { sheet ->
            val body = sheet.contentContainer
            fun label(s: String) = TextView(a).apply {
                text = s
                textSize = 15f
                setTextColor(Color.parseColor("#B6C9DB"))
                setPadding(0,dp(14),0,dp(8))
            }
            fun add(v: View) {
                body.addView(v,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(8) })
            }
            fun button(s: String, action: () -> Unit) = kit.secondaryButton(a,s,onClick=action)
            fun row(vararg views: View) {
                add(LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL
                    views.forEach { v -> addView(v, LinearLayout.LayoutParams(0,-2,1f).apply {
                        marginEnd = dp(4)
                    }) }
                })
            }
            add(button("جميع المساحات • All centers"){sheet.dialog.dismiss();openHub?.invoke()})
            val panes = LinearLayout(a)
            val result = label("").apply { setTextIsSelectable(true); visibility = View.GONE }
            val editors = notes.mapIndexed { i, value ->
                EditText(a).apply {
                    hint = if(i==0) "أ • القرار السابق" else "ب • المعلومات الجديدة"
                    contentDescription = hint
                    setHintTextColor(Color.parseColor("#A4B6C8"))
                    setTextColor(Color.WHITE)
                    setTextSize(16f)
                    minLines = 3
                    maxLines = 7
                    gravity = android.view.Gravity.TOP or android.view.Gravity.START
                    textDirection = View.TEXT_DIRECTION_FIRST_STRONG
                    isSaveEnabled = false
                    filters = arrayOf(InputFilter.LengthFilter(WorkspacePolicy.LIMIT))
                    setText(value)
                    addTextChangedListener(object : android.text.TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?,start:Int,count:Int,after:Int) {}
                        override fun onTextChanged(s: CharSequence?,start:Int,before:Int,count:Int) {}
                        override fun afterTextChanged(s: android.text.Editable?) {
                            notes[i] = s.toString()
                            result.visibility = View.GONE
                            result.text = ""
                        }
                    })
                    panes.addView(this)
                }
            }
            fun layoutPanes() {
                val wide = split && a.resources.configuration.screenWidthDp >= 520
                panes.orientation = if(wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                editors.forEach { it.layoutParams = if(wide) LinearLayout.LayoutParams(0,-2,1f)
                    else LinearLayout.LayoutParams(-1,-2) }
            }
            layoutPanes()
            add(panes)
            val splitToggle=androidx.appcompat.widget.SwitchCompat(a).apply {
                text = "مرجعان جنبًا إلى جنب"
                setTextColor(Color.WHITE)
                minimumHeight = dp(48)
                isChecked = split
                setOnCheckedChangeListener { _, state -> split = state; layoutPanes() }
            }
            if(a.resources.configuration.screenWidthDp >= 520) add(splitToggle)
            var busyCheckpoint=false
            val checkpointStatus=label("الجلسة مؤقتة حتى تختار حفظ نقطة استعادة.")
            add(checkpointStatus)
            fun checkpoint(action:String,block:()->WorkspaceSnapshot?){
                if(busyCheckpoint){host.toast("انتظر اكتمال العملية");return}
                busyCheckpoint=true;checkpointStatus.text="جارٍ $action…"
                val before=notes.toList()
                JarvisExecutors.uiDb.execute{
                    val res=runCatching(block)
                    host.runUiSafe{
                        busyCheckpoint=false
                        if(!sheet.dialog.isShowing)return@runUiSafe
                        res.onSuccess{saved->
                            if(action=="استعادة"){
                                if(saved==null)checkpointStatus.text="لا توجد نقطة محفوظة"
                                else if(before!=notes.toList() || before.any{it.isNotBlank()}) {
                                    AlertDialog.Builder(a).setMessage("استبدال المرجعين الحاليين بالنقطة المحفوظة؟")
                                        .setNegativeButton("إلغاء",null).setPositiveButton("استعادة"){_,_->
                                            if(sheet.dialog.isShowing){editors[0].setText(saved.first);editors[1].setText(saved.second);split=saved.split;splitToggle.isChecked=split;layoutPanes();checkpointStatus.text="تمت الاستعادة"}
                                        }.show()
                                } else {editors[0].setText(saved.first);editors[1].setText(saved.second);split=saved.split;splitToggle.isChecked=split;layoutPanes();checkpointStatus.text="تمت الاستعادة"}
                            } else checkpointStatus.text="تم $action"
                        }.onFailure{checkpointStatus.text="تعذر $action؛ لم تُستبدل المراجع الحالية"}
                    }
                }
            }
            row(button("حفظ نقطة استعادة"){
                val snapshot=WorkspaceSnapshot(notes[0],notes[1],split,System.currentTimeMillis())
                AlertDialog.Builder(a).setMessage("حفظ المرجعين على الجهاز مشفرين؟ يستبدل أي نقطة سابقة.")
                    .setNegativeButton("إلغاء",null).setPositiveButton("حفظ"){_,_->checkpoint("حفظ"){WorkspaceCheckpoint.save(a.applicationContext,snapshot);null}}.show()
            },button("استعادة"){checkpoint("استعادة"){WorkspaceCheckpoint.restore(a.applicationContext)}})
            add(button("حذف نقطة الاستعادة"){
                AlertDialog.Builder(a).setMessage("حذف النسخة المشفرة فقط؟ تبقى المراجع الحالية.")
                    .setNegativeButton("إلغاء",null).setPositiveButton("حذف"){_,_->checkpoint("حذف"){WorkspaceCheckpoint.clear(a.applicationContext);null}}.show()
            })
            fun importComposer(i:Int){
                val t=WorkspacePolicy.excerpt(composer.text.toString(),composer.selectionStart,composer.selectionEnd)
                if(t.isBlank()){host.toast("لا يوجد نص في مسودة الأمر");return}
                val next=WorkspacePolicy.append(notes[i],"Source: command draft (user selected)\n"+t)
                if(next==null)host.toast("المرجع ممتلئ")else editors[i].setText(next)
            }
            row(button("استيراد المسودة إلى أ"){importComposer(0)},button("استيراد المسودة إلى ب"){importComposer(1)})
            fun search(i:Int) = UnifiedLocalSearchSheet.show(a) { text ->
                val field = editors[i]
                val next = listOf(field.text.toString(),text).filter { it.isNotBlank() }.joinToString("\n")
                if(next.length > WorkspacePolicy.LIMIT) {host.toast("المساحة غير كافية. اختر نصًا أقصر.");false}
                else {field.setText(next);true}
            }
            row(button("بحث إلى أ"){search(0)},button("بحث إلى ب"){search(1)})
            row(button("ويب إلى أ"){ResearchBrowserSheet.show(a){t->
                val next=listOf(editors[0].text.toString(),t).filter{it.isNotBlank()}.joinToString("\n")
                if(next.length<=WorkspacePolicy.LIMIT){editors[0].setText(next);true} else false
            }},button("ويب إلى ب"){ResearchBrowserSheet.show(a){t->
                val next=listOf(editors[1].text.toString(),t).filter{it.isNotBlank()}.joinToString("\n")
                if(next.length<=WorkspacePolicy.LIMIT){editors[1].setText(next);true} else false
            }})
            add(kit.primaryButton(a,"مقارنة السطور محليًا") {
                if(notes.any { it.isBlank() }) host.toast("أضف نصًا في كل مرجع")
                else {
                    val titles = listOf("مشترك","في أ فقط","في ب فقط")
                    result.text = WorkspacePolicy.compare(notes[0],notes[1]).mapIndexed { i,lines ->
                        titles[i] + " (" + lines.size + ")\n" + lines.joinToString("\n").ifEmpty { "—" }
                    }.joinToString("\n\n")
                    result.visibility = View.VISIBLE
                }
            })
            add(result)
            fun insert(field: TextView) {
                val part = WorkspacePolicy.excerpt(field.text.toString(),field.selectionStart,field.selectionEnd)
                if(part.isBlank()) { host.toast("لا يوجد نص للإدراج"); return }
                sheet.dialog.dismiss()
                host.selectTab(0)
                composer.visibility = View.VISIBLE
                a.findViewById<View>(R.id.commandCapsuleHost)?.visibility = View.VISIBLE
                if(composer.text.isNotEmpty()) composer.append("\n")
                composer.append(part)
                composer.requestFocus()
                composer.setSelection(composer.length())
            }
            add(label("أضف التحديد أو النص كاملًا إلى الأمر للمراجعة دون إرساله"))
            row(button("أ"){insert(editors[0])},button("ب"){insert(editors[1])},button("المقارنة"){insert(result)})
            row(button("طي المساحة"){sheet.dialog.dismiss()},button("مسح المرجعين"){
                AlertDialog.Builder(a).setMessage("حذف المرجعين من هذه الجلسة؟")
                    .setNegativeButton("رجوع",null).setPositiveButton("مسح"){_,_->editors.forEach { it.setText("") }}.show()
            })
            var writing = false
            fun save(i:Int) {
                val f = editors[i]
                val text = WorkspacePolicy.excerpt(f.text.toString(),f.selectionStart,f.selectionEnd)
                if (writing || text.isBlank()) { host.toast("اختر نصًا وانتظر اكتمال الحفظ"); return }
                val prompt = AlertDialog.Builder(a).setTitle("حفظ قرار في الذاكرة المحلية؟")
                    .setMessage(text).setNegativeButton("إلغاء",null)
                    .setPositiveButton("حفظ"){_,_ ->
                        writing = true
                        JarvisExecutors.uiDb.execute {
                            val saved = runCatching {
                                JarvisDb.getInstance(a.applicationContext).addMemory(text,"decision","LOCAL_USER_APPROVED") > 0
                            }.getOrDefault(false)
                            host.runUiSafe {
                                writing = false
                                host.toast(if(saved) "حُفظ القرار. ابحث عنه بكلمات من النص." else "تعذر الحفظ. بقي النص في المساحة.")
                                if(saved) host.refreshDashboard()
                            }
                        }
                    }.create()
                prompt.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                prompt.show()
            }
            row(button("حفظ قرار أ"){save(0)},button("حفظ قرار ب"){save(1)})
            add(label("الإملاء إلى ب • يستخدم التعرّف الصوتي للنظام وقد يتصل بالشبكة. ينتهي بإغلاق المساحة."))
            val state = label("الميكروفون متوقف")
            val wake = WakeWordMonitor(a,{ command ->
                if(sheet.dialog.isShowing) {
                    val f = editors[1]
                    val next = (f.text.toString()+"\n"+command).trim()
                    if(next.length <= WorkspacePolicy.LIMIT) f.setText(next)
                    else host.toast("لا توجد مساحة إضافية")
                }
            },{ state.text = it })
            add(state)
            row(button("يا جارفيس • تشغيل"){
                when {
                    a.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
                        android.content.pm.PackageManager.PERMISSION_GRANTED ->
                        host.toast("امنح إذن الميكروفون من إعدادات التطبيق أولًا")
                    GeminiLiveClient.isActive() -> host.toast("أنه جلسة Live أولًا")
                    else -> wake.start()
                }
            },button("إيقاف الإملاء"){ wake.stop() })
            val guard = object: androidx.lifecycle.DefaultLifecycleObserver {
                override fun onPause(owner: androidx.lifecycle.LifecycleOwner) { if(wake.isActive()) wake.stop() }
            }
            a.lifecycle.addObserver(guard)
            sheet.dialog.setOnDismissListener { wake.stop(); a.lifecycle.removeObserver(guard) }
            add(label("مراكز جارفيس"))
            row(button("المهام"){ UnifiedTaskCenterSheet.show(a){host.refreshDashboard()} },
                button("الخزنة"){ EntityVaultHubSheet.show(a) })
            row(button("الوارد"){ InteractiveInboxSheet.show(a){host.refreshDashboard()} },
                button("قواعد الرد"){ AutoReplyRulesSheet.show(a){host.refreshDashboard()} })
            row(button("المورّدون"){ SupplierRelaySheet.show(a){host.refreshDashboard()} },
                button("الصفقات"){ ShadowDealLedgerSheet.show(a) })
            add(label(if(ActionEngine.hasService()) "خدمة التفاعل متصلة" else "خدمة التفاعل غير متصلة"))
            row(button("النظام"){sheet.dialog.dismiss();host.selectTab(3)},
                button("إيقاف الأتمتة"){ActionEngine.stopAll();host.toast("طُلب الإيقاف")})
        }
    }
}
