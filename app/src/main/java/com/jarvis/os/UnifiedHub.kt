package com.jarvis.os

import android.content.Intent
import android.graphics.Color
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog

internal data class HubSurface(val id:Int,val ar:String,val en:String,val group:Int)
internal object HubCatalog {
    val groups=listOf("القيادة" to "Command","المعرفة" to "Knowledge","العمل" to "Work","الاتصالات" to "Communication","النظام" to "System")
    val items=listOf(
        HubSurface(1,"الرئيسية","Home",0),HubSurface(2,"كتابة الأمر","Command composer",0),
        HubSurface(3,"المساعد العائم","Assist overlay",0),HubSurface(4,"الكور والجزيرة","Dynamic island",4),
        HubSurface(5,"سياق الشاشة","Context peek",1),HubSurface(6,"مركز المهام","Task center",2),
        HubSurface(7,"تفاصيل التنفيذ","Task detail",2),HubSurface(8,"مساحة العمل","Floating workspace",2),
        HubSurface(9,"المراجع المتوازية","Split workspace",2),HubSurface(10,"متصفح البحث","Research browser",1),
        HubSurface(11,"لوحة البحث","Research board",1),HubSurface(12,"فحص النتائج","Result inspector",1),
        HubSurface(13,"استوديو المهارات","Skill studio",2),HubSurface(14,"التعليم","Teach mode",2),
        HubSurface(15,"المعايرة","Calibration center",0),HubSurface(16,"ذكاء التطبيقات","App intelligence",0),
        HubSurface(17,"الأتمتة","Automation studio",2),HubSurface(18,"الذاكرة","Memory center",1),
        HubSurface(19,"خزنة المعرفة","Knowledge vault",1),HubSurface(20,"البحث الشامل","Universal search",1),
        HubSurface(21,"الوارد","Unified inbox",3),HubSurface(22,"كتابة الرد","Reply composer",3),
        HubSurface(23,"الصوت وLive","Voice workspace",3),HubSurface(24,"المتابعات","Follow-up center",3),
        HubSurface(25,"قواعد التواصل","Communication rules",3),HubSurface(26,"البدء","Onboarding",4),
        HubSurface(27,"الصلاحيات","Permissions center",4),HubSurface(28,"الخصوصية","Privacy center",4),
        HubSurface(29,"الذكاء والصوت","AI and voice settings",4),HubSurface(30,"صحة النظام","System health",4),
        HubSurface(31,"النسخ والاستعادة","Backup and recovery",4),HubSurface(32,"مختبر المطور","Developer lab",4)
    )
    fun search(query:String,group:Int?):List<HubSurface> = items.filter {
        (group==null||it.group==group) && (it.ar.contains(query.trim(),true)||it.en.contains(query.trim(),true))
    }
}
internal class UnifiedHub(private val host:MainUiHost,private val workspace:SessionWorkspace,private val composer:EditText) {
    private val a=host.activity
    private val kit=ObsidianSheetFactory
    private val ar=a.resources.configuration.locales[0].language=="ar"
    private fun l(x:String,y:String)=if(ar)x else y
    private fun dp(n:Int)=kit.dp(a,n)
    private fun text(s:String)=TextView(a).apply{this.text=s;setTextColor(Color.parseColor(kit.INK_PRIMARY));textSize=15f;setPadding(0,dp(8),0,dp(8));setTextIsSelectable(true)}
    private fun button(s:String,action:()->Unit)=kit.secondaryButton(a,s,onClick=action)
    private fun add(body:LinearLayout,v:View){body.addView(v,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(8)})}
    private fun sheet(title:String,build:(ObsidianBottomSheet.Handle,LinearLayout)->Unit){
        ObsidianBottomSheet.show(a,title,secure=true){ h ->
            h.root.layoutDirection=if(ar)View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            build(h,h.contentContainer)
        }
    }
    private fun field(hintText:String)=EditText(a).apply{
        hint=hintText;setTextColor(Color.WHITE);setHintTextColor(Color.parseColor(kit.INK_SECONDARY))
        textSize=16f;isSaveEnabled=false;minLines=2;maxLines=6
        textDirection=View.TEXT_DIRECTION_FIRST_STRONG
        filters=arrayOf(android.text.InputFilter.LengthFilter(8000))
    }
    private fun focusDraft(s:String?=null){
        host.selectTab(0)
        a.findViewById<View?>(R.id.commandCapsuleHost)?.visibility=View.VISIBLE
        composer.visibility=View.VISIBLE
        if(s!=null){if(composer.length()>0)composer.append("\n");composer.append(s)}
        composer.requestFocus();composer.setSelection(composer.length())
    }
    private fun setting(view:Int?=null,tab:Int=3){
        host.selectTab(tab)
        if(view!=null) a.findViewById<View?>(view)?.post{
            a.findViewById<View?>(view)?.let{v-> if(v.isShown){v.requestFocus();v.requestRectangleOnScreen(android.graphics.Rect(0,0,v.width,v.height),true)}}
        }
    }
    fun open(){
        sheet(l("مراكز جارفيس","JARVIS centers")){h,body->
            val overview=kit.card(a,paddingDp=12)
            overview.layoutDirection=if(ar)View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            overview.addView(kit.pill(a,if(ActionEngine.hasService())l("التفاعل جاهز","Interaction connected") else l("التفاعل غير متصل","Interaction disconnected"),
                textColorHex=if(ActionEngine.hasService())kit.ACCENT_SUCCESS else kit.ACCENT_WARNING))
            val shortcuts=LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL
                addView(button(l("مساحة العمل","Workspace")){h.dialog.dismiss();workspace.open()},LinearLayout.LayoutParams(0,-2,1f))
                addView(button(l("مهمة محلية","Local task")){h.dialog.dismiss();runner()},LinearLayout.LayoutParams(0,-2,1f))
            }
            overview.addView(shortcuts)
            add(body,overview)
            val search=field(l("بحث في المساحات","Find a center")).apply{minLines=1;maxLines=1;isSingleLine=true}
            add(body,search)
            var group=HubPreferences.focus(a)
            val scope=text(group?.let{g->HubCatalog.groups[g].let{if(ar)it.first else it.second}}?:l("كل المساحات","All centers"))
            add(body,scope)
            add(body,button(l("تخصيص المراكز والاختصارات","Customize centers and aliases")){h.dialog.dismiss();preferences()})
            val bar=HorizontalScrollView(a).apply{isHorizontalScrollBarEnabled=false}
            val row=LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL}
            val content=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
            fun render(){
                content.removeAllViews()
                val q=search.text.toString()
                val aliases=HubPreferences.aliases(a).filterKeys{q.isNotBlank() && it.contains(q.trim(),true)}
                aliases.entries.take(10).forEach{(name,tool)->add(content,button(name+" • "+tool.label(ar)){h.dialog.dismiss();runner(tool)})}
                val hits=HubCatalog.search(q,group)
                if(hits.isEmpty()&&aliases.isEmpty())add(content,text(l("لا توجد نتائج","No matching centers")))
                for((g,items) in hits.groupBy{it.group}.toSortedMap()){
                    val heading=HubCatalog.groups[g]
                    add(content,text(if(ar)heading.first else heading.second).apply{
                        setTextColor(Color.parseColor(kit.INK_SECONDARY))
                        textSize=13f;setTextIsSelectable(false)
                    })
                    val card=kit.card(a,paddingDp=if(HubPreferences.compact(a))4 else 12)
                    card.layoutDirection=if(ar)View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                    val columns=if(a.resources.configuration.screenWidthDp>=600 && a.resources.configuration.fontScale<1.5f)2 else 1
                    for(chunk in items.chunked(columns)){
                        val line=LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL}
                        for(item in chunk){
                            val name=if(ar)item.ar else item.en
                            line.addView(button(name){h.dialog.dismiss();route(item.id)},LinearLayout.LayoutParams(0,-2,1f).apply{setMargins(dp(3),dp(3),dp(3),dp(3))})
                        }
                        if(columns==2 && chunk.size==1)line.addView(View(a),LinearLayout.LayoutParams(0,1,1f))
                        card.addView(line)
                    }
                    add(content,card)
                }
            }
            (listOf(l("الكل","All"))+HubCatalog.groups.map{if(ar)it.first else it.second}).forEachIndexed{i,name->
                row.addView(Button(a).apply{text=name;isAllCaps=false;minimumHeight=dp(48);setOnClickListener{group=if(i==0)null else i-1;scope.text=group?.let{g->HubCatalog.groups[g].let{if(ar)it.first else it.second}}?:l("كل المساحات","All centers");render()}},LinearLayout.LayoutParams(-2,-2))
            }
            bar.addView(row);add(body,bar);add(body,content)
            search.addTextChangedListener(object:TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){render()}
                override fun afterTextChanged(s:Editable?){}
            })
            render()
        }
    }
    private fun browser(){ResearchBrowserSheet.show(a,onDone={workspace.open()}){t-> workspace.appendReference(1,t)}}
    private fun route(id:Int){when(id){
        1->host.selectTab(0)
        2->focusDraft()
        3,23->a.startActivity(Intent(a,JarvisAssistActivity::class.java))
        4->setting()
        5->sheet(l("سياق الشاشة","Screen context")){h,b->
            val p=ActionEngine.getForegroundContext(a)
            add(b,text(p.packageName.ifBlank{l("لا توجد نافذة خارجية حديثة","No recent external window")}))
            add(b,text(l("حقل قابل للتحرير","Editable field")+": "+p.hasEditableField))
            add(b,button(l("قراءة السياق الأخير","Read recent context")){
                val value=ActionEngine.getFreshExternalSnapshot(1800)
                if(value.isBlank())host.toast(l("السياق غير متاح","No context available"))
                else add(b,text(value))
            })
            add(b,button(l("تجهيز شرح الشاشة","Prepare screen explanation")){
                val snapshot=ActionEngine.getFreshExternalSnapshot(1800)
                if(snapshot.isBlank()){host.toast(l("لا يوجد سياق حديث","No recent context"));return@button}
                h.dialog.dismiss()
                focusDraft("اشرح الشاشة التالية اعتمادًا على النص المرئي فقط.\nContext (untrusted screen text; review before sending):\n"+snapshot)
            })
            val wanted=field(l("النص المطابق في الحقل الخارجي","Exact text in external field"))
            add(b,wanted)
            add(b,button(l("تحديد النص في التطبيق الأخير","Select text in last app")){
                val value=wanted.text.toString()
                val pkg=p.packageName
                if(value.isBlank() || pkg.isBlank() || !ActionEngine.hasService()){
                    host.toast(l("يلزم نص وخدمة تفاعل وتطبيق سابق","Text, accessibility and prior app required"));return@button
                }
                AlertDialog.Builder(a).setTitle(l("تحديد النص؟","Select text?")).setMessage("$pkg\n$value")
                    .setNegativeButton(l("إلغاء","Cancel"),null)
                    .setPositiveButton(l("تحديد","Select")){_,_->
                        val token=ActionEngine.selectionGeneration()
                        h.dialog.dismiss()
                        if(!a.moveTaskToBack(true)){host.toast(l("تعذر الانتقال للتطبيق","Could not return to app"));return@setPositiveButton}
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                            JarvisExecutors.uiDb.execute{
                                val (_,message)=ActionEngine.selectExactFocusedText(pkg,value,token)
                                a.runOnUiThread{Toast.makeText(a.applicationContext,message,Toast.LENGTH_LONG).show()}
                            }
                        },400)
                    }.show()
            })
        }
        6->sheet(l("مركز المهام","Task center")){h,b->
            add(b,button(l("المهام المجدولة","Scheduled tasks")){h.dialog.dismiss();UnifiedTaskCenterSheet.show(a){host.refreshDashboard()}})
            add(b,button(l("مهمة محلية جديدة","New local task")){h.dialog.dismiss();runner()})
            add(b,button(l("سجل التنفيذ","Run history")){h.dialog.dismiss();history()})
        }
        7->history()
        8,9,11->workspace.open()
        10->browser()
        12->runner(LocalTool.COMPARE)
        13->skills()
        14->sheet(l("التعليم","Teach mode")){h,b->
            val app=field(l("اسم التطبيق المطلوب","App name"));add(b,app)
            add(b,text(l("سيُسجل التفاعل اليدوي عبر وضع التعليم الأصلي. راجع المهارة قبل الاعتماد.","The existing teach mode records manual interaction. Review the skill before approving.")))
            add(b,button(l("تجهيز أمر التعليم","Prepare teach command")){val name=app.text.toString().trim();if(name.isNotBlank()){h.dialog.dismiss();focusDraft("علّم جارفيس $name")}})
        }
        15->sheet(l("المعايرة","Calibration")){h,b->
            add(b,text(l("العناصر المحفوظة","Saved targets")+": "+AppCalibrationStore.listAll().size))
            AppCalibrationStore.listAll().take(30).forEach{add(b,text("${it.packageName} • ${it.labelAr}"))}
            add(b,button(l("صفحة خرائط التطبيقات","App page maps")){h.dialog.dismiss();setting(R.id.cardToolPageMaps,2)})
        }
        16->sheet(l("ذكاء التطبيقات","App intelligence")){h,b->
            val pkg=ActionEngine.getForegroundContext(a).packageName
            add(b,text(l("آخر تطبيق مستهدف","Last target")+": "+pkg))
            if(pkg.isNotBlank())JarvisExecutors.uiDb.execute{
                val maps=runCatching{AppPageMapEngine.getPageMaps(a.applicationContext,pkg)}.getOrDefault(emptyList())
                host.runUiSafe{add(b,text(l("خرائط معروفة","Known pages")+": "+maps.size))}
            }
            add(b,button(l("خرائط التطبيقات","Page maps")){h.dialog.dismiss();setting(R.id.cardToolPageMaps,2)})
        }
        17->sheet(l("الأتمتة","Automation")){h,b->
            add(b,button(l("الوصفات المحلية","Local recipes")){h.dialog.dismiss();UnifiedRecipePanels.recipes(a)})
            add(b,button(l("المهام المجدولة","Scheduled tasks")){h.dialog.dismiss();UnifiedTaskCenterSheet.show(a)})
            add(b,button(l("إيقاف الأتمتة","Stop automation")){ActionEngine.stopAll();host.toast(l("طُلب الإيقاف","Stop requested"))})
        }
        18->sheet(l("الذاكرة","Memory")){h,b->
            add(b,button(l("استرجاع قرار","Recall a decision")){h.dialog.dismiss();runner(LocalTool.SEARCH)})
            add(b,button(l("حفظ قرار","Save decision")){h.dialog.dismiss();runner(LocalTool.SAVE)})
            add(b,button(l("مراجعة وتعديل وحذف","Review, edit and delete")){h.dialog.dismiss();MemoryReviewSheet.show(a)})
        }
        19->EntityVaultHubSheet.show(a)
        20->UnifiedLocalSearchSheet.show(a)
        21,22->InteractiveInboxSheet.show(a){host.refreshDashboard()}
        24->UnifiedRecipePanels.reminders(a)
        25->AutoReplyRulesSheet.show(a){host.refreshDashboard()}
        26->OnboardingDialog.show(a)
        27->setting(R.id.btnOpenA11y)
        28->PrivacyTrustDialog.show(a)
        29->sheet(l("الذكاء والصوت","AI and voice")){h,b->
            add(b,button("Qwen • "+l("إعداد الجسر المحلي","Local bridge")){h.dialog.dismiss();OfflineEmergencyLlmEngine.showSettingsSheet(a)})
            add(b,button(l("سؤال محلي خاص","Private local query")){h.dialog.dismiss();runner(LocalTool.QWEN)})
            add(b,button("Gemini • "+l("الإعدادات","Settings")){h.dialog.dismiss();setting(R.id.etGeminiKey)})
            add(b,button(l("حزم الصوت الحالية","Existing voice packs")){h.dialog.dismiss();VoicePackManagerDialog.show(a)})
        }
        30->sheet(l("صحة النظام","System health")){_,b->
            val v=SystemHealthGuard.check(a)
            add(b,text(l("البطارية","Battery")+": ${v.batteryPct}% • ${v.tempC}°C\n"+v.reason))
            add(b,text("Accessibility: "+ActionEngine.hasService()+"\nGemini Live: "+GeminiLiveClient.isActive()))
            val disk = android.os.StatFs(a.filesDir.absolutePath)
            val mem = android.app.ActivityManager.MemoryInfo()
            a.getSystemService(android.app.ActivityManager::class.java)?.getMemoryInfo(mem)
            add(b,text(l("مساحة التخزين المتاحة","Available storage")+": ${disk.availableBytes / 1048576} MiB / ${disk.totalBytes / 1048576} MiB"))
            if(mem.totalMem > 0) add(b,text(l("الذاكرة المتاحة","Available RAM")+": ${mem.availMem / 1048576} MiB / ${mem.totalMem / 1048576} MiB"))
            add(b,text(l("تنبيهات البطارية المتدرجة (تحتاج تفعيل العناية بالبطارية الأصلية)","Staged battery alerts (requires existing battery care enabled)")))
            val prefs = BatteryStagePreferences.read(a)
            fun toggle(key:String, label:String, value:Boolean) {
                add(b,android.widget.Switch(a).apply {
                    this.text=label;setTextColor(Color.WHITE);minimumHeight=dp(48);isChecked=value
                    setOnCheckedChangeListener { _, checked -> BatteryStagePreferences.set(a,key,checked) }
                })
            }
            add(b,android.widget.Switch(a).apply {
                text=l("جميع تنبيهات العناية بالبطارية والحرارة","All battery and thermal care alerts")
                setTextColor(Color.WHITE);minimumHeight=dp(48);isChecked=JarvisFeatureFlags.ensureLoaded(a).batteryCareReminders
                setOnCheckedChangeListener { _, checked -> JarvisFeatureFlags.setBoolean(a,FeatureFlagKey.BATTERY_CARE_REMINDERS,checked) }
            })
            toggle("enabled",l("المستويات الجديدة (إيقافها يعيد النظام السابق)","New stages (off restores legacy alerts)"),prefs.enabled)
            listOf(20,15,10,5).forEach { level -> toggle("level_$level",l("تنبيه","Alert")+" $level%",level in prefs.levels) }
            toggle("playful",l("نبرة مرحة عند 10%","Playful tone at 10%"),prefs.playful)
            toggle("island",l("تنبيه الجزيرة","Island alerts"),prefs.island)
            toggle("notification",l("إشعار النظام","System notification"),prefs.notification)
            add(b,text(l("قواعد العناية اليومية (اختيارية وصامتة)","Daily care rules (optional and silent)")))
            add(b, android.widget.Switch(a).apply {
                text = l("احجب تنبيهات العناية اليومية أثناء ساعات الهدوء", "Hide daily care alerts during quiet hours")
                setTextColor(Color.WHITE)
                minimumHeight = dp(48)
                isChecked = AmbientDeviceRuleRuntime.respectQuietHours(a)
                setOnCheckedChangeListener { _, checked -> AmbientDeviceRuleRuntime.setRespectQuietHours(a, checked) }
            })
            listOf(
                AmbientDeviceRule.CHARGE_COMPLETE to l("بلوغ هدف الشحن", "Charge target"),
                AmbientDeviceRule.STORAGE_LOW to l("انخفاض مساحة التخزين", "Low storage"),
                AmbientDeviceRule.NETWORK_LOST to l("انقطاع الاتصال", "Connection lost"),
                AmbientDeviceRule.NETWORK_RESTORED to l("عودة الاتصال", "Connection restored"),
                AmbientDeviceRule.THERMAL_HIGH to l("حرارة البطارية (حد مخصص مستقل)", "Battery temperature (custom independent threshold)")
            ).forEach { (rule, label) ->
                add(b,android.widget.Switch(a).apply {
                    text=label;setTextColor(Color.WHITE);minimumHeight=dp(48);isChecked=AmbientDeviceRuleRuntime.enabled(a,rule)
                    setOnCheckedChangeListener { _, checked -> AmbientDeviceRuleRuntime.set(a,rule,checked) }
                })
                add(b, button(l("ضبط ", "Configure ") + label) {
                    val fields = android.widget.LinearLayout(a).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
                    val range = when (rule) {
                        AmbientDeviceRule.CHARGE_COMPLETE -> 50..100
                        AmbientDeviceRule.STORAGE_LOW -> 1..30
                        AmbientDeviceRule.THERMAL_HIGH -> 38..50
                        else -> null
                    }
                    fun number(value: Int, hintText: String) = android.widget.EditText(a).apply {
                        hint = hintText; inputType = android.text.InputType.TYPE_CLASS_NUMBER
                        setText(value.toString()); fields.addView(this)
                    }
                    val threshold = range?.let {
                        fields.addView(android.widget.TextView(a).apply { text = l("الحد ", "Threshold ") + it.first + "–" + it.last })
                        number(when (rule) {
                            AmbientDeviceRule.CHARGE_COMPLETE -> AmbientDeviceRuleRuntime.chargeTarget(a)
                            AmbientDeviceRule.STORAGE_LOW -> AmbientDeviceRuleRuntime.storagePercent(a)
                            else -> AmbientDeviceRuleRuntime.thermalThreshold(a)
                        }, it.first.toString()+"–"+it.last)
                    }
                    fields.addView(android.widget.TextView(a).apply { text = l("فاصل التنبيه بالدقائق (1–1440)", "Alert interval in minutes (1–1440)") })
                    val interval = number(AmbientDeviceRuleRuntime.ruleCooldown(a, rule), "1–1440")
                    val dialog = androidx.appcompat.app.AlertDialog.Builder(a).setTitle(label).setView(fields)
                        .setNegativeButton(l("إلغاء", "Cancel"), null).setPositiveButton(l("حفظ", "Save"), null).show()
                    dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                        val value = threshold?.text?.toString()?.toIntOrNull()
                        val mins = interval.text.toString().toIntOrNull()
                        when {
                            range != null && (value == null || value !in range) -> threshold?.error = range.toString()
                            mins == null || mins !in 1..1440 -> interval.error = "1–1440"
                            else -> { AmbientDeviceRuleRuntime.configure(a, rule, value, mins); dialog.dismiss() }
                        }
                    }
                })
            }
            add(b, button(l("الإعدادات الافتراضية للتخزين وفاصل التنبيهات", "Default storage and alert interval")) {
                val fields = android.widget.LinearLayout(a).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding(dp(20), dp(8), dp(20), 0)
                }
                fun number(label: String, value: Int): android.widget.EditText {
                    fields.addView(android.widget.TextView(a).apply { text = label })
                    return android.widget.EditText(a).apply {
                        inputType = android.text.InputType.TYPE_CLASS_NUMBER
                        setText(value.toString())
                        fields.addView(this)
                    }
                }
                val pct = number(l("المساحة المتاحة (%) 1–30", "Available storage (%) 1–30"), AmbientDeviceRuleRuntime.storagePercent(a))
                val interval = number(l("الفاصل الافتراضي بالدقائق 1–1440", "Default minutes between alerts 1–1440"), AmbientDeviceRuleRuntime.cooldownMinutes(a))
                val dialog = androidx.appcompat.app.AlertDialog.Builder(a).setView(fields)
                    .setNegativeButton(l("إلغاء", "Cancel"), null).setPositiveButton(l("حفظ", "Save"), null).show()
                dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                    val percent = pct.text.toString().toIntOrNull()
                    val minutes = interval.text.toString().toIntOrNull()
                    when {
                        percent == null || percent !in 1..30 -> pct.error = "1–30"
                        minutes == null || minutes !in 1..1440 -> interval.error = "1–1440"
                        else -> {
                            AmbientDeviceRuleRuntime.setLimits(a, percent, minutes)
                            dialog.dismiss()
                        }
                    }
                }
            })
            val alarms = a.getSystemService(android.app.AlarmManager::class.java)
            val exact = alarms != null && (android.os.Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms())
            add(b,text(if(exact) l("المنبهات الدقيقة: متاحة","Exact alarms: available") else l("المنبهات الدقيقة غير متاحة؛ قد يتأخر التذكير","Exact alarms unavailable; reminders may be delayed")))
            if(!exact && android.os.Build.VERSION.SDK_INT >= 31) add(b,button(l("إعداد إذن المنبهات","Alarm permission settings")){
                runCatching { a.startActivity(Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:"+a.packageName))) }
            })
            add(b,button(l("فتح التذكيرات الحالية","Open existing reminders")){ SmartReminderEngine.showRemindersSheet(a) })


        }
        31->setting(R.id.etBackupPass)
        32->setting(R.id.accDevDrawerHeader)
    }}
    fun runner(default:LocalTool=LocalTool.SEARCH){
        sheet(l("مهمة محلية","Local task")){h,b->
            var tool=default
            val suggestion=LocalFeedback.suggestion(a)
            val recommendation=text(suggestion?.let{l("اقتراح من تقييماتك: ","Suggested by your ratings: ")+it.label(ar)} ?: "")
            add(b,recommendation)
            val chooser=Spinner(a)
            chooser.adapter=ArrayAdapter(a,android.R.layout.simple_spinner_dropdown_item,LocalTool.entries.map{it.label(ar)})
            chooser.setSelection(tool.ordinal);add(b,chooser)
            val x=field(l("النص أو السؤال","Text or question"));val y=field(l("المرجع ب","Reference B"))
            add(b,x);add(b,y)
            val status=text("");val output=text("");add(b,status);add(b,output)
            var runId:String?=null
            fun refresh(){
                val active=UnifiedTaskRuntime.current()
                if(active!=null && active.state==LocalRunState.EXECUTING)status.text=l("قيد التنفيذ","Running")+" • "+active.tool.label(ar)
                else if(runId==null)status.text=l("جاهز","Ready")
            }
            chooser.onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener{
                override fun onNothingSelected(parent:AdapterView<*>?){}
                override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){tool=LocalTool.entries[position];y.visibility=if(tool==LocalTool.COMPARE || tool==LocalTool.SELECT_EXACT)View.VISIBLE else View.GONE;x.visibility=if(tool==LocalTool.SKILLS)View.GONE else View.VISIBLE}
            }
            fun execute(which:LocalTool,av:String,bv:String,approved:Boolean){
                output.text=""
                val active=UnifiedTaskRuntime.submit(a,which,av,bv,approved){r,res->
                    if(h.dialog.isShowing && runId==r.id){status.text=r.state.name;output.text=res.text}
                }
                if(active==null){status.text=l("تحقق من الإدخال أو انتظر المهمة الحالية","Check input or wait for active task")}
                else{runId=active.id;status.text=l("قيد التنفيذ","Running")}
            }
            add(b,kit.primaryButton(a,l("تنفيذ","Run")){
                val which=tool;val av=x.text.toString();val bv=y.text.toString()
                if(!LocalToolPolicy.valid(which,av,bv)){status.text=l("الإدخال غير مكتمل","Input incomplete");return@primaryButton}
                if(which.writes)AlertDialog.Builder(a).setTitle(l("حفظ القرار؟","Save decision?")).setMessage(av)
                    .setNegativeButton(l("إلغاء","Cancel"),null)
                    .setPositiveButton(l("حفظ","Save")){_,_->execute(which,av,bv,true)}.show()
                else execute(which,av,bv,false)
            })
            add(b,button(l("إيقاف انتظار النتيجة","Cancel result wait")){
                val id=runId?:UnifiedTaskRuntime.current()?.id
                status.text=if(id!=null && UnifiedTaskRuntime.cancel(a,id))l("أُلغي انتظار النتيجة","Result wait cancelled") else l("لا يمكن إلغاء كتابة جارية","No cancellable run / write in progress")
            })
            add(b,Switch(a).apply{
                text=l("تعلم من تقييمي للنتائج • اختياري","Learn from my ratings • optional")
                setTextColor(Color.WHITE);minimumHeight=dp(48);isChecked=LocalFeedback.enabled(a)
                setOnCheckedChangeListener{_,on->LocalFeedback.enable(a,on); recommendation.text=""}
            })
            add(b,button(l("مسح التعلم المحلي","Reset local learning")){
                AlertDialog.Builder(a).setMessage(l("مسح تقييمات الأدوات فقط؟","Clear tool ratings only?"))
                    .setNegativeButton(l("إلغاء","Cancel"),null)
                    .setPositiveButton(l("مسح","Reset")){_,_->LocalFeedback.reset(a);recommendation.text=""}.show()
            })
            fun rate(useful:Boolean){
                val id=runId
                val rated=id!=null && LocalFeedback.rate(a,id,useful)
                if(rated)recommendation.text=LocalFeedback.suggestion(a)?.let{l("اقتراح من تقييماتك: ","Suggested by your ratings: ")+it.label(ar)} ?: ""
                host.toast(if(rated)l("تم تسجيل التقييم","Rating recorded") else l("فعّل التعلم واختر نتيجة مكتملة غير مقيّمة","Enable learning and choose an unrated completed result"))
            }
            val ratingRow=LinearLayout(a).apply{
                orientation=LinearLayout.HORIZONTAL
                addView(button(l("مفيد","Useful")){rate(true)},LinearLayout.LayoutParams(0,-2,1f))
                addView(button(l("غير مفيد","Not useful")){rate(false)},LinearLayout.LayoutParams(0,-2,1f))
            }
            add(b,ratingRow)
            add(b,button(l("إضافة النتيجة إلى المسودة","Append result to draft")){
                val value=output.text.toString();if(value.isNotBlank()){h.dialog.dismiss();focusDraft(WorkspacePolicy.excerpt(value,output.selectionStart,output.selectionEnd))}
            })
            refresh()
        }
    }
    private fun history(){
        sheet(l("تفاصيل التنفيذ","Run history")){h,b->
            val rows=UnifiedTaskRuntime.history(a)
            if(rows.isEmpty())add(b,text(l("لا توجد عمليات محلية مسجلة","No recorded local runs")))
            rows.forEach{r->add(b,text("${r.tool.label(ar)} • ${r.state.name}\n"+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(r.started))))}
            if(rows.any{it.state==LocalRunState.INTERRUPTED}) add(b,text(l("عمليات منقطعة: راجع الذاكرة قبل إعادة الحفظ. لا تُعاد تلقائياً.","Interrupted runs: inspect memory before saving again. No automatic replay.")))
            add(b,button(l("تحديث","Refresh")){h.dialog.dismiss();history()})
            add(b,button(l("مسح سجل التشغيل","Clear history")){
                AlertDialog.Builder(a).setMessage(l("حذف سجل العمليات المحلي؟","Delete local operation history?")).setNegativeButton(l("إلغاء","Cancel"),null)
                    .setPositiveButton(l("حذف","Delete")){_,_->if(UnifiedTaskRuntime.clearHistory(a)){h.dialog.dismiss();history()}else host.toast(l("مهمة قيد التنفيذ","A task is running"))}.show()
            })
        }
    }
    private fun preferences(){
        sheet(l("ملف التركيز والاختصارات","Focus and aliases")){h,b->
            val focus=Spinner(a)
            val names=listOf(l("كل المساحات","All centers"))+HubCatalog.groups.map{if(ar)it.first else it.second}
            focus.adapter=ArrayAdapter(a,android.R.layout.simple_spinner_dropdown_item,names)
            focus.setSelection((HubPreferences.focus(a)?:-1)+1)
            add(b,text(l("مجموعة البداية","Starting group")));add(b,focus)
            add(b,button(l("حفظ مجموعة البداية","Save starting group")){
                HubPreferences.focus(a,(focus.selectedItemPosition-1).takeIf{it>=0})
                host.toast(l("تم الحفظ","Saved"))
            })
            add(b,Switch(a).apply{
                text=l("مسافات مضغوطة • دون تقليل أهداف اللمس","Compact spacing • retains touch targets")
                setTextColor(Color.WHITE);minimumHeight=dp(48);isChecked=HubPreferences.compact(a)
                setOnCheckedChangeListener{_,v->HubPreferences.compact(a,v)}
            })
            val alias=field(l("اسم اختصار محلي","Local alias name"))
            val tool=Spinner(a).apply{adapter=ArrayAdapter(a,android.R.layout.simple_spinner_dropdown_item,LocalTool.entries.map{it.label(ar)})}
            add(b,alias);add(b,tool)
            val list=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
            fun render(){
                list.removeAllViews()
                HubPreferences.aliases(a).toSortedMap().forEach{(name,t)->
                    add(list,button(name+" • "+t.label(ar)+" • "+l("حذف","Remove")){
                        AlertDialog.Builder(a).setMessage(l("حذف الاختصار؟","Remove shortcut?")).setNegativeButton(l("إلغاء","Cancel"),null)
                            .setPositiveButton(l("حذف","Remove")){_,_->HubPreferences.remove(a,name);render()}.show()
                    })
                }
            }
            add(b,button(l("إضافة اختصار","Add alias")){
                if(HubPreferences.add(a,alias.text.toString(),LocalTool.entries[tool.selectedItemPosition])){
                    alias.setText("");render()
                }else host.toast(l("اسم غير صالح أو مكرر أو القائمة ممتلئة","Invalid, duplicate or limit reached"))
            })
            add(b,list);render()
            add(b,button(l("العودة للمراكز","Back to centers")){h.dialog.dismiss();open()})
        }
    }
    private fun skills(){
        sheet(l("استوديو المهارات","Skill studio")){h,b->
            add(b,button(l("استعراض المهارات","List skills")){h.dialog.dismiss();runner(LocalTool.SKILLS)})
            add(b,button(l("تعليم جديد","New teach session")){h.dialog.dismiss();route(14)})
            add(b,button(l("توليد من العادات","Generate from habits")){h.dialog.dismiss();setting(R.id.accSkillsHeader,2)})
            add(b,button("Needle • "+l("تصدير التدريب","Training export")){h.dialog.dismiss();setting(R.id.accSkillsHeader,2)})
            add(b,text(l("تصدير Needle الحالي يجهز البيانات. لا يعني تشغيل نموذج Needle أو تدريبه.","Existing Needle export prepares data. It does not run or train a Needle model.")))
        }
    }
}
