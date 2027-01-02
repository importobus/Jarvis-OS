package com.jarvis.os

import android.app.Activity
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Obsidian v3.0 Bottom Sheet for managing WhatsApp Auto-Reply Rules & Logs.
 */
object AutoReplyRulesSheet {

    fun show(activity: Activity, onChanged: () -> Unit = {}) {
        val appCtx = activity.applicationContext
        val db = JarvisDb.getInstance(appCtx)

        ObsidianBottomSheet.show(
            activity = activity,
            title = "قواعد الرد التلقائي (1:1 فقط)",
            subtitle = "رد فوري بالخلفية عبر RemoteInput • محمي من القروبات والـ OTP"
        ) { handle ->
            val d = { v: Int -> ObsidianSheetFactory.dp(activity, v) }

            fun reload() {
                handle.showState(activity, ObsidianBottomSheet.SheetState.LOADING, "جاري تحميل القواعد والسجل...")
                JarvisExecutors.uiDb.execute {
                    val master = WaAutoReplyEngine.isMasterEnabled(appCtx)
                    val rules = runCatching { db.listWaAutoReplyRules(onlyEnabled = false) }.getOrDefault(emptyList())
                    val logs = runCatching { db.listRecentWaAutoReplyLogs(limit = 15) }.getOrDefault(emptyList())
                    val todayCount = runCatching { db.countWaAutoRepliesToday() }.getOrDefault(0)
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        handle.showState(activity, ObsidianBottomSheet.SheetState.CONTENT)
                        handle.contentContainer.removeAllViews()

                        // Master toggle card
                        val masterCard = ObsidianSheetFactory.card(activity)
                        val masterRow = LinearLayout(activity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            minimumHeight = d(48)
                        }
                        val masterCol = LinearLayout(activity).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        masterCol.addView(TextView(activity).apply {
                            text = if (master) "الرد التلقائي مفعّل" else "الرد التلقائي متوقف مؤقتاً"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                            setTextColor(Color.parseColor(ObsidianSheetFactory.INK_PRIMARY))
                        })
                        masterCol.addView(TextView(activity).apply {
                            text = "ردود آخر 24 ساعة: $todayCount / ${WaAutoReplyPolicy.DEFAULT_GLOBAL_DAILY_CAP}"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                            setTextColor(Color.parseColor(ObsidianSheetFactory.INK_SECONDARY))
                        })
                        val swMaster = SwitchCompat(activity).apply {
                            isChecked = master
                            minimumWidth = d(48)
                            minimumHeight = d(48)
                            setOnCheckedChangeListener { _, checked ->
                                WaAutoReplyEngine.setMasterEnabled(appCtx, checked)
                                onChanged()
                                reload()
                            }
                        }
                        masterRow.addView(masterCol)
                        masterRow.addView(swMaster)
                        masterCard.addView(masterRow)
                        handle.contentContainer.addView(masterCard)

                        // Rules list header
                        handle.contentContainer.addView(TextView(activity).apply {
                            text = "القواعد (${rules.size})"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                            setTextColor(Color.parseColor(ObsidianSheetFactory.ACCENT_PRIMARY))
                            setPadding(0, d(4), 0, d(8))
                        })

                        if (rules.isEmpty()) {
                            handle.contentContainer.addView(
                                ObsidianSheetFactory.row(
                                    activity,
                                    title = "لا توجد قواعد مضافة بعد",
                                    subtitle = "اضغط «+ إضافة قاعدة جديدة» بالأسفل لإنشاء أول قاعدة رد ذكي."
                                )
                            )
                        } else {
                            for (rule in rules) {
                                val card = ObsidianSheetFactory.card(activity, paddingDp = 12, bottomMarginDp = 8)
                                val top = LinearLayout(activity).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                    gravity = Gravity.CENTER_VERTICAL
                                    minimumHeight = d(48)
                                }
                                val col = LinearLayout(activity).apply {
                                    orientation = LinearLayout.VERTICAL
                                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                                }
                                col.addView(TextView(activity).apply {
                                    text = "${rule.name.ifBlank { rule.triggerType }} • ${triggerLabelAr(rule.triggerType)}"
                                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                                    setTextColor(Color.parseColor(ObsidianSheetFactory.INK_PRIMARY))
                                })
                                val patPreview = if (rule.patternRaw.isBlank()) "كل المكالمات" else rule.patternRaw
                                col.addView(TextView(activity).apply {
                                    text = "المُحفّز: $patPreview\nالرد: ${rule.replyText}"
                                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                                    setTextColor(Color.parseColor(ObsidianSheetFactory.INK_SECONDARY))
                                    setPadding(0, d(2), 0, 0)
                                })
                                val sw = SwitchCompat(activity).apply {
                                    isChecked = rule.enabled
                                    minimumWidth = d(48)
                                    minimumHeight = d(48)
                                    setOnCheckedChangeListener { _, checked ->
                                        JarvisExecutors.uiDb.execute {
                                            db.setWaAutoReplyRuleEnabled(rule.id, checked)
                                            activity.runOnUiThread { onChanged() }
                                        }
                                    }
                                }
                                top.addView(col)
                                top.addView(sw)
                                card.addView(top)

                                val actions = LinearLayout(activity).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                    setPadding(0, d(6), 0, 0)
                                }
                                val btnEdit = ObsidianSheetFactory.secondaryButton(activity, "تعديل") {
                                    showEditRuleDialog(activity, db, rule) {
                                        onChanged()
                                        reload()
                                    }
                                }.apply {
                                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                        marginEnd = d(6)
                                    }
                                }
                                val btnDel = ObsidianSheetFactory.secondaryButton(
                                    activity,
                                    "حذف",
                                    textColorHex = ObsidianSheetFactory.ACCENT_DANGER,
                                    fillHex = ObsidianSheetFactory.TINT_DANGER,
                                    strokeHex = ObsidianSheetFactory.BORDER_HAIRLINE
                                ) {
                                    JarvisExecutors.uiDb.execute {
                                        db.deleteWaAutoReplyRule(rule.id)
                                        activity.runOnUiThread {
                                            onChanged()
                                            reload()
                                        }
                                    }
                                }.apply {
                                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                                }
                                actions.addView(btnEdit)
                                actions.addView(btnDel)
                                card.addView(actions)
                                handle.contentContainer.addView(card)
                            }
                        }

                        // Recent logs section
                        handle.contentContainer.addView(TextView(activity).apply {
                            text = "آخر السجلات (${logs.size})"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                            setTextColor(Color.parseColor(ObsidianSheetFactory.ACCENT_PRIMARY))
                            setPadding(0, d(12), 0, d(8))
                        })
                        val fmt = SimpleDateFormat("HH:mm", Locale.US)
                        if (logs.isEmpty()) {
                            handle.contentContainer.addView(
                                ObsidianSheetFactory.row(activity, title = "لا توجد ردود مسجّلة بعد")
                            )
                        } else {
                            for (log in logs) {
                                val timeStr = fmt.format(Date(log.createdAtMs))
                                val badge = when (log.status) {
                                    "SENT" -> "✅ مُرسل"
                                    "FAILED" -> "❌ فشل"
                                    else -> "⏭ ${log.status}"
                                }
                                handle.contentContainer.addView(
                                    ObsidianSheetFactory.row(
                                        activity,
                                        title = "$badge • ${log.senderRaw} ($timeStr)",
                                        subtitle = log.replySent.ifBlank { log.detail.ifBlank { log.incomingTextPreview } }
                                    )
                                )
                            }
                        }
                    }
                }
            }

            handle.footerContainer.addView(
                ObsidianSheetFactory.primaryButton(activity, "+ إضافة قاعدة رد تلقائي") {
                    showEditRuleDialog(activity, db, null) {
                        onChanged()
                        reload()
                    }
                }
            )
            reload()
        }
    }

    private fun triggerLabelAr(trigger: String): String = when (trigger.uppercase()) {
        WaAutoReplyPolicy.TRIGGER_CONTACT -> "جهة اتصال"
        WaAutoReplyPolicy.TRIGGER_CALL -> "مكالمة"
        WaAutoReplyPolicy.TRIGGER_KEYWORD_EXACT -> "تطابق تام"
        WaAutoReplyPolicy.TRIGGER_KEYWORD_TOKEN -> "كلمة كاملة"
        WaAutoReplyPolicy.TRIGGER_KEYWORD_CONTAINS -> "يحتوي"
        else -> trigger
    }

    private fun showEditRuleDialog(
        activity: Activity,
        db: JarvisDb,
        existing: WaAutoReplyPolicy.AutoReplyRule?,
        onSaved: () -> Unit
    ) {
        val d = { v: Int -> ObsidianSheetFactory.dp(activity, v) }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(16), d(10), d(16), d(8))
        }
        val etName = EditText(activity).apply {
            hint = "اسم القاعدة (مثال: رد السعر)"
            setText(existing?.name.orEmpty())
        }
        val triggerTypes = listOf(
            WaAutoReplyPolicy.TRIGGER_KEYWORD_TOKEN,
            WaAutoReplyPolicy.TRIGGER_KEYWORD_CONTAINS,
            WaAutoReplyPolicy.TRIGGER_KEYWORD_EXACT,
            WaAutoReplyPolicy.TRIGGER_CONTACT,
            WaAutoReplyPolicy.TRIGGER_CALL
        )
        val triggerLabels = triggerTypes.map { triggerLabelAr(it) }
        val spTrigger = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, triggerLabels)
            val idx = triggerTypes.indexOf(existing?.triggerType).coerceAtLeast(0)
            setSelection(idx)
        }
        val etPattern = EditText(activity).apply {
            hint = "الكلمات/الأرقام (افصل بفاصلة ،)"
            setText(existing?.patternRaw.orEmpty())
        }
        val etReply = EditText(activity).apply {
            hint = "نص الرد التلقائي"
            minLines = 2
            setText(existing?.replyText.orEmpty())
        }
        val etCooldown = EditText(activity).apply {
            hint = "التبريد بالثواني (افتراضي 60)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText((existing?.cooldownSec ?: 60).toString())
        }
        val cbQuiet = CheckBox(activity).apply {
            text = "احترام ساعات الهدوء"
            isChecked = existing?.respectQuietHours ?: true
        }

        container.addView(etName)
        container.addView(spTrigger)
        container.addView(etPattern)
        container.addView(etReply)
        container.addView(etCooldown)
        container.addView(cbQuiet)

        AlertDialog.Builder(activity)
            .setTitle(if (existing == null) "إضافة قاعدة رد تلقائي" else "تعديل القاعدة")
            .setView(container)
            .setPositiveButton("حفظ") { _, _ ->
                val reply = etReply.text.toString().trim()
                if (reply.isEmpty()) {
                    Toast.makeText(activity, "اكتب نص الرد أولاً", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val trig = triggerTypes[spTrigger.selectedItemPosition.coerceIn(triggerTypes.indices)]
                val rule = WaAutoReplyPolicy.AutoReplyRule(
                    id = existing?.id ?: 0L,
                    name = etName.text.toString().trim().ifEmpty { triggerLabelAr(trig) },
                    enabled = existing?.enabled ?: true,
                    accountProfile = "ALL",
                    packageFilter = "ALL",
                    triggerType = trig,
                    patternRaw = etPattern.text.toString().trim(),
                    replyText = reply,
                    cooldownSec = etCooldown.text.toString().toIntOrNull()?.coerceAtLeast(15) ?: 60,
                    dailyCap = existing?.dailyCap ?: 20,
                    respectQuietHours = cbQuiet.isChecked
                )
                JarvisExecutors.uiDb.execute {
                    db.upsertWaAutoReplyRule(rule)
                    activity.runOnUiThread { onSaved() }
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }
}
