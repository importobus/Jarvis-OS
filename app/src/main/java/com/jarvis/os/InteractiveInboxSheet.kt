package com.jarvis.os

import android.app.Activity
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Interactive Silent Inbox Sheet (Obsidian Dark v3.0).
 * - Built on ObsidianBottomSheet with drag handle & IME inset handling
 * - Filter chips: [الكل | أساسي | Twin | نية شراء]
 * - Sticky bottom reply dock
 * - Passes m.userHandle to JarvisNotificationService.replySilently(...)
 */
object InteractiveInboxSheet {
    private enum class InboxFilter(val label: String) {
        ALL("الكل"),
        PRIMARY("أساسي"),
        TWIN("Twin"),
        BUYING_INTENT("نية شراء")
    }

    fun show(activity: Activity, onChanged: () -> Unit = {}) {
        val db = JarvisDb.getInstance(activity)
        val d = { v: Int -> ObsidianSheetFactory.dp(activity, v) }
        val timeFmt = SimpleDateFormat("HH:mm", Locale.US)

        var activeFilter = InboxFilter.ALL
        var selectedMessage: InboxMessage? = null
        var selectedKind: CommunicationIntelligence.Kind? = null

        ObsidianBottomSheet.show(
            activity = activity,
            title = "صندوق الإشعارات التفاعلي",
            subtitle = "قراءة ورد صامت بدون علامتي القراءة"
        ) { sheet ->
            val filterRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = d(10) }
            }
            val filterButtons = HashMap<InboxFilter, TextView>()

            val listHost = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
            }
            sheet.contentContainer.addView(filterRow)
            val typeFilter = android.widget.Spinner(activity)
            val kinds = arrayOf<CommunicationIntelligence.Kind?>(null, *CommunicationIntelligence.Kind.entries.toTypedArray())
            typeFilter.adapter = android.widget.ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item,
                kinds.map { it?.label ?: "جميع أنواع الرسائل" })
            sheet.contentContainer.addView(typeFilter)
            val genericToggle = android.widget.Switch(activity).apply {
                text = "إشعارات الرسائل من التطبيقات الأخرى"
                isChecked = CommunicationPreferences.genericEnabled(activity)
                setOnCheckedChangeListener { _, checked -> CommunicationPreferences.setGenericEnabled(activity,checked) }
            }
            sheet.contentContainer.addView(genericToggle)
            sheet.contentContainer.addView(listHost)

            // Sticky Bottom Reply Dock in sheet.footerContainer
            val replyTargetTv = TextView(activity).apply {
                text = "اختر رسالة من الأعلى للرد الصامت السريع"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_SECONDARY))
                letterSpacing = 0f
                setPadding(0, 0, 0, d(6))
            }
            val dockRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                background = ObsidianSheetFactory.roundedBg(
                    activity,
                    fillHex = ObsidianSheetFactory.SURFACE_1,
                    strokeHex = ObsidianSheetFactory.BORDER_RIM,
                    radiusDp = 12
                )
                setPadding(d(10), d(4), d(6), d(4))
            }
            val etReply = EditText(activity).apply {
                hint = "اكتب ردك الصامت..."
                setHintTextColor(Color.parseColor(ObsidianSheetFactory.INK_MUTED))
                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_PRIMARY))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                letterSpacing = 0f
                background = null
                minimumHeight = d(48)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnSendDock = TextView(activity).apply {
                text = "إرسال"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_ON_ACCENT))
                gravity = Gravity.CENTER
                letterSpacing = 0f
                minimumWidth = d(68)
                minimumHeight = d(48)
                setPadding(d(14), d(8), d(14), d(8))
                background = ObsidianSheetFactory.roundedBg(
                    activity,
                    fillHex = ObsidianSheetFactory.ACCENT_PRIMARY,
                    strokeHex = ObsidianSheetFactory.ACCENT_PRIMARY,
                    radiusDp = 12,
                    strokeDp = 0
                )
                isClickable = true
                isFocusable = true
                JarvisMotion.applyJarvisPressFeedback(this)
            }
            dockRow.addView(etReply)
            dockRow.addView(btnSendDock)
            val statusTv = TextView(activity).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                letterSpacing = 0f
                visibility = View.GONE
                setPadding(0, d(6), 0, 0)
            }
            sheet.footerContainer.addView(replyTargetTv)
            sheet.footerContainer.addView(dockRow)
            sheet.footerContainer.addView(statusTv)

            fun styleFilters() {
                for ((f, tv) in filterButtons) {
                    val active = f == activeFilter
                    tv.setTextColor(
                        Color.parseColor(
                            if (active) ObsidianSheetFactory.INK_ON_ACCENT else ObsidianSheetFactory.INK_SECONDARY
                        )
                    )
                    tv.background = ObsidianSheetFactory.roundedBg(
                        activity,
                        fillHex = if (active) ObsidianSheetFactory.ACCENT_PRIMARY else ObsidianSheetFactory.SURFACE_2,
                        strokeHex = if (active) ObsidianSheetFactory.ACCENT_PRIMARY else ObsidianSheetFactory.BORDER_HAIRLINE,
                        radiusDp = 999
                    )
                }
            }

            fun render() {
                styleFilters()
                val filterSnapshot = activeFilter
                val kindSnapshot = selectedKind
                JarvisExecutors.uiDb.execute {
                    val allItems = db.getUnhandledInbox(null, limit = 60)
                    val filtered = when (filterSnapshot) {
                        InboxFilter.ALL -> allItems
                        InboxFilter.PRIMARY -> allItems.filter { !JarvisNotificationService.isTwinHandle(it.userHandle) }
                        InboxFilter.TWIN -> allItems.filter { JarvisNotificationService.isTwinHandle(it.userHandle) }
                        InboxFilter.BUYING_INTENT -> allItems.filter { CommunicationPreferences.assess(activity,it.packageName,it.userHandle,it.senderRaw,it.text).lead }
                    }.filter { kindSnapshot == null || CommunicationPreferences.assess(activity,it.packageName,it.userHandle,it.senderRaw,it.text).kind == kindSnapshot }
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed || filterSnapshot != activeFilter || kindSnapshot != selectedKind) return@runOnUiThread
                        listHost.removeAllViews()
                        if (filtered.isEmpty()) {
                            listHost.addView(
                                ObsidianSheetFactory.card(activity, bottomMarginDp = 8).apply {
                                    addView(TextView(activity).apply {
                                        text = "لا توجد رسائل مطابقة للفلتر الحالي ✅"
                                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                                        setTextColor(Color.parseColor(ObsidianSheetFactory.INK_SECONDARY))
                                        gravity = Gravity.CENTER
                                        letterSpacing = 0f
                                    })
                                }
                            )
                            return@runOnUiThread
                        }

                        for (m in filtered) {
                            val canReply = JarvisNotificationService.hasActiveReplyTarget(m.senderRaw, m.userHandle, m.packageName)
                            val isTwin = JarvisNotificationService.isTwinHandle(m.userHandle)
                            val profile = if (isTwin) "Twin" else "أساسي"
                            val decision = CommunicationPreferences.assess(activity,m.packageName,m.userHandle,m.senderRaw,m.text)
                            val isSelected = selectedMessage?.id == m.id

                            val card = ObsidianSheetFactory.card(
                                activity,
                                fillHex = if (isSelected) ObsidianSheetFactory.SURFACE_4 else ObsidianSheetFactory.SURFACE_2,
                                strokeHex = if (isSelected) ObsidianSheetFactory.ACCENT_PRIMARY else ObsidianSheetFactory.BORDER_HAIRLINE,
                                paddingDp = 12,
                                bottomMarginDp = 8
                            )

                            val metaRow = LinearLayout(activity).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                layoutDirection = View.LAYOUT_DIRECTION_RTL
                            }
                            metaRow.addView(TextView(activity).apply {
                                text = "${m.senderRaw} • ${timeFmt.format(Date(m.timestampMs))}"
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                                setTextColor(Color.parseColor(ObsidianSheetFactory.ACCENT_PRIMARY))
                                letterSpacing = 0f
                                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            })
                            metaRow.addView(
                                ObsidianSheetFactory.pill(
                                    activity,
                                    profile,
                                    textColorHex = if (isTwin) ObsidianSheetFactory.ACCENT_WARNING else ObsidianSheetFactory.ACCENT_SUCCESS,
                                    fillHex = if (isTwin) ObsidianSheetFactory.TINT_WARNING else ObsidianSheetFactory.TINT_SUCCESS
                                )
                            )
                            card.addView(metaRow)
                            card.addView(TextView(activity).apply {
                                text = "${decision.kind.label} • أهمية ${decision.score}/100"
                                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_SECONDARY))
                                textSize = 12f
                            })

                            card.addView(TextView(activity).apply {
                                text = m.text
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_PRIMARY))
                                letterSpacing = 0f
                                setLineSpacing(0f, 1.45f)
                                setPadding(0, d(6), 0, d(8))
                            })

                            val btnRow = LinearLayout(activity).apply {
                                orientation = LinearLayout.HORIZONTAL
                                layoutDirection = View.LAYOUT_DIRECTION_RTL
                            }
                            val btnDone = ObsidianSheetFactory.secondaryButton(
                                activity,
                                "تم التعامل",
                                textColorHex = ObsidianSheetFactory.ACCENT_SUCCESS,
                                fillHex = ObsidianSheetFactory.TINT_SUCCESS,
                                strokeHex = ObsidianSheetFactory.BORDER_HAIRLINE
                            ) {
                                JarvisExecutors.uiDb.execute {
                                    db.markInboxHandledById(m.id)
                                    if (selectedMessage?.id == m.id) selectedMessage = null
                                    activity.runOnUiThread {
                                        onChanged()
                                        render()
                                    }
                                }
                            }.apply {
                                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                    marginEnd = d(6)
                                }
                            }

                            val btnSelectReply = ObsidianSheetFactory.secondaryButton(
                                activity,
                                if (canReply) "اختر للرد" else "رد غير متاح",
                                textColorHex = if (canReply) ObsidianSheetFactory.INK_ON_ACCENT else ObsidianSheetFactory.INK_SECONDARY,
                                fillHex = if (canReply) ObsidianSheetFactory.ACCENT_PRIMARY else ObsidianSheetFactory.SURFACE_3,
                                strokeHex = if (canReply) ObsidianSheetFactory.ACCENT_PRIMARY else ObsidianSheetFactory.BORDER_HAIRLINE
                            ) {
                                selectedMessage = m
                                replyTargetTv.text = "الرد الصامت إلى: ${m.senderRaw} [$profile]"
                                etReply.requestFocus()
                                render()
                            }.apply {
                                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            }
                            btnRow.addView(btnDone)
                            btnRow.addView(btnSelectReply)
                            card.addView(btnRow)
                            card.addView(ObsidianSheetFactory.secondaryButton(activity,"العلاقة / تصحيح التصنيف") {
                                androidx.appcompat.app.AlertDialog.Builder(activity).setTitle(m.senderRaw)
                                    .setItems(arrayOf("أولوية المرسل (داخل هذا الحساب)", "تصحيح تصنيف هذه الرسالة", "إلغاء التصحيح")) { _, option ->
                                        when(option) {
                                            0 -> {
                                                val roles = CommunicationIntelligence.Relationship.entries
                                                androidx.appcompat.app.AlertDialog.Builder(activity)
                                                    .setTitle("قاعدة عرض بالاسم داخل الحساب — ليست توثيق هوية")
                                                    .setItems(roles.map { it.label }.toTypedArray()) { _, role ->
                                                        CommunicationPreferences.setRelationship(activity,m.packageName,m.userHandle,m.senderRaw,roles[role]); render()
                                                    }.show()
                                            }
                                            1 -> {
                                                val types = CommunicationIntelligence.Kind.entries.filter { it != CommunicationIntelligence.Kind.SECURITY }
                                                androidx.appcompat.app.AlertDialog.Builder(activity).setTitle("تصحيح محلي للرسالة المطابقة")
                                                    .setItems(types.map { it.label }.toTypedArray()) { _, type ->
                                                        CommunicationPreferences.correct(activity,m.packageName,m.userHandle,m.senderRaw,m.text,types[type]); render()
                                                    }.show()
                                            }
                                            else -> { CommunicationPreferences.correct(activity,m.packageName,m.userHandle,m.senderRaw,m.text,null); render() }
                                        }
                                    }.show()
                            })
                            listHost.addView(card)
                        }
                    }
                }
            }

            btnSendDock.setOnClickListener {
                val target = selectedMessage
                if (target == null) {
                    Toast.makeText(activity, "اختر رسالة أولاً للرد عليها", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val msg = etReply.text?.toString()?.trim().orEmpty()
                if (msg.isEmpty()) {
                    Toast.makeText(activity, "اكتب نص الرد أولاً", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val res = JarvisNotificationService.replySilently(
                    context = activity,
                    targetQuery = target.senderRaw,
                    messageText = msg,
                    preferredUserHandle = target.userHandle,
                    preferredPackageName = target.packageName
                )
                statusTv.visibility = View.VISIBLE
                statusTv.text = res.detail
                statusTv.setTextColor(
                    Color.parseColor(
                        if (res.ok) ObsidianSheetFactory.ACCENT_SUCCESS else ObsidianSheetFactory.ACCENT_WARNING
                    )
                )
                if (res.ok) {
                    etReply.setText("")
                    JarvisExecutors.uiDb.execute {
                        db.markInboxHandledById(target.id)
                        selectedMessage = null
                        activity.runOnUiThread {
                            replyTargetTv.text = "تم الإرسال ✅ — اختر رسالة أخرى للرد"
                            onChanged()
                            render()
                        }
                    }
                }
            }

            for (f in InboxFilter.values()) {
                val pill = TextView(activity).apply {
                    text = f.label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    gravity = Gravity.CENTER
                    letterSpacing = 0f
                    minimumHeight = d(40)
                    setPadding(d(10), d(6), d(10), d(6))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = if (f != InboxFilter.BUYING_INTENT) d(6) else 0
                    }
                    isClickable = true
                    isFocusable = true
                    JarvisMotion.applyJarvisPressFeedback(this)
                    setOnClickListener {
                        activeFilter = f
                        render()
                    }
                }
                filterButtons[f] = pill
                filterRow.addView(pill)
            }

            typeFilter.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    selectedKind = kinds[position]; render()
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            }
            render()
        }
    }
}
